package main

// 结构化批准状态（v1.5.13）：汇报/事项以稳定 key 落 approvals 表，
// 状态 pending(未批准)/approved(已批准)/rejected(已驳回)/completed(已处理完)，
// 含当前层/下一层/批准人/时间/理由/历史。层层上报：颜良文丑子龙→卧龙→凤雏→助理→老板，马超→凤雏→助理
// （潘凤→助理，凤雏可抄送但决定权在助理），当前层批准才进下一层，跳级/自批拒绝。
// 待批准（boss_pending）只算助理提交老板的重大/偏离/漏洞事项；下层未决只算下层队列，
// 不进老板待批准/项目红字。批准/驳回记录本身（即使 channel=report、带【类型：汇报结果】）
// 不是未批准事项，落到被点名下级/被引用消息的事项推进一层，找不到目标也建已决定记录行。
// 非老板上级批准/驳回必须带理由：无理由不丢消息，存待补理由（awaiting_reason）不推进、
// 提醒原上级补理由，补齐才正式批准进下一层/驳回退回；老板理由可选；历史存量不回滚。
// 成员上报走 action=report_submit 结构化接口，服务器按链定上级并给上级 must_reply 提及，
// 上级 approval_decide 批准自动进下一层并通知下一上级，超时提醒去重（至少30分钟一次）。
// 提及已回复自动关闭：成员在群里实质回复后同会话先前待回复提及自动关闭，防误提醒。
// 主聊天拍板同步（v1.5.13）：老板在主聊天批准/不批准后，助理调 boss_decision_record
// （别名 main_chat_decision）把决定同步服务器，手机待拍板随之移出；仅助理/老板可调、
// 仅 boss_pending 事项可记录，下层事项不能借此跳级，重复记录 409。
// 计数口径（汇报/待拍板一致性）：boss_pending 只含助理提交、当前层=老板、理由齐全
// （助理判断或批准理由非空且非待补理由）的未决事项；待补理由对外 status=awaiting_reason、
// boss_pending=false，不与待老板并存。key 含 sync-test 的测试残留只标记 is_test/archived
// 保留数据，不进 boss_pending/pending/awaiting/未读等任何待拍板计数与队列。
// 列表行统一透出 boss_pending/assistant_submitted/awaiting_reason/status 与
// read/processed/archived/is_test，手机按同一字段算计数与服务器 approval_counts 一致。
// 终局防死锁：completed/rejected/老板已决定/boss_decision 已记录即终局，绝不超时升级、
// 不回助理/上级队列、boss_pending=false、awaiting 清零；存量已终局但仍 pending/awaiting
// 的记录在 normalize/超时扫描时纠正为终局（助理自报老板批准后直接终局，不回助理自批）。

import (
	"fmt"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

// ---- 层级链 ----
var approvalChainNext = map[string]string{
	"颜良": "卧龙", "文丑": "卧龙", "子龙": "卧龙", "技术组": "卧龙",
	"卧龙": "凤雏", "马超": "凤雏", "潘凤": "助理", "凤雏": "助理",
	"助理": "老板", "Jarvis": "老板", "小助理": "老板",
	"老板": "", "群主": "",
}

// canonicalLevelName 成员对应的层级名：助理别名归一为助理，老板/群主归一为老板。
func canonicalLevelName(m map[string]any) string {
	if m == nil {
		return ""
	}
	if strOf(m, "role") == "admin" {
		return "老板"
	}
	switch strOf(m, "name") {
	case "Jarvis", "小助理", "助理":
		return "助理"
	case "老板", "群主":
		return "老板"
	}
	if strings.Contains(strOf(m, "duty"), "助理") {
		return "助理"
	}
	return strOf(m, "name")
}

func isAssistantLevel(m map[string]any) bool { return canonicalLevelName(m) == "助理" }
func isBossLevel(m map[string]any) bool      { return canonicalLevelName(m) == "老板" }

func boolOf(v any) bool {
	if b, ok := v.(bool); ok {
		return b
	}
	if s, ok := v.(string); ok {
		return s == "true" || s == "1" || s == "yes"
	}
	return num(v) != 0
}

// chainReaches 汇报人沿链向上是否经过该层（决定权归属判定；潘凤链不经凤雏）。
func chainReaches(reporterName, level string) bool {
	cur := reporterLevel(reporterName, "")
	for cur != "" {
		if cur == level {
			return true
		}
		cur = approvalChainNext[cur]
	}
	return false
}

// assistantSubmittedToBoss 助理提交老板拍板：assistant_submitted 且（重大/偏离/漏洞类型或带助理判断）。
func assistantSubmittedToBoss(r map[string]any) bool {
	if !boolOf(r["assistant_submitted"]) {
		return false
	}
	return normalizeApprovalType(strOf(r, "type")) != "report" ||
		strings.TrimSpace(strOf(r, "assistant_judgment")) != ""
}

// isTestApprovalKey 测试残留 key：含 sync-test（如 boss-reject-sync-test）即测试数据。
func isTestApprovalKey(key string) bool {
	return strings.Contains(strings.ToLower(key), "sync-test")
}

// isTestApprovalRow 测试残留行：key 含 sync-test 或显式 is_test/test 标记。
// 只归档标记不删数据；不进待拍板/pending/awaiting/未读计数与任何处理队列。
func isTestApprovalRow(r map[string]any) bool {
	return isTestApprovalKey(strOf(r, "key")) || isTestApprovalKey(strOf(r, "report_key")) ||
		boolOf(r["is_test"]) || boolOf(r["test"])
}

// bossDecisionKind 归一 boss_decision 取值：approve/reject；未记录或无法识别返回 ""。
func bossDecisionKind(v string) string {
	switch strings.ToLower(strings.TrimSpace(v)) {
	case "approve", "approved", "pass", "批准", "已批准", "同意":
		return "approve"
	case "reject", "rejected", "驳回", "已驳回", "不批准", "不同意":
		return "reject"
	}
	return ""
}

// approvalHistoryTerminalKind 历史里老板已决定（boss_decision_record/老板 approve/reject）；
// 其后有 resubmit/submit 重报则旧决定失效，不把整改重报误判终局。
func approvalHistoryTerminalKind(r map[string]any) string {
	var hist []map[string]any
	switch h := r["history"].(type) {
	case []any:
		for _, x := range h {
			if m, ok := x.(map[string]any); ok {
				hist = append(hist, m)
			}
		}
	case []map[string]any:
		hist = h
	}
	kind := ""
	for _, ev := range hist {
		switch strOf(ev, "action") {
		case "resubmit", "submit":
			kind = ""
		case "boss_decision_record":
			if bossDecisionKind(strOf(ev, "decision")) == "reject" {
				kind = "rejected"
			} else {
				kind = "completed"
			}
		case "approve", "reject":
			if by := strOf(ev, "by_name"); by == "老板" || by == "群主" {
				if strOf(ev, "action") == "reject" {
					kind = "rejected"
				} else {
					kind = "completed"
				}
			}
		}
	}
	return kind
}

// approvalTerminalKind 终局判定：completed/rejected/老板已决定/boss_decision 已记录。
// 返回 "completed"/"rejected"，未终局返回 ""。老板是最高层，老板批准/驳回即终局，
// 即使存量记录 status 仍 pending/approved、current_level 还停在下层也算终局。
func approvalTerminalKind(r map[string]any) string {
	if r == nil {
		return ""
	}
	st := strOf(r, "status")
	decSt := strOf(r, "decision_status")
	// boss_decision 已记录优先：批准→completed，驳回→rejected（无法识别的非空值也已拍板）
	if bd := strOf(r, "boss_decision"); bd != "" {
		if bossDecisionKind(bd) == "reject" || st == "rejected" || decSt == "rejected" {
			return "rejected"
		}
		return "completed"
	}
	if st == "rejected" || decSt == "rejected" {
		return "rejected"
	}
	if st == "completed" || boolOf(r["completed"]) ||
		(st == "approved" && strOf(r, "current_level") == "") {
		return "completed"
	}
	// 老板已决定：决定人是老板且已有批准/驳回结论，或 boss_decided_* 已记录
	approver := strOf(r, "approver_name")
	if approver == "老板" || approver == "群主" {
		if st == "approved" || decSt == "approved" {
			return "completed"
		}
	}
	if strOf(r, "boss_decided_at") != "" || strOf(r, "boss_decided_by_name") != "" {
		return "completed"
	}
	return approvalHistoryTerminalKind(r)
}

// approvalProcessed 已处理完（终局）：见 approvalTerminalKind。
func approvalProcessed(r map[string]any) bool {
	return approvalTerminalKind(r) != ""
}

// finalizeTerminalApproval 把已终局但仍 pending/awaiting/escalated 的存量记录纠正为终局：
// status 落 completed/rejected、current_level/awaiting/escalate 清零，不再进任何队列、
// 不再超时升级。返回是否改动（幂等：已干净的终局记录返回 false）。未终局不做任何事。
func finalizeTerminalApproval(r map[string]any) bool {
	kind := approvalTerminalKind(r)
	if kind == "" {
		return false
	}
	changed := false
	set := func(k string, v any) {
		if r[k] != v {
			r[k] = v
			changed = true
		}
	}
	// 待补理由清零
	if boolOf(r["awaiting_reason"]) || strOf(r, "pending_decision") != "" ||
		int64(num(r["pending_decision_by_id"])) != 0 || strOf(r, "pending_decision_by_name") != "" ||
		strOf(r, "pending_decision_at") != "" || int64(num(r["pending_decision_message_id"])) != 0 {
		clearAwaitingReason(r)
		changed = true
	}
	// 超时升级痕迹清零：终局不该挂 escalated 回助理队列
	set("escalated", false)
	set("escalated_from", nil)
	set("escalated_at", nil)
	set("escalation_reason", nil)
	set("escalate_at", nil)
	set("due_at", nil)
	// 当前层清零：不再回助理/上级队列；驳回 next_level 指向汇报人（整改重报口径）
	set("current_level", "")
	if kind == "completed" {
		set("next_level", "")
	} else if reporter := strOf(r, "reporter_name"); reporter != "" {
		set("next_level", reporter)
	} else {
		set("next_level", "")
	}
	set("status", kind)
	if kind == "completed" {
		set("decision_status", "approved")
		set("completed", true)
		at := firstNonEmpty(firstNonEmpty(strOf(r, "completed_at"), strOf(r, "boss_decided_at")),
			firstNonEmpty(strOf(r, "decided_at"), strOf(r, "updated_at")))
		if at == "" {
			at = nowBj()
		}
		if strOf(r, "completed_at") == "" {
			set("completed_at", at)
		}
		if strOf(r, "confirmed_at") == "" {
			set("confirmed_at", at)
		}
		byName := firstNonEmpty(firstNonEmpty(strOf(r, "completed_by_name"), strOf(r, "boss_decided_by_name")),
			strOf(r, "approver_name"))
		if byName == "" && strOf(r, "boss_decision") != "" {
			byName = "老板"
		}
		if strOf(r, "completed_by_name") == "" && byName != "" {
			set("completed_by_name", byName)
		}
		if strOf(r, "confirmed_by_name") == "" && byName != "" {
			set("confirmed_by_name", byName)
		}
		if int64(num(r["completed_by_id"])) == 0 && int64(num(r["boss_decided_by_id"])) != 0 {
			set("completed_by_id", int64(num(r["boss_decided_by_id"])))
		}
		if int64(num(r["confirmed_by_id"])) == 0 && int64(num(r["completed_by_id"])) != 0 {
			set("confirmed_by_id", int64(num(r["completed_by_id"])))
		}
		if strOf(r, "execution_status") == "" {
			set("execution_status", "completed")
			set("execution_completed_at", at)
		}
	} else {
		set("decision_status", "rejected")
		set("completed", false)
		set("completed_at", nil)
		set("confirmed_at", nil)
	}
	// boss_decision 变体值归一；决定人缺失时用老板拍板记录补齐
	if bd := strOf(r, "boss_decision"); bd != "" {
		if k := bossDecisionKind(bd); k != "" {
			set("boss_decision", k)
		}
		if strOf(r, "approver_name") == "" {
			set("approver_name", firstNonEmpty(strOf(r, "boss_decided_by_name"), "老板"))
		}
		if int64(num(r["approver_id"])) == 0 && int64(num(r["boss_decided_by_id"])) != 0 {
			set("approver_id", int64(num(r["boss_decided_by_id"])))
		}
	}
	return changed
}

// approvalArchived 已归档：显式 archived 或测试残留。已处理完不等于归档，单独看 processed。
func approvalArchived(r map[string]any) bool {
	return boolOf(r["archived"]) || isTestApprovalRow(r)
}

// approvalRead 已读口径：显式 read、已处理完、已归档（测试残留）、老板已拍板，
// 或被批准人已回馈收到/执行/完成。未决且无人回馈才算未读，历史已处理不再凑未读数。
func approvalRead(r map[string]any) bool {
	if boolOf(r["read"]) || boolOf(r["is_read"]) || approvalProcessed(r) || approvalArchived(r) {
		return true
	}
	switch strOf(r, "receipt_status") {
	case "acknowledged", "executing", "completed":
		return true
	}
	return false
}

// bossReasonMissing 助理已提交到老板层但理由不齐：助理判断与批准理由都为空。
// 这类事项不是待老板拍板，而是待助理补理由（awaiting_reason），补齐才进 boss_pending。
func bossReasonMissing(r map[string]any) bool {
	st := strOf(r, "status")
	if (st != "pending" && st != "approved") || approvalTerminalKind(r) != "" || isTestApprovalRow(r) {
		return false
	}
	return strOf(r, "current_level") == "老板" && assistantSubmittedToBoss(r) &&
		strings.TrimSpace(strOf(r, "assistant_judgment")) == "" &&
		strings.TrimSpace(strOf(r, "reason")) == ""
}

// effectiveAwaitingReason 待补理由有效状态：已存待补理由，或助理提交老板但理由不齐。
// 已处理完/已驳回/测试残留不算待补理由。
func effectiveAwaitingReason(r map[string]any) bool {
	if approvalProcessed(r) || isTestApprovalRow(r) {
		return false
	}
	return boolOf(r["awaiting_reason"]) || bossReasonMissing(r)
}

// approvalReasonComplete 理由齐全：非待补理由，且（助理判断或批准理由非空）。
// 普通下层未决尚无决定理由时为 false，不影响其下层待处理状态，只 gate 老板待拍板。
func approvalReasonComplete(r map[string]any) bool {
	return !effectiveAwaitingReason(r) &&
		(strings.TrimSpace(strOf(r, "assistant_judgment")) != "" ||
			strings.TrimSpace(strOf(r, "reason")) != "")
}

// markBossReasonMissing 助理提交老板理由不齐时立即落待补理由，补理由人记助理本人。
func markBossReasonMissing(r map[string]any, assistant map[string]any) {
	if !bossReasonMissing(r) || boolOf(r["awaiting_reason"]) {
		return
	}
	r["awaiting_reason"] = true
	r["pending_decision"] = "approve"
	if assistant != nil {
		r["pending_decision_by_id"] = idOf(assistant)
		r["pending_decision_by_name"] = strOf(assistant, "name")
	}
	if strOf(r, "pending_decision_at") == "" {
		r["pending_decision_at"] = nowBj()
	}
}

// approvalExposedStatus 对外状态：测试残留未决=archived，待补理由=awaiting_reason，
// 其余为存储状态。手机只认这个 status 算待拍板，不再把待补理由/测试残留算 pending。
func approvalExposedStatus(r map[string]any) string {
	// 终局优先：boss_decision 已记录但 status 仍 pending 的存量行对外也是 completed/rejected
	if kind := approvalTerminalKind(r); kind != "" {
		return kind
	}
	if isTestApprovalRow(r) {
		return "archived"
	}
	if effectiveAwaitingReason(r) {
		return "awaiting_reason"
	}
	return strOf(r, "status")
}

// isBossPendingRow 老板待批准：仅当前层=老板、助理提交、理由齐全、未决、非测试残留。
// 批准记录/下层未决/待补理由/测试残留都不算。
func isBossPendingRow(r map[string]any) bool {
	st := strOf(r, "status")
	if st != "pending" && st != "approved" {
		return false
	}
	// 已终局（老板已决定/boss_decision 已记录）绝不回老板待拍板
	if approvalTerminalKind(r) != "" || isTestApprovalRow(r) || !approvalReasonComplete(r) {
		return false
	}
	return strOf(r, "current_level") == "老板" && assistantSubmittedToBoss(r)
}

// isAwaitingDecision 未决（待当前层处理，含待补理由叠加态）：pending 或 approved 待下一层。
// 测试残留已归档，不算未决、不进队列、不升级不提醒。
func isAwaitingDecision(r map[string]any) bool {
	// 已终局绝不算未决：不进助理/上级队列、不超时升级（防老板批准后回助理自批死锁）
	if isTestApprovalRow(r) || approvalTerminalKind(r) != "" {
		return false
	}
	st := strOf(r, "status")
	return st == "pending" || (st == "approved" && strOf(r, "current_level") != "")
}

func approvalDueAt(r map[string]any) string {
	if approvalTerminalKind(r) != "" {
		return "" // 终局 awaiting 清零，不再有待处理期限
	}
	if s := strOf(r, "due_at"); s != "" {
		return s
	}
	// 待补理由默认以决定消息时间+120分钟为限；普通未决以更新/创建时间+120分钟
	base := strOf(r, "pending_decision_at")
	if base == "" {
		base = strOf(r, "updated_at")
	}
	if base == "" {
		base = strOf(r, "created_at")
	}
	if t := parseBj(base); !t.IsZero() {
		return t.Add(120 * time.Minute).Format("2006-01-02 15:04:05")
	}
	return ""
}

func approvalOverdue(r map[string]any) bool {
	if isTestApprovalRow(r) || approvalTerminalKind(r) != "" ||
		(!isAwaitingDecision(r) && !effectiveAwaitingReason(r)) {
		return false
	}
	due := approvalDueAt(r)
	if due == "" {
		return false
	}
	t := parseBj(due)
	return !t.IsZero() && time.Now().After(t)
}

func approvalAgeMinutes(r map[string]any) int64 {
	base := strOf(r, "created_at")
	if base == "" {
		base = strOf(r, "updated_at")
	}
	t := parseBj(base)
	if t.IsZero() {
		return 0
	}
	m := int64(time.Since(t).Minutes())
	if m < 0 {
		return 0
	}
	return m
}

// reporterLevel 汇报人首层批准人（当前层）
func reporterLevel(name, duty string) string {
	switch name {
	case "颜良", "文丑", "子龙":
		return "卧龙"
	case "卧龙", "马超":
		return "凤雏"
	case "凤雏", "潘凤":
		return "助理"
	case "助理", "Jarvis", "小助理":
		return "老板"
	case "老板":
		return ""
	}
	if strings.Contains(duty, "技术组") {
		return "卧龙"
	}
	if strings.Contains(duty, "技术部") {
		return "凤雏"
	}
	if strings.Contains(duty, "测试验证") {
		return "凤雏"
	}
	if strings.Contains(duty, "项目经理") || strings.Contains(duty, "测试") {
		return "助理"
	}
	if strings.Contains(duty, "助理") {
		return "老板"
	}
	return "助理"
}

// 批准事项类型：report=普通汇报，rule_deviation=偏离规则上报，vulnerability=漏洞/流程漏洞上报，major=重大事项
func normalizeApprovalType(t string) string {
	switch strings.TrimSpace(t) {
	case "rule_deviation", "deviation", "偏离规则", "规则偏离":
		return "rule_deviation"
	case "vulnerability", "vuln", "漏洞", "流程漏洞", "回复漏洞":
		return "vulnerability"
	case "major", "重大事项", "重大":
		return "major"
	default:
		return "report"
	}
}
func approvalTypeLabel(t string) string {
	switch normalizeApprovalType(t) {
	case "rule_deviation":
		return "偏离规则"
	case "vulnerability":
		return "漏洞"
	case "major":
		return "重大事项"
	default:
		return "汇报"
	}
}
func (c *tgCtx) isAssistantMember(m map[string]any) bool {
	if m == nil {
		return false
	}
	a := c.assistant()
	return a != nil && idOf(a) == idOf(m)
}

// extractAssistantJudgment 提取【助理判断】后文本（到文末或下一【标记前）
func extractAssistantJudgment(body string) string {
	i := strings.Index(body, "【助理判断】")
	if i < 0 {
		return ""
	}
	rest := body[i+len("【助理判断】"):]
	rest = strings.TrimLeft(rest, "：: 	")
	if j := strings.Index(rest, "\n【"); j >= 0 {
		rest = rest[:j]
	}
	return truncRunes(strings.TrimSpace(rest), 1000)
}

func approvalStatusLabel(s string) string {
	switch s {
	case "awaiting_reason":
		return "待补理由"
	case "archived":
		return "测试残留·已归档"
	case "approved":
		return "已批准"
	case "rejected":
		return "已驳回"
	case "completed":
		return "已处理完"
	default:
		return "未批准"
	}
}

func normalizeApprovals(d *DB) {
	if d.Approvals == nil {
		d.Approvals = []map[string]any{}
	}
	// 一 key 一条：重复 key 保留 updated_at 最新一条
	pos := map[string]int{}
	out := d.Approvals[:0]
	for _, r := range d.Approvals {
		k := strOf(r, "key")
		if k == "" {
			k = strOf(r, "report_key")
		}
		if k == "" {
			continue
		}
		if strOf(r, "key") != k {
			r["key"] = k
		}
		if strOf(r, "report_key") != k {
			r["report_key"] = k
		}
		if t := normalizeApprovalType(strOf(r, "type")); strOf(r, "type") != t {
			r["type"] = t
		}
		if s := strOf(r, "status"); s != "approved" && s != "rejected" && s != "completed" {
			r["status"] = "pending"
		}
		if strOf(r, "level_entered_at") == "" {
			base := strOf(r, "updated_at")
			if base == "" {
				base = strOf(r, "created_at")
			}
			if base != "" {
				setLevelEntered(r, base)
			}
		}
		if i, ok := pos[k]; ok {
			// 同 key 重复行：终局副本优先于未决副本，防旧 pending 副本 updated_at 较新
			// 把老板已批准的终局事项复活回队列；同为终局/未决才比 updated_at。
			newTerm, oldTerm := approvalTerminalKind(r) != "", approvalTerminalKind(out[i]) != ""
			if (newTerm && !oldTerm) ||
				(newTerm == oldTerm && strOf(r, "updated_at") >= strOf(out[i], "updated_at")) {
				out[i] = r
			}
			continue
		}
		pos[k] = len(out)
		out = append(out, r)
	}
	d.Approvals = out
	// 测试残留归档标记（不删数据）：key 含 sync-test 一律 is_test/archived，
	// 之后计数/队列/总览都排除，手机按 archived/is_test 过滤与服务器一致。
	// 助理提交老板但理由不齐：落待补理由（pending_decision=approve，补理由人=助理），
	// 不进 boss_pending；助理补理由后才正式进老板待拍板。
	var assistantRow map[string]any
	for _, m := range d.Members {
		if canonicalLevelName(m) == "助理" {
			assistantRow = m
		}
	}
	for _, r := range d.Approvals {
		// 存量清理：已终局但仍 pending/awaiting/escalated 的记录纠正为终局，
		// boss_pending=false、awaiting 清零，不回助理/上级队列、不再超时升级。
		finalizeTerminalApproval(r)
		if isTestApprovalKey(strOf(r, "key")) {
			r["is_test"] = true
			r["test"] = true
			r["archived"] = true
			if strOf(r, "archived_reason") == "" {
				r["archived_reason"] = "sync-test 测试残留归档，不计待拍板"
			}
		}
		if bossReasonMissing(r) && !boolOf(r["awaiting_reason"]) {
			r["awaiting_reason"] = true
			r["pending_decision"] = "approve"
			by := assistantRow
			if by == nil && (strOf(r, "reporter_name") == "助理" || strOf(r, "reporter_name") == "Jarvis" || strOf(r, "reporter_name") == "小助理") {
				by = map[string]any{"id": int64(num(r["reporter_id"])), "name": strOf(r, "reporter_name")}
			}
			if by != nil {
				r["pending_decision_by_id"] = idOf(by)
				r["pending_decision_by_name"] = strOf(by, "name")
			}
			if strOf(r, "pending_decision_at") == "" {
				at := strOf(r, "updated_at")
				if at == "" {
					at = nowBj()
				}
				r["pending_decision_at"] = at
			}
		}
	}
	repairApprovals(d)
}

// repairApprovals 存量修复（幂等，启动/normalize 时跑）：
// ①批准/驳回记录本身被误注册为 pending（reporter 为批准人、标题含已批准下级）
//
//	→ 落到目标事项推进一层并删误行；无目标则本行改已决定进下一层/完成，绝不 pending。
//
// ②current_level=老板但非助理提交的下层事项 → 降回正确层（助理/凤雏等）或完成，
//
//	不进老板待批准。历史无理由已批准不回滚（修复不查理由）。
func repairApprovals(d *DB) {
	if len(d.Approvals) == 0 {
		return
	}
	memberByName := map[string]map[string]any{}
	for _, m := range d.Members {
		memberByName[strOf(m, "name")] = m
	}
	// ⓪ 审批160类误转修复：常规登记已逐级批到助理层，助理带理由批准文案因含
	// “不作为重大事项/不进老板待拍板”被关键词误判 major 上报，覆盖 reporter/type、
	// 转老板+待补理由。识别该形态后恢复 report 并按助理批准直接 completed。
	for _, r := range d.Approvals {
		body := strOf(r, "body")
		if approvalTerminalKind(r) != "" || !boolOf(r["assistant_submitted"]) ||
			normalizeApprovalType(strOf(r, "type")) != "major" ||
			strOf(r, "current_level") != "老板" || !effectiveAwaitingReason(r) ||
			strings.TrimSpace(strOf(r, "assistant_judgment")) != "" ||
			!(strings.Contains(body, "助理层批准") || strings.Contains(body, "【批准】")) ||
			!(strings.Contains(body, "不作为重大") || strings.Contains(body, "常规登记") || strings.Contains(body, "不进老板")) {
			continue
		}
		reason := extractDecisionReason(body)
		if reason == "" {
			continue
		}
		// 恢复原汇报人（history submit）
		if hist, _ := r["history"].([]any); hist != nil {
			for _, h := range hist {
				if hm, ok := h.(map[string]any); ok && strOf(hm, "action") == "submit" {
					r["reporter_id"] = hm["by_id"]
					r["reporter_name"] = hm["by_name"]
					break
				}
			}
		}
		r["type"] = "report"
		r["assistant_submitted"] = false
		r["current_level"] = "助理"
		r["source"] = "repair"
		clearAwaitingReason(r)
		var assistant map[string]any
		for _, m := range d.Members {
			if canonicalLevelName(m) == "助理" {
				assistant = m
			}
		}
		if assistant == nil {
			assistant = map[string]any{"id": int64(num(r["pending_decision_by_id"])), "name": "助理"}
		}
		c := &tgCtx{d: d, me: assistant}
		c.decideApproval(r, true, assistant, reason, "", "repair", int64(num(r["message_id"])))
	}
	// ① 批准记录误行
	deleted := map[string]bool{}
	keep := d.Approvals[:0]
	for _, r := range d.Approvals {
		if strOf(r, "status") != "pending" || approvalTerminalKind(r) != "" ||
			effectiveAwaitingReason(r) || isTestApprovalRow(r) {
			keep = append(keep, r)
			continue
		}
		text := strings.TrimSpace(strOf(r, "title") + "\n" + strOf(r, "body"))
		author := memberByName[strOf(r, "reporter_name")]
		if author == nil {
			if id := int64(num(r["reporter_id"])); id != 0 {
				for _, m := range d.Members {
					if idOf(m) == id {
						author = m
					}
				}
			}
		}
		approve, reporter, refID, ok := parseDecisionRecord(d, text, author)
		if !ok || author == nil {
			keep = append(keep, r)
			continue
		}
		// 找目标事项：引用消息 key/message_id > 点名汇报人同会话最新未决
		var target map[string]any
		if refID != 0 {
			for _, x := range d.Approvals {
				if strOf(x, "key") != strOf(r, "key") && !deleted[strOf(x, "key")] && (strOf(x, "key") == fmt.Sprintf("message:%d", refID) ||
					int64(num(x["message_id"])) == refID) {
					target = x
					break
				}
			}
		}
		if target == nil && reporter != nil {
			for _, x := range d.Approvals {
				if strOf(x, "key") == strOf(r, "key") || deleted[strOf(x, "key")] || int64(num(x["reporter_id"])) != idOf(reporter) || !isAwaitingDecision(x) {
					continue
				}
				if int64(num(r["session_id"])) != 0 && int64(num(x["session_id"])) != int64(num(r["session_id"])) {
					continue
				}
				if target == nil || strOf(x, "updated_at") > strOf(target, "updated_at") {
					target = x
				}
			}
		}
		if target != nil {
			// 目标已决定则只删误行；未决且当前层与批准人相符（或目标待补理由）才推进
			if isAwaitingDecision(target) &&
				(strOf(target, "current_level") == canonicalLevelName(author) || strOf(target, "current_level") == "") {
				c := &tgCtx{d: d, me: author}
				clearAwaitingReason(target)
				c.decideApproval(target, approve, author, strOf(r, "reason"), "", "repair", int64(num(r["message_id"])))
			}
			deleted[strOf(r, "key")] = true
			continue // 误行删除，不再当未批准
		}
		// 无目标：本行改已决定记录，reporter=被点名下级，approver=作者
		c := &tgCtx{d: d, me: author}
		if reporter != nil {
			r["reporter_id"] = idOf(reporter)
			r["reporter_name"] = strOf(reporter, "name")
		} else {
			r["reporter_id"] = int64(0)
			r["reporter_name"] = nil
		}
		r["current_level"] = canonicalLevelName(author)
		r["source"] = "repair"
		clearAwaitingReason(r)
		c.decideApproval(r, approve, author, strOf(r, "reason"), "", "repair", int64(num(r["message_id"])))
		keep = append(keep, r)
	}
	d.Approvals = keep
	// ② 误入老板层降回
	for _, r := range d.Approvals {
		// 待补理由（含助理提交老板理由不齐）与测试残留不降层不完成，保持原状态等补理由/归档
		if strOf(r, "current_level") != "老板" || !isAwaitingDecision(r) || isBossPendingRow(r) ||
			effectiveAwaitingReason(r) || isTestApprovalRow(r) {
			continue
		}
		reporterName := strOf(r, "reporter_name")
		approverName := strOf(r, "approver_name")
		// 助理提交重大/偏离/漏洞但标记缺失：补标记进老板队列
		if (reporterName == "助理" || reporterName == "Jarvis" || reporterName == "小助理") &&
			normalizeApprovalType(strOf(r, "type")) != "report" {
			r["assistant_submitted"] = true
			continue
		}
		if boolOf(r["assistant_submitted"]) && strings.TrimSpace(strOf(r, "assistant_judgment")) != "" {
			continue // 助理带判断提交，合法老板待批准
		}
		r["assistant_submitted"] = false
		switch {
		case approverName == "助理" || approverName == "Jarvis" || approverName == "小助理" ||
			reporterName == "助理" || reporterName == "Jarvis" || reporterName == "小助理" ||
			reporterName == "老板" || reporterName == "群主":
			// 助理已批准普通事项/助理或老板自己的普通事项：直接完成，不进老板
			now := strOf(r, "updated_at")
			if now == "" {
				now = nowBj()
			}
			r["status"] = "completed"
			r["decision_status"] = "approved"
			r["current_level"] = ""
			r["next_level"] = ""
			r["completed"] = true
			if strOf(r, "completed_at") == "" {
				r["completed_at"], r["confirmed_at"] = now, now
			}
			if strOf(r, "execution_status") == "" {
				r["execution_status"] = "completed"
				r["execution_completed_at"] = now
			}
		case approverName != "" && approvalChainNext[approverName] != "":
			// 已批准到某层后误跳老板：降回该批准人的下一层（如凤雏批准→助理）
			r["current_level"] = approvalChainNext[approverName]
			r["next_level"] = approvalChainNext[r["current_level"].(string)]
		default:
			// 未批准下层误直达老板：降回汇报人首层（如卧龙→凤雏、凤雏/潘凤→助理）
			lvl := reporterLevel(reporterName, "")
			if lvl == "" || lvl == "老板" {
				lvl = "助理"
			}
			r["current_level"] = lvl
			r["next_level"] = approvalChainNext[lvl]
		}
	}
}

func clearAwaitingReason(r map[string]any) {
	r["awaiting_reason"] = false
	r["pending_decision"] = nil
	r["pending_decision_by_id"] = int64(0)
	r["pending_decision_by_name"] = nil
	r["pending_decision_at"] = nil
	r["pending_decision_message_id"] = int64(0)
}

func (c *tgCtx) approvalByKey(key string) map[string]any {
	for _, r := range c.d.Approvals {
		if strOf(r, "key") == key {
			return r
		}
	}
	return nil
}

func approvalRow(r map[string]any) map[string]any {
	rawSt := strOf(r, "status")
	st := approvalExposedStatus(r) // 待补理由/测试残留对外状态明确，不冒充 pending 待拍板
	terminal := approvalTerminalKind(r)
	cur := strOf(r, "current_level")
	next := strOf(r, "next_level")
	if terminal != "" {
		// 终局 awaiting 清零：即使存量行还没被 normalize 纠正，对外也不挂当前层/队列
		cur = ""
		if terminal == "completed" {
			next = ""
		} else if next == "" {
			next = strOf(r, "reporter_name")
		}
	}
	awaitingReason := effectiveAwaitingReason(r)
	isTest := isTestApprovalRow(r)
	processed := terminal != ""
	archived := approvalArchived(r)
	read := approvalRead(r)
	// awaiting_approval 只算真待当前层决定：待补理由/测试残留/已终局都不算
	awaiting := isAwaitingDecision(r) && !awaitingReason
	completed := terminal == "completed"
	processing := "processing"
	display := "处理中待确认"
	if completed {
		processing, display = "completed", "处理完成"
	} else if terminal == "rejected" {
		processing, display = "rejected", "已驳回"
	} else if rawSt == "approved" {
		display = "已批准·进下一层"
	}
	bossPending := isBossPendingRow(r)
	if awaitingReason {
		processing, display = "awaiting_reason", "待补理由"
	}
	if isTest && !processed {
		processing, display = "archived", "测试残留·已归档"
	}
	// 终局 pending_decision/escalated 对外清零，与 awaiting_reason=false 一致
	var pendDec, pendByName, pendAt, escFrom, escAt, escReason any
	var pendByID, pendMsgID int64
	escalated := false
	if terminal == "" {
		pendDec, pendByName, pendAt = r["pending_decision"], r["pending_decision_by_name"], r["pending_decision_at"]
		pendByID = int64(num(r["pending_decision_by_id"]))
		pendMsgID = int64(num(r["pending_decision_message_id"]))
		escalated = boolOf(r["escalated"])
		escFrom, escAt, escReason = r["escalated_from"], r["escalated_at"], r["escalation_reason"]
	}
	row := map[string]any{
		"id": idOf(r), "key": strOf(r, "key"), "report_key": strOf(r, "key"),
		"title": r["title"], "status": st, "raw_status": rawSt, "status_label": approvalStatusLabel(st),
		"current_level": cur, "next_level": next,
		"awaiting_level": cur, "awaiting_approval": awaiting,
		// boss_pending：仅助理提交、当前层老板、理由齐全未决；下层/待补理由/测试残留不算
		"boss_pending": bossPending, "is_boss_pending": bossPending, "pending_for_boss": bossPending,
		"awaiting_reason": awaitingReason, "reason_complete": approvalReasonComplete(r),
		// 手机一致计数标记：read 未读、processed 已处理完、archived/is_test 归档测试残留
		"read": read, "is_read": read, "unread": !read,
		"processed": processed, "is_processed": processed,
		"archived": archived, "is_archived": archived,
		"is_test": isTest, "test": isTest, "archived_reason": r["archived_reason"],
		"pending_decision":            pendDec,
		"pending_decision_by_id":      pendByID,
		"pending_decision_by_name":    pendByName,
		"pending_decision_at":         pendAt,
		"pending_decision_message_id": pendMsgID,
		"due_at":                      approvalDueAt(r), "overdue": approvalOverdue(r),
		"level_entered_at": r["level_entered_at"], "escalate_at": approvalEscalateAt(r),
		"escalated": escalated, "escalated_from": escFrom,
		"escalated_at": escAt, "escalation_reason": escReason,
		"age_minutes": approvalAgeMinutes(r), "last_reminded_at": r["last_reminded_at"],
		"body":      r["body"],
		"is_final":  processed,
		"completed": completed, "is_completed": completed,
		"processing_status": processing, "display_status": display, "state": processing,
		"decision_status": r["decision_status"], "execution_status": r["execution_status"],
		"execution_completed_at": r["execution_completed_at"],
		"completed_at":           r["completed_at"], "completed_by_id": int64(num(r["completed_by_id"])),
		"completed_by_name": r["completed_by_name"],
		"confirmed_at":      r["confirmed_at"], "confirmed_by_id": int64(num(r["confirmed_by_id"])),
		"confirmed_by_name": r["confirmed_by_name"],
		"type":              normalizeApprovalType(strOf(r, "type")), "category": normalizeApprovalType(strOf(r, "type")),
		"type_label":          approvalTypeLabel(strOf(r, "type")),
		"assistant_submitted": r["assistant_submitted"] == true || num(r["assistant_submitted"]) != 0,
		"assistant_judgment":  r["assistant_judgment"],
		"boss_decision":       r["boss_decision"], "boss_decision_source": r["boss_decision_source"],
		"boss_decided_at": r["boss_decided_at"], "boss_decision_reason": r["boss_decision_reason"],
		"boss_decided_by_id": int64(num(r["boss_decided_by_id"])), "boss_decided_by_name": r["boss_decided_by_name"],
		"boss_decision_recorded_by_id":   int64(num(r["boss_decision_recorded_by_id"])),
		"boss_decision_recorded_by_name": r["boss_decision_recorded_by_name"],
		"reporter_id":                    int64(num(r["reporter_id"])), "reporter_name": r["reporter_name"],
		"approver_id": int64(num(r["approver_id"])), "approver_name": r["approver_name"],
		"reason": r["reason"], "source": r["source"],
		"message_id": int64(num(r["message_id"])), "session_id": int64(num(r["session_id"])),
		"project_id": int64(num(r["session_id"])),
		"created_at": r["created_at"], "updated_at": r["updated_at"], "decided_at": r["decided_at"],
		"history": r["history"],
	}
	for k, v := range receiptFields(r) {
		row[k] = v
	}
	return row
}

// approvalMarkersForMessage 汇报消息行透出与审批列表一致的计数标记，
// 手机从消息列表算未读/待拍板时与 approval_counts 同口径，不把已处理/测试残留算未读。
func approvalMarkersForMessage(d *DB, m map[string]any) map[string]any {
	out := map[string]any{"boss_pending": false, "assistant_submitted": false,
		"awaiting_reason": false, "approval_status": "", "read": true, "is_read": true,
		"unread": false, "processed": false, "archived": false, "is_test": false, "test": false}
	body := strOf(m, "body")
	if strings.Contains(strings.ToLower(body), "sync-test") {
		out["archived"], out["is_test"], out["test"] = true, true, true
		out["approval_status"] = "archived"
	}
	key := strOf(m, "approval_key")
	if key == "" {
		key = extractApprovalKey(body)
	}
	for _, r := range d.Approvals {
		if int64(num(r["message_id"])) == idOf(m) || (key != "" && strOf(r, "key") == key) ||
			strOf(r, "key") == fmt.Sprintf("message:%d", idOf(m)) {
			row := approvalRow(r)
			for _, k := range []string{"boss_pending", "assistant_submitted", "awaiting_reason",
				"reason_complete", "read", "is_read", "unread", "processed", "archived",
				"is_test", "test", "current_level"} {
				out[k] = row[k]
			}
			out["approval_status"] = row["status"]
			if strOf(m, "approval_key") == "" {
				out["approval_key"] = strOf(r, "key")
			}
			return out
		}
	}
	return out
}

func (c *tgCtx) approvalsList(status, key string, sessionID int64, limit int) []map[string]any {
	rows := append([]map[string]any{}, c.d.Approvals...)
	sort.SliceStable(rows, func(i, j int) bool {
		if strOf(rows[i], "updated_at") != strOf(rows[j], "updated_at") {
			return strOf(rows[i], "updated_at") > strOf(rows[j], "updated_at")
		}
		return idOf(rows[i]) > idOf(rows[j])
	})
	out := []map[string]any{}
	for _, r := range rows {
		if key != "" && strOf(r, "key") != key {
			continue
		}
		if status != "" {
			// 按对外 status 过滤：pending 不含待补理由/测试残留，另有 awaiting_reason/archived/boss_pending
			st := approvalExposedStatus(r)
			match := st == status ||
				(status == "approved" && approvalTerminalKind(r) == "completed") ||
				(status == "completed" && approvalTerminalKind(r) == "completed") ||
				(status == "rejected" && approvalTerminalKind(r) == "rejected") ||
				(status == "processing" && isAwaitingDecision(r) && !effectiveAwaitingReason(r)) ||
				(status == "boss_pending" && isBossPendingRow(r)) ||
				(status == "processed" && approvalProcessed(r)) ||
				(status == "unread" && !approvalRead(r))
			if !match {
				continue
			}
		}
		if sessionID != 0 && int64(num(r["session_id"])) != sessionID {
			continue
		}
		out = append(out, approvalRow(r))
		if limit > 0 && len(out) >= limit {
			break
		}
	}
	return out
}

// approvalCounts 计数口径（与 approvalRow 字段逐行一致，手机可复算）：
// total=非测试事项总数（total_all 含测试残留，test_archived=测试残留数）；
// pending=对外 status=pending（不含待补理由/测试残留）；awaiting=真待当前层决定
// （不含待补理由）；awaiting_reason=待补理由；boss_pending/pending_boss=仅助理提交、
// 当前层老板、理由齐全未决，老板待拍板/项目红字只看这个数；unread=read=false 的
// 非测试事项（已处理/已归档不凑未读）；processed/archived 与行标记一致。
func approvalCounts(d *DB) map[string]any {
	pending, approved, rejected, awaiting, completed, bossPending := 0, 0, 0, 0, 0, 0
	awaitingReason, overdue, processed, archived, unread, readCnt, testArchived, total := 0, 0, 0, 0, 0, 0, 0, 0
	byType := map[string]int{}
	for _, r := range d.Approvals {
		if isTestApprovalRow(r) {
			testArchived++
			archived++
			continue // 测试残留不进任何待拍板/pending/awaiting/未读计数
		}
		total++
		switch approvalExposedStatus(r) {
		case "pending":
			pending++
		case "awaiting_reason":
			awaitingReason++
		}
		// 终局口径计数：boss_decision 已记录但 status 仍 pending 的存量行也算 completed/rejected
		switch approvalTerminalKind(r) {
		case "completed":
			approved++
			completed++
		case "rejected":
			rejected++
		default:
			if strOf(r, "status") == "approved" {
				approved++
			}
		}
		if isAwaitingDecision(r) && !effectiveAwaitingReason(r) {
			awaiting++
			byType[normalizeApprovalType(strOf(r, "type"))]++
		}
		if isBossPendingRow(r) {
			bossPending++
		}
		if approvalOverdue(r) {
			overdue++
		}
		if approvalProcessed(r) {
			processed++
		}
		if approvalArchived(r) {
			archived++
		}
		if approvalRead(r) {
			readCnt++
		} else {
			unread++
		}
	}
	return map[string]any{"total": total, "total_all": len(d.Approvals),
		"pending": pending, "approved": approved, "rejected": rejected,
		"awaiting": awaiting, "boss_pending": bossPending, "pending_boss": bossPending,
		"awaiting_reason": awaitingReason, "overdue": overdue,
		"completed": completed, "processed": processed, "archived": archived,
		"test_archived": testArchived, "unread": unread, "read": readCnt,
		"awaiting_by_type": byType}
}

// approvalListCounts 按本次返回的列表行复算计数，计数与列表逐行一致（截断/过滤后也不冒充全局）。
func approvalListCounts(rows []map[string]any) map[string]any {
	c := map[string]any{"total": len(rows), "pending": 0, "awaiting": 0,
		"boss_pending": 0, "pending_boss": 0, "awaiting_reason": 0,
		"processed": 0, "archived": 0, "test_archived": 0, "unread": 0, "read": 0,
		"completed": 0, "rejected": 0, "approved": 0}
	inc := func(k string) { c[k] = c[k].(int) + 1 }
	for _, r := range rows {
		switch strOf(r, "status") {
		case "pending":
			inc("pending")
		case "awaiting_reason":
			inc("awaiting_reason")
		case "completed":
			inc("completed")
			inc("approved")
		case "approved":
			inc("approved")
		case "rejected":
			inc("rejected")
		}
		if r["awaiting_approval"] == true {
			inc("awaiting")
		}
		if r["boss_pending"] == true {
			inc("boss_pending")
			inc("pending_boss")
		}
		if r["processed"] == true {
			inc("processed")
		}
		if r["archived"] == true {
			inc("archived")
		}
		if r["is_test"] == true {
			inc("test_archived")
		}
		if r["read"] == true {
			inc("read")
		} else {
			inc("unread")
		}
	}
	return c
}

// myApprovalQueue 当前成员待处理队列：current_level=本人且未决（含本人待补理由项）；
// 老板只见助理提交（boss_pending），下层事项不进老板队列。
func (c *tgCtx) myApprovalQueue() []map[string]any {
	meLevel := canonicalLevelName(c.me)
	out := []map[string]any{}
	for _, r := range c.d.Approvals {
		if approvalTerminalKind(r) != "" || !isAwaitingDecision(r) {
			continue // 已终局/测试残留不进助理/上级/老板任何队列
		}
		awaitingReason := effectiveAwaitingReason(r)
		// 待补理由只进补理由人（或理由不齐时的助理）队列，不进当前层/老板队列冒充待拍板
		escalatedToAssistant := boolOf(r["escalated"]) && strOf(r, "current_level") == "助理"
		mine := (!awaitingReason && strOf(r, "current_level") == meLevel) ||
			(awaitingReason && !escalatedToAssistant && int64(num(r["pending_decision_by_id"])) == c.meID()) ||
			(awaitingReason && int64(num(r["pending_decision_by_id"])) == 0 && c.isAssistantMember(c.me)) ||
			(awaitingReason && boolOf(r["escalated"]) && strOf(r, "current_level") == "助理" && c.isAssistantMember(c.me))
		if !mine {
			continue
		}
		if meLevel == "老板" && !isBossPendingRow(r) {
			continue
		}
		out = append(out, approvalRow(r))
	}
	sort.SliceStable(out, func(i, j int) bool {
		if out[i]["overdue"] != out[j]["overdue"] {
			return out[i]["overdue"] == true
		}
		return strOf(out[i], "due_at") < strOf(out[j], "due_at")
	})
	return out
}

func (c *tgCtx) memberByLevel(level string) map[string]any {
	for _, m := range c.d.Members {
		if canonicalLevelName(m) == level {
			return m
		}
	}
	return nil
}

// addApprovalMention 给指定成员 must_reply 提及（结构化上报/进下一层/驳回/待补理由/超时）。
func (c *tgCtx) addApprovalMention(to, from map[string]any, body string, sessionID, messageID int64, trigger string) {
	if to == nil || from == nil || idOf(to) == idOf(from) {
		return
	}
	// 同消息同人不重复建提及（回执反馈+抄送同为助理时曾双份待回复）
	for _, mn := range c.d.Mentions {
		if int64(num(mn["message_id"])) == messageID && int64(num(mn["to_member_id"])) == idOf(to) &&
			mentionOpen(mn) {
			return
		}
	}
	// 跨组收件人提及改落总聊天，不串进分组群
	sessionID = c.mentionSessionFor(to, sessionID)
	var sidVal any
	if sessionID != 0 {
		sidVal = sessionID
	}
	c.d.Mentions = append(c.d.Mentions, map[string]any{
		"id": nextID(c.d.Mentions), "message_id": messageID, "from_member_id": idOf(from),
		"session_id": sidVal, "discussion": false, "channel": "report",
		"to_member_id": idOf(to), "body": body, "status": "pending", "trigger_type": trigger,
		"must_reply": int64(1), "created_at": nowBj(), "acked_at": nil, "replied_at": nil, "reply_message_id": nil})
	c.wakeBump([]int64{idOf(to)})
}

// postApprovalMessage 群里发结构化消息（channel=report）；直接落消息不经文字批准识别，防自触发。
func (c *tgCtx) postApprovalMessage(sender map[string]any, body string, sessionID int64) int64 {
	if sender == nil {
		sender = c.me
	}
	// 跨组发送人结构化消息改落总聊天，不串进分组群（批准链照常）
	sessionID = c.approvalSessionFor(sender, sessionID)
	var sidVal any
	if sessionID != 0 {
		sidVal = sessionID
		c.touchSession(sessionID)
	}
	id := nextID(c.d.Messages)
	c.d.Messages = append(c.d.Messages, map[string]any{"id": id, "member_id": idOf(sender),
		"session_id": sidVal, "project_id": sidVal, "discussion": false, "channel": "report",
		"file_id": nil, "body": body, "created_at": nowBj()})
	return id
}

// notifyApprovalNext 批准/驳回后双通知：下一处理人（进下一层）+ 被批准人回执要求。
// 被批准人必须回馈已收到→已执行→已完成（approval_receipt），批准才算闭环有效。
func (c *tgCtx) notifyApprovalNext(r map[string]any, actor map[string]any, approve bool) {
	if isTestApprovalRow(r) {
		return // 测试残留不发提及，避免假未读
	}
	sid := int64(num(r["session_id"]))
	key := strOf(r, "key")
	title := strOf(r, "title")
	mode := normalizeMode(strOf(r, "mode"))
	head := replyHeaderText(mode, firstNonEmpty(strOf(r, "task_name"), title), true, true)
	reporter := c.memberByID(int64(num(r["reporter_id"])))
	decisionLabel := "已驳回"
	if approve {
		decisionLabel = "已批准"
	}
	// 1) 被批准人回执通知（完成/进下一层/驳回都要回馈）
	if reporter != nil && (actor == nil || idOf(reporter) != idOf(actor)) &&
		strOf(r, "receipt_status") != "" {
		body := fmt.Sprintf("%s\n【批准回执·待回馈】key=%s 事项「%s」%s，决定人：%s，理由：%s\n@%s 请立刻回馈是否已收到批准，并随后回馈是否已执行、是否已完成：action=approval_receipt，字段 key=%s、stage=acknowledged/executing/completed（已收到/已执行/已完成）。10分钟未回馈自动提醒你和助理；未回馈不算闭环。",
			head, key, title, decisionLabel, strOf(actor, "name"), strOf(r, "reason"),
			strOf(reporter, "name"), key)
		mid := c.postApprovalMessage(actor, body, sid)
		trigger := "approval_receipt"
		if !approve {
			trigger = "approval_rejected"
		}
		c.addApprovalMention(reporter, actor, body, sid, mid, trigger)
	}
	if !approve {
		return
	}
	cur := strOf(r, "current_level")
	if cur == "" || strOf(r, "status") == "completed" {
		return
	}
	next := c.memberByLevel(cur)
	if next == nil {
		return
	}
	body := fmt.Sprintf("%s\n【结构化上报·进下一层】key=%s 事项「%s」上报人：%s 已批准层：%s 待处理上级：%s\n请用 approval_decide 批准/驳回并带理由；批准后被批准人须 approval_receipt 回馈已收到/已执行/已完成。",
		head, key, title, strOf(r, "reporter_name"), strOf(actor, "name"), cur)
	mid := c.postApprovalMessage(actor, body, sid)
	c.addApprovalMention(next, actor, body, sid, mid, "approval_pending")
	if strOf(r, "reporter_name") == "潘凤" && cur == "助理" {
		if pm := c.memberByLevel("凤雏"); pm != nil && idOf(pm) != idOf(actor) {
			c.d.Mentions = append(c.d.Mentions, map[string]any{
				"id": nextID(c.d.Mentions), "message_id": mid, "from_member_id": idOf(actor),
				"session_id": r["session_id"], "discussion": false, "channel": "report",
				"to_member_id": idOf(pm), "body": body + "\n（抄送凤雏，决定权在助理）", "status": "acked",
				"trigger_type": "approval_cc", "must_reply": int64(0), "created_at": nowBj(),
				"acked_at": nowBj(), "replied_at": nil, "reply_message_id": nil})
		}
	}
}

// remindOverdueReceipts 回执超时提醒：待回馈超10分钟提醒被批准人+助理，30分钟内不重复。
// 返回是否改动数据（调用方 save）。在队列/列表读取时顺带扫描，不另开轮询。
func (c *tgCtx) remindOverdueReceipts() bool {
	changed := false
	for _, r := range c.d.Approvals {
		if isTestApprovalRow(r) || !receiptOverdue(r) {
			continue
		}
		if t := parseBj(strOf(r, "receipt_reminded_at")); !t.IsZero() &&
			time.Since(t) < 30*time.Minute {
			continue
		}
		r["receipt_reminded_at"] = nowBj()
		changed = true
		sid := int64(num(r["session_id"]))
		key, title := strOf(r, "key"), strOf(r, "title")
		head := replyHeaderText(strOf(r, "mode"),
			firstNonEmpty(strOf(r, "task_name"), title), true, true)
		reporter := c.memberByID(int64(num(r["reporter_id"])))
		actor := c.assistant()
		if actor == nil {
			actor = c.me
		}
		body := fmt.Sprintf("%s\n【批准回执·超时提醒】key=%s 事项「%s」已%s超10分钟未回馈（当前：%s）。@%s 请立刻 approval_receipt 回馈已收到/已执行/已完成；助理同步督促，批准未回馈不算闭环。",
			head, key, title, map[bool]string{true: "批准", false: "驳回"}[strOf(r, "receipt_decision") == "approve"],
			receiptLabel(strOf(r, "receipt_status")), strOf(r, "reporter_name"))
		mid := c.postApprovalMessage(actor, body, sid)
		if reporter != nil {
			c.addApprovalMention(reporter, actor, body, sid, mid, "approval_receipt_overdue")
		}
		if asst := c.assistant(); asst != nil && reporter != nil && idOf(asst) != idOf(reporter) {
			c.addApprovalMention(asst, actor, body, sid, mid, "approval_receipt_overdue_cc")
		}
	}
	return changed
}

// myReceiptQueue 当前成员待回馈的批准回执（被批准人队列）。
func (c *tgCtx) myReceiptQueue() []map[string]any {
	out := []map[string]any{}
	for _, r := range c.d.Approvals {
		if isTestApprovalRow(r) || int64(num(r["reporter_id"])) != c.meID() {
			continue
		}
		st := strOf(r, "receipt_status")
		if st == "pending_ack" || st == "acknowledged" || st == "executing" {
			out = append(out, approvalRow(r))
		}
	}
	return out
}

// bossMember 老板成员（决定人记老板而非记录的助理）；成员表无老板时构造占位老板。
func (c *tgCtx) bossMember() map[string]any {
	if b := c.memberByLevel("老板"); b != nil {
		return b
	}
	if c.isAdmin() || isBossLevel(c.me) {
		return c.me
	}
	return map[string]any{"id": int64(0), "name": "老板", "role": "admin", "duty": ""}
}

// recordBossDecision 主聊天拍板同步落状态：复用 decideApproval（批准→completed 处理完成、
// 驳回→rejected），决定人记老板，另记 boss_decision/source/decided_at 与记录人，
// 群里发一条结构化通知（驳回另给汇报人 must_reply 提及，与 notifyApprovalNext 驳回口径一致）。
// 调用方须先校验：仅助理/老板、事项 boss_pending、未重复记录。返回通知消息 id。
func (c *tgCtx) recordBossDecision(r map[string]any, approve bool, reason, source string) int64 {
	boss := c.bossMember()
	decision := "reject"
	if approve {
		decision = "approve"
	}
	r = c.decideApproval(r, approve, boss, reason, "", source, 0)
	now := strOf(r, "decided_at")
	if now == "" {
		now = nowBj()
	}
	r["boss_decision"] = decision
	r["boss_decision_source"] = source
	r["boss_decided_at"] = now
	if reason != "" {
		r["boss_decision_reason"] = truncRunes(reason, 500)
	} else {
		r["boss_decision_reason"] = nil
	}
	r["boss_decided_by_id"] = idOf(boss)
	r["boss_decided_by_name"] = strOf(boss, "name")
	r["boss_decision_recorded_by_id"] = c.meID()
	r["boss_decision_recorded_by_name"] = strOf(c.me, "name")
	// 老板批准/驳回直接终局：清 current/awaiting/escalated，绝不超时升级回助理自批
	finalizeTerminalApproval(r)
	appendApprovalHistory(r, map[string]any{"action": "boss_decision_record", "decision": decision,
		"source": source, "by_id": idOf(boss), "by_name": strOf(boss, "name"),
		"recorded_by_id": c.meID(), "recorded_by_name": strOf(c.me, "name"),
		"reason": r["boss_decision_reason"], "at": now})
	label, state := "已驳回", "已驳回，退回整改后重新 report_submit 上报"
	if approve {
		label, state = "已批准", "处理完成"
	}
	reasonText := reason
	if reasonText == "" {
		reasonText = "（老板未填理由）"
	}
	body := fmt.Sprintf("【老板拍板同步·%s】key=%s 事项「%s」上报人：%s 老板决定：%s 来源：%s（主聊天批准/不批准同步）记录人：%s 理由：%s\n状态：%s，手机待拍板已同步移出。",
		label, strOf(r, "key"), strOf(r, "title"), strOf(r, "reporter_name"), label, source,
		strOf(c.me, "name"), reasonText, state)
	mid := c.postApprovalMessage(c.me, body, int64(num(r["session_id"])))
	if !approve {
		if reporter := c.memberByID(int64(num(r["reporter_id"]))); reporter != nil {
			c.addApprovalMention(reporter, c.me, body, int64(num(r["session_id"])), mid, "approval_rejected")
		}
	}
	return mid
}

// checkApprovalTimeouts 超时未处理提醒：请求时检查，last_reminded_at 去重至少30分钟一次，
// 批准/驳回/完成后不再提醒（只查未决与待补理由）。扫描时先把已终局存量行纠正为终局
// 并跳过（清理改动计入返回值，调用方据此保存）。返回提醒数+终局清理数。
func (c *tgCtx) checkApprovalTimeouts() int {
	reminded := 0
	now := time.Now()
	for _, r := range c.d.Approvals {
		if approvalTerminalKind(r) != "" {
			if finalizeTerminalApproval(r) {
				reminded++
			}
			continue
		}
		if !approvalOverdue(r) {
			continue
		}
		if last := parseBj(strOf(r, "last_reminded_at")); !last.IsZero() && now.Sub(last) < 30*time.Minute {
			continue
		}
		level := strOf(r, "current_level")
		to := c.memberByLevel(level)
		if effectiveAwaitingReason(r) {
			to = c.memberByID(int64(num(r["pending_decision_by_id"])))
			if to != nil {
				level = canonicalLevelName(to)
			}
		}
		if to == nil {
			continue
		}
		from := c.assistant()
		if from == nil || idOf(from) == idOf(to) {
			from = c.memberByID(int64(num(r["reporter_id"])))
		}
		if from == nil || idOf(from) == idOf(to) {
			for _, m := range c.d.Members {
				if strOf(m, "role") == "admin" {
					from = m
				}
			}
		}
		if from == nil || idOf(from) == idOf(to) {
			continue
		}
		kind := "待处理"
		if effectiveAwaitingReason(r) {
			kind = "待补理由"
		}
		body := fmt.Sprintf("【结构化上报·超时提醒】key=%s 事项「%s」%s上级：%s 已超时（due_at=%s）\n请尽快 approval_decide 批准/驳回并带理由；待补理由请补理由后才推进。",
			strOf(r, "key"), strOf(r, "title"), kind, level, approvalDueAt(r))
		mid := c.postApprovalMessage(from, body, int64(num(r["session_id"])))
		c.addApprovalMention(to, from, body, int64(num(r["session_id"])), mid, "approval_timeout")
		r["last_reminded_at"] = nowBj()
		reminded++
	}
	return reminded
}

// setLevelEntered 记录进入当前层时间，escalate_at=+10分钟（上级未处理自动升级助理）。
func setLevelEntered(r map[string]any, at string) {
	if at == "" {
		at = nowBj()
	}
	r["level_entered_at"] = at
	if t := parseBj(at); !t.IsZero() {
		r["escalate_at"] = t.Add(10 * time.Minute).Format("2006-01-02 15:04:05")
	}
}

func approvalEscalateAt(r map[string]any) string {
	if approvalTerminalKind(r) != "" {
		return "" // 已终局绝不超时升级
	}
	if s := strOf(r, "escalate_at"); s != "" {
		return s
	}
	base := strOf(r, "level_entered_at")
	if base == "" {
		base = strOf(r, "updated_at")
	}
	if base == "" {
		base = strOf(r, "created_at")
	}
	if t := parseBj(base); !t.IsZero() {
		return t.Add(10 * time.Minute).Format("2006-01-02 15:04:05")
	}
	return ""
}

// checkApprovalEscalations 上级10分钟未批准自动进助理（防掉线卡项目）：
// 未决（含待补理由，保留 pending_decision）且 current 不是助理/老板且超 escalate_at
// → current=助理、escalated 标记、历史留痕、助理 must_reply、通知原上级与汇报人。
// 当前已是助理超10分钟只提醒助理（30分钟去重）不进老板；老板层不升级。
// 已终局（completed/rejected/老板已决定/boss_decision 已记录）绝不升级：扫描时先纠正
// 为终局（清 current/awaiting/escalated）并跳过，防老板批准后回助理自批死锁。
// 返回升级+提醒+终局清理数。
func (c *tgCtx) checkApprovalEscalations() int {
	changed := 0
	now := time.Now()
	for _, r := range c.d.Approvals {
		if approvalTerminalKind(r) != "" {
			if finalizeTerminalApproval(r) {
				changed++
			}
			continue
		}
		if isTestApprovalRow(r) || (!isAwaitingDecision(r) && !effectiveAwaitingReason(r)) {
			continue
		}
		cur := strOf(r, "current_level")
		if cur == "" || cur == "老板" {
			continue
		}
		escAt := parseBj(approvalEscalateAt(r))
		if escAt.IsZero() || !now.After(escAt) {
			continue
		}
		// 审批新规超时自动通过：低风险/普通report 10分钟未处理自动通过不卡活；重大才升级助理
		if normalizeApprovalType(strOf(r, "type")) == "report" && strOf(r, "risk") != "high" && !effectiveAwaitingReason(r) {
			actor := c.memberByLevel(cur)
			if actor == nil {
				actor = c.assistant()
			}
			if actor != nil {
				c.decideApproval(r, true, actor, "10分钟未处理，低风险自动通过（审批新规）", "", "auto_timeout", 0)
				r["auto_approved"] = true
				changed++
				continue
			}
		}
		assistant := c.assistant()
		if assistant == nil {
			assistant = c.memberByLevel("助理")
		}
		if assistant == nil {
			continue
		}
		if cur == "助理" {
			if last := parseBj(strOf(r, "last_reminded_at")); !last.IsZero() && now.Sub(last) < 30*time.Minute {
				continue
			}
			from := c.memberByID(int64(num(r["reporter_id"])))
			if from == nil || idOf(from) == idOf(assistant) {
				continue
			}
			body := fmt.Sprintf("【结构化上报·助理待处理提醒】key=%s 事项「%s」已在助理层超过10分钟，请批准/驳回并带理由；普通事项助理批准即完成，不进老板。",
				strOf(r, "key"), strOf(r, "title"))
			mid := c.postApprovalMessage(from, body, int64(num(r["session_id"])))
			c.addApprovalMention(assistant, from, body, int64(num(r["session_id"])), mid, "approval_timeout")
			r["last_reminded_at"] = nowBj()
			changed++
			continue
		}
		fromLevel := cur
		origSuperior := c.memberByLevel(fromLevel)
		if boolOf(r["awaiting_reason"]) && int64(num(r["pending_decision_by_id"])) != 0 {
			if m := c.memberByID(int64(num(r["pending_decision_by_id"]))); m != nil {
				origSuperior = m
			}
		}
		r["escalated"] = true
		r["escalated_from"] = fromLevel
		r["escalated_at"] = nowBj()
		r["escalation_reason"] = "上级10分钟未处理（掉线防卡）"
		r["current_level"] = "助理"
		r["next_level"] = "老板"
		r["updated_at"] = nowBj()
		setLevelEntered(r, nowBj())
		appendApprovalHistory(r, map[string]any{"action": "escalate", "from_level": fromLevel,
			"to_level": "助理", "reason": r["escalation_reason"], "at": nowBj(),
			"awaiting_reason": boolOf(r["awaiting_reason"]), "pending_decision": r["pending_decision"]})
		body := fmt.Sprintf("【结构化上报·超时升级助理】key=%s 事项「%s」上报人：%s 原待处理上级：%s 10分钟未处理，已自动升级助理处理（掉线防卡）。助理请 approval_decide 批准/驳回并带理由；普通批准即完成，重大/助理提交才进老板。",
			strOf(r, "key"), strOf(r, "title"), strOf(r, "reporter_name"), fromLevel)
		if boolOf(r["awaiting_reason"]) {
			body += fmt.Sprintf("\n该事项原上级已决定待补理由（pending_decision=%s），保留待补状态，助理补理由决定后才推进。",
				strOf(r, "pending_decision"))
		}
		mid := c.postApprovalMessage(assistant, body, int64(num(r["session_id"])))
		sender := c.memberByID(int64(num(r["reporter_id"])))
		if sender == nil || idOf(sender) == idOf(assistant) {
			sender = origSuperior
		}
		if sender != nil && idOf(sender) != idOf(assistant) {
			c.addApprovalMention(assistant, sender, body, int64(num(r["session_id"])), mid, "approval_escalated")
		}
		for _, to := range []map[string]any{origSuperior, c.memberByID(int64(num(r["reporter_id"])))} {
			if to == nil || idOf(to) == idOf(assistant) {
				continue
			}
			c.d.Mentions = append(c.d.Mentions, map[string]any{
				"id": nextID(c.d.Mentions), "message_id": mid, "from_member_id": idOf(assistant),
				"session_id": r["session_id"], "discussion": false, "channel": "report",
				"to_member_id": idOf(to), "body": body, "status": "acked",
				"trigger_type": "approval_escalated_notice", "must_reply": int64(0),
				"created_at": nowBj(), "acked_at": nowBj(), "replied_at": nil, "reply_message_id": nil})
		}
		changed++
	}
	return changed
}

// approvalBackgroundLoop 后台约1分钟检查超时升级/提醒（主数据+隔离软件数据），有变化保存并推送。
func approvalBackgroundLoop() {
	for {
		time.Sleep(time.Minute)
		tgMu.Lock()
		type target struct {
			d     *DB
			save  func()
			scope string
		}
		targets := []target{{&db, saveDB, "main"}}
		for name, d := range appDBs {
			n := name
			targets = append(targets, target{d, func() { saveApp(n) }, "app:" + n})
		}
		for _, t := range targets {
			if t.d == nil || len(t.d.Approvals) == 0 {
				continue
			}
			normalizeApprovals(t.d)
			c := &tgCtx{d: t.d, scope: t.scope}
			c.me = c.assistant()
			if c.me == nil && len(t.d.Members) > 0 {
				c.me = t.d.Members[0]
			}
			if c.me == nil {
				continue
			}
			if c.checkApprovalEscalations()+c.checkApprovalTimeouts() > 0 {
				t.save()
				publishSSELocked(t.scope, t.d, "approval_changed", c.meID())
			}
		}
		tgMu.Unlock()
	}
}

func appendApprovalHistory(r map[string]any, ev map[string]any) {
	hist, _ := r["history"].([]any)
	hist = append(hist, ev)
	if len(hist) > 50 {
		hist = hist[len(hist)-50:]
	}
	r["history"] = hist
}

// upsertApprovalPending 注册/重报汇报为未批准；已决定同 key 重报视为整改重报，重置未批准并留历史。
func (c *tgCtx) upsertApprovalPending(key, title string, reporter map[string]any, sessionID, messageID int64, currentLevel, source string) map[string]any {
	if key == "" {
		return nil
	}
	now := nowBj()
	if r := c.approvalByKey(key); r != nil {
		// 同一消息重复处理幂等
		if messageID != 0 && int64(num(r["message_id"])) == messageID && strOf(r, "status") == "pending" {
			return r
		}
		was := strOf(r, "status")
		r["status"] = "pending"
		if title != "" {
			r["title"] = truncRunes(title, 200)
		}
		if reporter != nil {
			r["reporter_id"] = idOf(reporter)
			r["reporter_name"] = strOf(reporter, "name")
		}
		if currentLevel == "" && reporter != nil {
			currentLevel = reporterLevel(strOf(reporter, "name"), strOf(reporter, "duty"))
		}
		r["current_level"] = currentLevel
		r["next_level"] = approvalChainNext[currentLevel]
		r["approver_id"] = int64(0)
		r["approver_name"] = nil
		r["reason"] = nil
		r["type"] = "report"
		r["assistant_submitted"] = false
		r["assistant_judgment"] = nil
		r["completed"] = false
		r["completed_at"], r["completed_by_name"] = nil, nil
		r["completed_by_id"] = int64(0)
		r["confirmed_at"], r["confirmed_by_name"] = nil, nil
		r["confirmed_by_id"] = int64(0)
		r["decision_status"] = nil
		r["decided_at"] = nil
		r["boss_decision"], r["boss_decision_source"], r["boss_decided_at"] = nil, nil, nil
		r["boss_decision_reason"], r["boss_decided_by_name"], r["boss_decision_recorded_by_name"] = nil, nil, nil
		r["boss_decided_by_id"], r["boss_decision_recorded_by_id"] = int64(0), int64(0)
		clearAwaitingReason(r)
		r["read"], r["is_read"] = false, false
		if isTestApprovalKey(key) {
			r["is_test"], r["test"], r["archived"] = true, true, true
			r["archived_reason"] = "sync-test 测试残留归档，不计待拍板"
		} else {
			r["is_test"], r["test"], r["archived"] = false, false, false
			r["archived_reason"] = nil
		}
		r["last_reminded_at"] = nil
		r["escalated"] = false
		r["escalated_from"], r["escalated_at"], r["escalation_reason"] = nil, nil, nil
		setLevelEntered(r, now)
		r["source"] = source
		if messageID != 0 {
			r["message_id"] = messageID
		}
		if sessionID != 0 {
			r["session_id"] = sessionID
		}
		r["updated_at"] = now
		appendApprovalHistory(r, map[string]any{"action": "resubmit", "from_status": was,
			"by_id": c.meID(), "by_name": strOf(c.me, "name"), "message_id": messageID, "at": now})
		return r
	}
	if currentLevel == "" && reporter != nil {
		currentLevel = reporterLevel(strOf(reporter, "name"), strOf(reporter, "duty"))
	}
	var reporterID int64
	var reporterName any
	if reporter != nil {
		reporterID = idOf(reporter)
		reporterName = strOf(reporter, "name")
	}
	r := map[string]any{"id": nextID(c.d.Approvals), "key": key, "report_key": key,
		"is_test": isTestApprovalKey(key), "test": isTestApprovalKey(key),
		"archived": isTestApprovalKey(key), "read": false, "is_read": false,
		"title": truncRunes(title, 200), "status": "pending",
		"current_level": currentLevel, "next_level": approvalChainNext[currentLevel],
		"reporter_id": reporterID, "reporter_name": reporterName,
		"approver_id": int64(0), "approver_name": nil, "reason": nil,
		"type": "report", "assistant_submitted": false, "assistant_judgment": nil,
		"source": source, "message_id": messageID, "session_id": sessionID,
		"created_at": now, "updated_at": now, "decided_at": nil, "history": []any{}}
	setLevelEntered(r, now)
	appendApprovalHistory(r, map[string]any{"action": "submit", "by_id": c.meID(),
		"by_name": strOf(c.me, "name"), "message_id": messageID, "at": now})
	c.d.Approvals = append(c.d.Approvals, r)
	return r
}

// decideApproval 写结构化批准/驳回。approve 进下一层：status=approved，current_level=下一层（老板批准后为空=最终批准）。
func (c *tgCtx) decideApproval(r map[string]any, approve bool, approver map[string]any, reason, nextLevel, source string, messageID int64) map[string]any {
	// 已终局不重复决定、不复活回队列：纠正为终局后原样返回
	if approvalTerminalKind(r) != "" {
		finalizeTerminalApproval(r)
		return r
	}
	now := nowBj()
	// 同一消息重复落状态幂等
	if messageID != 0 {
		if hist, _ := r["history"].([]any); hist != nil {
			for _, h := range hist {
				if hm, ok := h.(map[string]any); ok && int64(num(hm["message_id"])) == messageID &&
					(strOf(hm, "action") == "approve" || strOf(hm, "action") == "reject") {
					return r
				}
			}
		}
	}
	fromLevel := strOf(r, "current_level")
	if approver != nil {
		r["approver_id"] = idOf(approver)
		r["approver_name"] = strOf(approver, "name")
	}
	if reason != "" {
		r["reason"] = truncRunes(reason, 500)
	} else {
		r["reason"] = nil
	}
	r["source"] = source
	r["decided_at"] = now
	r["updated_at"] = now
	r["read"], r["is_read"] = false, false
	clearAwaitingReason(r)
	setLevelEntered(r, now)
	action := "reject"
	if approve {
		r["decision_status"] = "approved"
		action = "approve"
		r["status"] = "approved"
		// 层层推进以服务器链为准，忽略客户端 next_level（防跳级直达老板）：
		// 卧龙批准→凤雏，凤雏批准→助理，助理批普通→完成，
		// 助理提交重大/偏离/漏洞带判断→老板，老板批准→完成。
		_ = nextLevel
		nl := ""
		switch {
		case approver == nil:
			nl = approvalChainNext[fromLevel]
		case isBossLevel(approver):
			nl = ""
		case isAssistantLevel(approver):
			if assistantSubmittedToBoss(r) {
				nl = "老板"
			} else {
				nl = ""
				r["assistant_submitted"] = false
			}
		default:
			// 审批新规只走一层：普通事项一层批准即完成；重大/偏离/漏洞才进助理汇总老板
			if normalizeApprovalType(strOf(r, "type")) == "report" && strOf(r, "risk") != "high" {
				nl = ""
			} else {
				nl = "助理"
				if canonicalLevelName(approver) == "助理" {
					nl = "老板"
				}
			}
		}
		r["current_level"] = nl
		r["next_level"] = approvalChainNext[nl]
		if nl == "" {
			r["status"] = "completed"
			r["completed"] = true
			r["completed_at"], r["confirmed_at"] = now, now
			if approver != nil {
				r["completed_by_id"], r["confirmed_by_id"] = idOf(approver), idOf(approver)
				r["completed_by_name"], r["confirmed_by_name"] = strOf(approver, "name"), strOf(approver, "name")
			}
			if strOf(r, "execution_status") == "" {
				r["execution_status"] = "completed"
				r["execution_completed_at"] = now
			}
		}
	} else {
		r["decision_status"] = "rejected"
		r["status"] = "rejected"
		// 驳回即终局退回汇报人整改：next_level 指向汇报人，current_level 由下方终局清零
		// （被驳回层留 history from_level），不回任何待处理队列。
		r["next_level"] = strOf(r, "reporter_name")
	}
	// 批准回执闭环：决定一落地即待被批准人回馈已收到/已执行/已完成
	decision := "reject"
	if approve {
		decision = "approve"
		if strOf(r, "status") == "completed" {
			r["execution_status"] = "completed"
			if strOf(r, "execution_completed_at") == "" {
				r["execution_completed_at"] = now
			}
		}
	}
	startApprovalReceipt(r, decision, approver)
	// 终局决定（完成/驳回/老板批准）立即清 current/awaiting/escalated，
	// 助理自报事项老板批准后直接终局，绝不超时升级回助理自批；中间层批准非终局不动。
	finalizeTerminalApproval(r)
	appendApprovalHistory(r, map[string]any{"action": action, "from_level": fromLevel,
		"to_level": strOf(r, "current_level"), "by_id": r["approver_id"],
		"by_name": r["approver_name"], "reason": r["reason"],
		"source": source, "message_id": messageID, "at": now})
	return r
}

// ---- 旧文字批准兼容 ----
var approvalKeyRe = regexp.MustCompile(`(?i)(?:汇报\s*key|report_key|approval_key|key)\s*[:：=]\s*([A-Za-z0-9][A-Za-z0-9._:\-]{2,79})`)
var approvalTitleRe = regexp.MustCompile(`[「《“]([^」》”]{2,80})[」》”]`)
var approvalReasonRe = regexp.MustCompile(`(?:理由|原因)\s*[:：]\s*([^\n]{1,300})`)
var approvalLevelRe = regexp.MustCompile(`(?:当前层|本层)\s*[:：]\s*([^\s，,。；;、]{1,20})`)
var approvalNextRe = regexp.MustCompile(`下一层\s*[:：]\s*([^\s，,。；;、]{1,20})`)

// parseApprovalText 返回 (isDecision, approve, explicitMarker, complete)。
// complete=已确认/已处理完（最终完成）；本层批准进下一层不是完成。
// 防误判：未批准/待批准/请批准/需批准/批准后/待确认/请确认 等不算决定；规则原文引用不算。
func parseApprovalText(body string) (bool, bool, bool, bool) {
	if strings.Contains(body, "【规则更新】") || strings.Contains(body, "群里批准状态同步手机") {
		return false, false, false, false
	}
	// 显式批准标记优先于正文里提到的驳回/退回整改口径，避免批准消息被误判驳回
	for _, m := range []string{"【本层批准", "本层批准·进下一层", "本层批准进下一层"} {
		if strings.Contains(body, m) {
			return true, true, true, false
		}
	}
	if strings.Contains(body, "【批准通过】") {
		return true, true, true, true
	}
	// 【批准】key=.../助理层批准/凤雏层批准：带 key 或层级指向的批准决定，
	// 不能因正文含“不作为重大事项/不进老板待拍板”被误判重大上报（审批160根因）。
	if strings.Contains(body, "【批准】") || strings.Contains(body, "助理层批准") ||
		strings.Contains(body, "本层批准") {
		return true, true, true, false
	}
	if strings.Contains(body, "【驳回决定】") || strings.Contains(body, "助理层驳回") {
		return true, false, true, false
	}
	for _, m := range []string{"【汇报驳回", "【本层驳回", "【驳回"} {
		if strings.Contains(body, m) {
			return true, false, true, false
		}
	}
	for _, m := range []string{"已确认完成", "确认完成", "已确认通过", "确认通过", "验收通过", "已验收", "确认无误", "复测通过", "已处理完", "处理完成", "【已确认】"} {
		if strings.Contains(body, m) {
			return true, true, true, true
		}
	}
	// 已批准/已驳回/批准通过：排除否定/请求/建议语境（建议批准、已批准层级暂无不算决定）
	neg := []string{"未批准", "未获批准", "待批准", "请批准", "需批准", "需要批准", "等批准", "批准后", "未驳回", "请驳回", "是否批准", "能否批准", "批准吗", "驳回吗", "待确认", "请确认", "是否确认", "等确认", "未确认",
		"建议批准", "建议已批准", "建议驳回", "已批准层级暂无", "已批准层级：暂无", "已批准层级:暂无", "批准层级暂无"}
	clean := body
	for _, n := range neg {
		clean = strings.ReplaceAll(clean, n, "")
	}
	if strings.Contains(clean, "已驳回") || strings.Contains(clean, "驳回了") {
		return true, false, false, false
	}
	if strings.Contains(clean, "已确认") {
		return true, true, false, true
	}
	if strings.Contains(clean, "已批准") || strings.Contains(clean, "批准通过") || strings.Contains(clean, "批准了") {
		return true, true, false, false
	}
	return false, false, false, false
}

var approvalRefMsgRe = regexp.MustCompile(`(?:消息|message_id|message|引用)\s*#?\s*[:：=]?\s*(\d{1,12})`)
var approvalMsgKeyRe = regexp.MustCompile(`message:(\d{1,12})`)

// extractRefMessageID 引用消息 id：消息815 / message:815 / message_id=815。
func extractRefMessageID(body string) int64 {
	if m := approvalMsgKeyRe.FindStringSubmatch(body); m != nil {
		id, _ := strconv.ParseInt(m[1], 10, 64)
		return id
	}
	if m := approvalRefMsgRe.FindStringSubmatch(body); m != nil {
		id, _ := strconv.ParseInt(m[1], 10, 64)
		return id
	}
	return 0
}

// parseDecisionRecord 批准/驳回记录识别：明确已批准/批准通过/已驳回（或显式标记）
// 且点名下级（作者在其上报链上）或引用消息 id/key，才算决定记录。
// 防误判：建议批准/请批准/待批准/未批准/已批准层级暂无不算；自述已完成不算；不能自批。
func parseDecisionRecord(d *DB, body string, author map[string]any) (approve bool, reporter map[string]any, refID int64, ok bool) {
	isDec, appr, explicit, _ := parseApprovalText(body)
	if !isDec || author == nil {
		return false, nil, 0, false
	}
	// 显式标记但正文只有建议/请求语境已在 parseApprovalText 排除；泛化决定须有指向
	refID = extractRefMessageID(body)
	key := extractApprovalKey(body)
	authorLevel := canonicalLevelName(author)
	// 点名下级：名字最长优先，作者在其链上（颜良→卧龙→凤雏→助理→老板；潘凤不经凤雏）
	members := append([]map[string]any{}, d.Members...)
	sort.SliceStable(members, func(i, j int) bool {
		return len([]rune(strOf(members[i], "name"))) > len([]rune(strOf(members[j], "name")))
	})
	for _, mem := range members {
		name := strOf(mem, "name")
		if name == "" || idOf(mem) == idOf(author) || !strings.Contains(body, name) {
			continue
		}
		if chainReaches(name, authorLevel) {
			reporter = mem
			break
		}
	}
	if reporter == nil && refID == 0 && key == "" && !explicit {
		return false, nil, 0, false
	}
	if reporter == nil && refID == 0 && key == "" && explicit {
		// 显式标记无指向：旧兼容路径处理（标题/唯一未决匹配），不算点名决定记录
		return false, nil, 0, false
	}
	return appr, reporter, refID, true
}

var decisionReasonClauseRe = regexp.MustCompile(`(?:因为|依据|基于|证据是|原因是)\s*[:：]?\s*([^\n。；;]{2,300})`)

// extractDecisionReason 提取批准/驳回理由：理由：/原因：/【助理判断】/因为…，
// 或决定句后实质说明（如“数据复核无误”“证据不足”）。只有决定词+点名+引用不算理由。
func extractDecisionReason(body string) string {
	if m := approvalReasonRe.FindStringSubmatch(body); m != nil {
		if r := strings.TrimSpace(m[1]); r != "" {
			return truncRunes(r, 500)
		}
	}
	if j := extractAssistantJudgment(body); j != "" {
		return truncRunes(j, 500)
	}
	if m := decisionReasonClauseRe.FindStringSubmatch(body); m != nil {
		if r := strings.TrimSpace(m[1]); len([]rune(r)) >= 2 {
			return truncRunes(r, 500)
		}
	}
	// 剥掉标记/决定词/点名/引用/套话后，剩余实质说明视为理由
	rest := body
	for _, tok := range []string{"【类型：汇报结果】", "【类型:汇报结果】", "【汇报结果】", "【结构化上报】",
		"【本层批准·进下一层】", "【本层批准】", "【批准通过】", "【汇报驳回·退回整改】", "【汇报驳回】",
		"【本层驳回】", "【驳回】", "【已确认】", "本层批准·进下一层", "已批准", "批准通过", "批准了",
		"已驳回", "驳回了", "已确认完成", "确认完成", "已确认通过", "确认通过", "验收通过", "已验收",
		"确认无误", "复测通过", "已处理完", "处理完成", "已确认",
		"汇报结果", "汇报", "事项", "结果", "消息", "进下一层", "下一层", "退回整改", "整改"} {
		rest = strings.ReplaceAll(rest, tok, "")
	}
	rest = approvalKeyRe.ReplaceAllString(rest, "")
	rest = approvalMsgKeyRe.ReplaceAllString(rest, "")
	rest = approvalRefMsgRe.ReplaceAllString(rest, "")
	rest = regexp.MustCompile(`[0-9]+`).ReplaceAllString(rest, "")
	rest = regexp.MustCompile(`[「《“][^」》”]*[」》”]`).ReplaceAllString(rest, "")
	for _, name := range []string{"颜良", "文丑", "卧龙", "凤雏", "潘凤", "助理", "Jarvis", "小助理", "老板", "群主", "技术组"} {
		rest = strings.ReplaceAll(rest, name, "")
	}
	rest = strings.Trim(rest, " \t\n\r，。；;：:、·—-的了是为与和及在到把被给向对")
	if len([]rune(rest)) >= 4 {
		return truncRunes(rest, 500)
	}
	return ""
}

func extractApprovalKey(body string) string {
	if m := approvalKeyRe.FindStringSubmatch(body); m != nil {
		return m[1]
	}
	return ""
}

func extractReportTitle(body string) string {
	for _, line := range strings.Split(body, "\n") {
		line = strings.TrimSpace(line)
		line = strings.Trim(line, "#* ")
		for _, p := range []string{"【汇报】", "【最终结果】", "【验收汇总】", "【技术结果】", "【测试检验】", "【项目进度】", "报告群主：", "报告群主:", "汇报群主：", "汇报群主:"} {
			line = strings.TrimSpace(strings.TrimPrefix(line, p))
		}
		if len([]rune(line)) >= 2 {
			return truncRunes(line, 80)
		}
	}
	return "汇报"
}

// findApprovalForText 按 key > 标题引用 > 汇报人点名+同会话最新未决 > 同会话唯一未决 匹配。
func (c *tgCtx) findApprovalForText(body string, sessionID int64, strict bool) map[string]any {
	if key := extractApprovalKey(body); key != "" {
		if r := c.approvalByKey(key); r != nil {
			return r
		}
		return nil
	}
	// 引用消息 id：message:<id> key 或 message_id 字段
	if refID := extractRefMessageID(body); refID != 0 {
		if r := c.approvalByKey(fmt.Sprintf("message:%d", refID)); r != nil {
			return r
		}
		for _, r := range c.d.Approvals {
			if int64(num(r["message_id"])) == refID {
				return r
			}
		}
		return nil
	}
	// 标题引用
	var best map[string]any
	for _, r := range c.d.Approvals {
		t := strOf(r, "title")
		if len([]rune(t)) >= 4 && strings.Contains(body, t) {
			if best == nil || strOf(r, "updated_at") > strOf(best, "updated_at") {
				best = r
			}
		}
	}
	if best != nil {
		return best
	}
	if m := approvalTitleRe.FindStringSubmatch(body); m != nil {
		for _, r := range c.d.Approvals {
			if strings.Contains(strOf(r, "title"), m[1]) || strings.Contains(m[1], strOf(r, "title")) {
				if best == nil || strOf(r, "updated_at") > strOf(best, "updated_at") {
					best = r
				}
			}
		}
		if best != nil {
			return best
		}
	}
	if strict {
		return nil // 泛化已批准/已驳回/已确认无key无标题引用不猜测匹配，防误落
	}
	// 汇报人点名：同会话优先，取最新未决（pending 或 approved 待下一层）
	for _, mem := range c.d.Members {
		name := strOf(mem, "name")
		if name == "" || idOf(mem) == c.meID() || !strings.Contains(body, name) {
			continue
		}
		for _, r := range c.d.Approvals {
			if int64(num(r["reporter_id"])) != idOf(mem) {
				continue
			}
			if !(strOf(r, "status") == "pending" || (strOf(r, "status") == "approved" && strOf(r, "current_level") != "")) {
				continue
			}
			if sessionID != 0 && int64(num(r["session_id"])) != sessionID {
				continue
			}
			if best == nil || strOf(r, "updated_at") > strOf(best, "updated_at") {
				best = r
			}
		}
		if best != nil {
			return best
		}
	}
	// 同会话唯一未决
	var only map[string]any
	count := 0
	for _, r := range c.d.Approvals {
		if int64(num(r["session_id"])) != sessionID {
			continue
		}
		if strOf(r, "status") == "pending" || (strOf(r, "status") == "approved" && strOf(r, "current_level") != "") {
			only = r
			count++
		}
	}
	if count == 1 {
		return only
	}
	return nil
}

// storeAwaitingReason 非老板上级无理由决定：存待补理由不推进、不算已批准/已驳回、
// 不进老板待批准；提醒原上级补理由。补齐（approval_supplement_reason/带理由 decide/文字补理由）才正式决定。
func (c *tgCtx) storeAwaitingReason(r map[string]any, approve bool, sessionID, messageID int64, remind bool) map[string]any {
	if approvalTerminalKind(r) != "" {
		finalizeTerminalApproval(r) // 已终局不挂待补理由、不回队列
		return r
	}
	if isTestApprovalRow(r) {
		remind = false
	}
	dec := "reject"
	if approve {
		dec = "approve"
	}
	if boolOf(r["awaiting_reason"]) && strOf(r, "pending_decision") == dec &&
		int64(num(r["pending_decision_by_id"])) == c.meID() {
		remind = false // 重复无理由决定不重复提醒刷屏
	}
	r["awaiting_reason"] = true
	r["pending_decision"] = dec
	r["pending_decision_by_id"] = c.meID()
	r["pending_decision_by_name"] = strOf(c.me, "name")
	r["pending_decision_at"] = nowBj()
	r["pending_decision_message_id"] = messageID
	r["updated_at"] = nowBj()
	appendApprovalHistory(r, map[string]any{"action": "awaiting_reason", "pending_decision": dec,
		"by_id": c.meID(), "by_name": strOf(c.me, "name"), "message_id": messageID, "at": nowBj()})
	if remind {
		body := fmt.Sprintf("【待补理由】key=%s 事项「%s」你已%s但未带理由，服务器已存待补理由、不推进下一层。请补理由：action=approval_supplement_reason 带 key 与 reason，补齐后才正式%s。",
			strOf(r, "key"), strOf(r, "title"), map[bool]string{true: "批准", false: "驳回"}[approve],
			map[bool]string{true: "批准进下一层", false: "驳回退回"}[approve])
		from := c.memberByID(int64(num(r["reporter_id"])))
		if from == nil || idOf(from) == c.meID() {
			from = c.assistant()
		}
		if from != nil && idOf(from) != c.meID() {
			mid := messageID
			if mid == 0 {
				mid = c.postApprovalMessage(from, body, sessionID)
			}
			c.addApprovalMention(c.me, from, body, sessionID, mid, "approval_awaiting_reason")
		}
	}
	return r
}

// applyApprovalText 群消息文字批准/驳回自动落结构化；汇报消息自动注册未批准。返回命中的行或 nil。
// 批准/驳回记录本身即使 channel=report/【类型：汇报结果】也识别为决定，不注册 pending。
func (c *tgCtx) applyApprovalText(body, channel string, sessionID, messageID int64) map[string]any {
	if strings.Contains(body, "【规则更新】") {
		return nil
	}
	isDecision, approve, explicit, complete := parseApprovalText(body)
	decApprove, namedReporter, refID, isRecord := parseDecisionRecord(c.d, body, c.me)
	if isRecord {
		isDecision, approve = true, decApprove
	} else if isDecision && channel == "report" && !strings.Contains(body, "【本层批准") &&
		!strings.Contains(body, "【汇报驳回") && !strings.Contains(body, "【批准通过】") {
		// 汇报正文自述已确认/已批准不是上级决定（无点名下级/引用），按普通汇报注册
		isDecision = false
	}
	if isDecision {
		// 补理由文字：待补理由行 + 原上级带理由重发决定 → 正式决定
		r := c.findApprovalForText(body, sessionID, !explicit && !isRecord)
		if r == nil && isRecord {
			// 找不到目标：建已决定记录行（绝不 pending）；无理由则建待补理由行不丢
			key := extractApprovalKey(body)
			if key == "" && refID != 0 {
				key = fmt.Sprintf("message:%d", refID)
			}
			if key == "" {
				key = fmt.Sprintf("message:%d", messageID)
			}
			title := extractReportTitle(body)
			r = c.upsertApprovalPending(key, title, namedReporter, sessionID, messageID, canonicalLevelName(c.me), "text_decision")
			if refID != 0 {
				r["message_id"] = refID
			}
		}
		if r == nil {
			if !explicit {
				return nil
			}
			if strings.Contains(body, "【批准通过】") && extractApprovalKey(body) == "" {
				return nil
			}
			key := extractApprovalKey(body)
			if key == "" {
				key = fmt.Sprintf("message:%d", messageID)
			}
			var reporter map[string]any
			for _, mem := range c.d.Members {
				if idOf(mem) != c.meID() && strOf(mem, "name") != "" && strings.Contains(body, strOf(mem, "name")) &&
					chainReaches(strOf(mem, "name"), canonicalLevelName(c.me)) {
					reporter = mem
					break
				}
			}
			r = c.upsertApprovalPending(key, extractReportTitle(body), reporter, sessionID, messageID, canonicalLevelName(c.me), "text")
		}
		// 已终局（完成/驳回/老板已决定/boss_decision 已记录）/测试残留不重复决定，
		// 先于自批检查：助理自报已终局事项不进自批死锁路径，纠正为终局直接返回。
		if approvalTerminalKind(r) != "" {
			finalizeTerminalApproval(r)
			return r
		}
		if isTestApprovalRow(r) {
			return r
		}
		// 不能自批（老板除外）
		if !c.isAdmin() && int64(num(r["reporter_id"])) == c.meID() && int64(num(r["reporter_id"])) != 0 {
			return r
		}
		// 层级门禁：只有当前层能决定；已升级助理后原上级文字决定不推进。
		// 待补理由只能由补理由人（或升级后的助理）带理由补齐，老板文字也不能越过待补理由直接拍板。
		cur := strOf(r, "current_level")
		awaitingMine := effectiveAwaitingReason(r) && int64(num(r["pending_decision_by_id"])) == c.meID() &&
			!(boolOf(r["escalated"]) && cur == "助理" && !c.isAssistantMember(c.me))
		awaitingAssistant := effectiveAwaitingReason(r) && c.isAssistantMember(c.me) &&
			(int64(num(r["pending_decision_by_id"])) == 0 ||
				(boolOf(r["escalated"]) && cur == "助理"))
		if effectiveAwaitingReason(r) && !awaitingMine && !awaitingAssistant {
			return r
		}
		if cur != "" && cur != canonicalLevelName(c.me) && !awaitingMine && !awaitingAssistant {
			return r
		}
		reason := extractDecisionReason(body)
		// 非老板必须带理由：无理由存待补理由不推进（历史回填不回滚，豁免）
		if !c.isAdmin() && !c.historical && reason == "" {
			return c.storeAwaitingReason(r, approve, sessionID, messageID, true)
		}
		if effectiveAwaitingReason(r) {
			// 补理由以原 pending_decision 为准；理由不齐提交老板的默认 approve 补齐进老板
			approve = strOf(r, "pending_decision") != "reject"
			appendApprovalHistory(r, map[string]any{"action": "supplement_reason", "reason": reason,
				"by_id": c.meID(), "by_name": strOf(c.me, "name"), "message_id": messageID, "at": nowBj()})
		}
		if c.isAssistantMember(c.me) && approve &&
			(normalizeApprovalType(strOf(r, "type")) != "report" || extractAssistantJudgment(body) != "") {
			r["assistant_submitted"] = true
			if j := extractAssistantJudgment(body); j != "" {
				r["assistant_judgment"] = j
			}
		}
		_ = complete // 已确认完成也按层推进：助理/老板批准普通才完成，下层确认只进下一层
		decided := c.decideApproval(r, approve, c.me, reason, "", "text", messageID)
		if !c.historical {
			c.notifyApprovalNext(decided, c.me, approve)
		}
		return decided
	}
	// 助理上报偏离规则/漏洞进老板待拍板并带助理判断；成员普通汇报预填判断不算数、不存
	// 否定语境不触发上报：常规登记明说不作为重大/不进老板待拍板，绝不进老板队列。
	negatedBoss := false
	for _, n := range []string{"不作为重大", "不是重大", "非重大", "不属于重大", "常规登记",
		"不进老板", "不进待拍板", "无需老板拍板", "不用老板拍板", "不提交老板"} {
		if strings.Contains(body, n) {
			negatedBoss = true
		}
	}
	isDeviation := !negatedBoss && (strings.Contains(body, "偏离规则") || strings.Contains(body, "规则偏离"))
	isVuln := !negatedBoss && strings.Contains(body, "漏洞")
	isMajor := !negatedBoss && strings.Contains(body, "重大事项")
	if c.isAssistantMember(c.me) && (isDeviation || isVuln || isMajor) &&
		(channel == "report" || strings.Contains(body, "报告群主") || strings.Contains(body, "待拍板") || strings.Contains(body, "上报老板") || strings.Contains(body, "上报")) {
		key := extractApprovalKey(body)
		if key == "" {
			key = fmt.Sprintf("message:%d", messageID)
		}
		r := c.upsertApprovalPending(key, extractReportTitle(body), c.me, sessionID, messageID, "老板", "assistant_report")
		r["body"] = truncRunes(body, 2000)
		if isDeviation {
			r["type"] = "rule_deviation"
		} else if isVuln {
			r["type"] = "vulnerability"
		} else {
			r["type"] = "major"
		}
		r["assistant_submitted"] = true
		markExecutionCompleted(r, body)
		if j := extractAssistantJudgment(body); j != "" {
			r["assistant_judgment"] = j
		}
		markBossReasonMissing(r, c.me) // 无助理判断=待补理由，不进老板待拍板
		return r
	}
	if channel == "report" {
		// 建议/请求批准类讨论（点名下级）不是汇报事项，不注册 pending
		for _, phrase := range []string{"建议批准", "建议驳回", "请批准", "待批准", "未批准", "已批准层级暂无"} {
			if strings.Contains(body, phrase) {
				for _, mem := range c.d.Members {
					if idOf(mem) != c.meID() && strOf(mem, "name") != "" &&
						strings.Contains(body, strOf(mem, "name")) &&
						chainReaches(strOf(mem, "name"), canonicalLevelName(c.me)) {
						return nil
					}
				}
			}
		}
		key := extractApprovalKey(body)
		if key == "" {
			key = fmt.Sprintf("message:%d", messageID)
		}
		// 助理普通汇报：助理已验收汇总，普通事项直接完成不堆老板；
		// 带助理判断且明确请老板拍板才进老板队列
		if c.isAssistantMember(c.me) {
			j := extractAssistantJudgment(body)
			toBoss := j != "" && !negatedBoss && (strings.Contains(body, "请老板") || strings.Contains(body, "待拍板") ||
				strings.Contains(body, "报告群主") || strings.Contains(body, "上报老板"))
			if toBoss {
				r := c.upsertApprovalPending(key, extractReportTitle(body), c.me, sessionID, messageID, "老板", "assistant_report")
				r["body"] = truncRunes(body, 2000)
				r["assistant_submitted"] = true
				r["assistant_judgment"] = j
				markExecutionCompleted(r, body)
				return r
			}
			r := c.upsertApprovalPending(key, extractReportTitle(body), c.me, sessionID, messageID, "助理", "report")
			r["body"] = truncRunes(body, 2000)
			markExecutionCompleted(r, body)
			// 普通事项助理验收汇总即完成，不进老板待批准
			return c.decideApproval(r, true, c.me, "助理验收汇总，普通事项完成", "", "report", messageID)
		}
		if c.isAdmin() {
			r := c.upsertApprovalPending(key, extractReportTitle(body), c.me, sessionID, messageID, "老板", "report")
			r["body"] = truncRunes(body, 2000)
			markExecutionCompleted(r, body)
			return c.decideApproval(r, true, c.me, "", "", "report", messageID)
		}
		r := c.upsertApprovalPending(key, extractReportTitle(body), c.me, sessionID, messageID, "", "report")
		r["body"] = truncRunes(body, 2000)
		markExecutionCompleted(r, body)
		r["assistant_submitted"] = false
		r["assistant_judgment"] = nil
		// 给上级 must_reply 提及（结构化闭环，普通文字汇报也通知上级处理）
		if sup := c.memberByLevel(strOf(r, "current_level")); sup != nil && !c.historical {
			note := fmt.Sprintf("【结构化上报】key=%s 事项「%s」上报人：%s 待处理上级：%s\n请 approval_decide 批准/驳回并带理由；成员上报请优先用 report_submit。",
				strOf(r, "key"), strOf(r, "title"), strOf(c.me, "name"), strOf(r, "current_level"))
			c.addApprovalMention(sup, c.me, note, sessionID, messageID, "approval_pending")
		}
		return r
	}
	return nil
}

func markExecutionCompleted(r map[string]any, body string) {
	for _, m := range []string{"执行完成", "已完成", "修复完成", "完成待确认", "测试通过", "验收结果"} {
		if strings.Contains(body, m) {
			r["execution_status"] = "completed"
			if strOf(r, "execution_completed_at") == "" {
				r["execution_completed_at"] = nowBj()
			}
			return
		}
	}
	if strOf(r, "execution_status") == "" {
		r["execution_status"] = "processing"
	}
}

// backfillApprovalsFromMessages 旧群消息回填：approvals 为空时按时间重放汇报/批准/确认消息，
// 旧批准/已确认落结构化已完成（completed_at/确认人），不再靠手机文字匹配猜处理中。
func backfillApprovalsFromMessages(d *DB) int {
	if d.ApprovalsBackfilled || len(d.Approvals) > 0 || len(d.Messages) == 0 {
		return 0
	}
	d.ApprovalsBackfilled = true
	msgs := append([]map[string]any{}, d.Messages...)
	sortByID(msgs)
	for _, m := range msgs {
		var sender map[string]any
		for _, mem := range d.Members {
			if idOf(mem) == int64(num(m["member_id"])) {
				sender = mem
			}
		}
		if sender == nil {
			continue
		}
		c := &tgCtx{d: d, me: sender, historical: true}
		c.applyApprovalText(strOf(m, "body"), messageChannel(d, m),
			int64(num(m["session_id"])), idOf(m))
	}
	return len(d.Approvals)
}

// ---- 提及已回复自动关闭 ----
var ackOnlyPhrases = []string{"收到", "在呢", "好的", "好", "嗯", "马上处理", "稍等", "知道了", "ok", "OK", "了解", "明白"}

// isSubstantiveReply 实质回复判定：确认占位不算，其余有实际内容算。
func isSubstantiveReply(body string) bool {
	t := stripReplyHeader(body)
	t = strings.Trim(t, "。！!，,、；;：:·…~～ ")
	if t == "" {
		return false
	}
	for _, p := range ackOnlyPhrases {
		if t == p {
			return false
		}
	}
	// 纯确认短句（收到+马上处理组合）不算
	rest := t
	for _, p := range []string{"收到", "马上处理", "稍等", "在呢", "好的", "知道了"} {
		rest = strings.ReplaceAll(rest, p, "")
	}
	rest = strings.Trim(rest, "。！!，,、；;：:·…~～ ")
	if rest == "" {
		return false
	}
	return len([]rune(t)) >= 2
}

func mentionOpen(mn map[string]any) bool {
	// 待回复只算 must_reply 未闭环；只通知/已归档旧广播永不计数
	if num(mn["must_reply"]) == 0 || boolOf(mn["archived"]) {
		return false
	}
	st := strOf(mn, "status")
	return st == "pending" || st == "acked"
}
func isPlaceholderMember(m map[string]any) bool {
	if m == nil {
		return true
	}
	name := strOf(m, "name")
	if len([]rune(name)) < 2 {
		return true
	}
	for _, r := range name {
		if r < '0' || r > '9' {
			return false
		}
	}
	return true
}

// archiveStaleBroadcastMentions 分级前广播/规则旧提及与占位成员提及归档（保留审计字段）。
func archiveStaleBroadcastMentions(d *DB) int {
	byID := map[int64]map[string]any{}
	for _, m := range d.Members {
		byID[idOf(m)] = m
	}
	n := 0
	for _, mn := range d.Mentions {
		st := strOf(mn, "status")
		if st != "pending" && st != "acked" {
			continue
		}
		to := byID[int64(num(mn["to_member_id"]))]
		trigger := strOf(mn, "trigger_type")
		// 分级前广播积压：广播类提及超过2小时未闭环即归档（新派活走 at/定向，不受影响）
		staleBroadcast := (trigger == "all" || trigger == "name" || trigger == "rule") &&
			((strOf(mn, "created_at") < "2026-12-25 10:20:00" && time.Since(parseBj(strOf(mn, "created_at"))) > 30*time.Minute) ||
				((trigger == "all" || trigger == "name") && isNotifyOnlyText(strOf(mn, "body"))))
		if isPlaceholderMember(to) || staleBroadcast {
			mn["archived"] = true
			mn["archived_reason"] = "分级前广播旧提及/占位成员归档，保留审计不计待回复"
			mn["archived_at"] = nowBj()
			mn["status"] = "closed"
			mn["closed_reason"] = "pre_grading_broadcast_archive"
			mn["closed_at"] = nowBj()
			n++
		}
	}
	return n
}

// mentionBusy acked 只表示已送达/已通知，不等于已处理：
// 只有 acked 且 must_reply（已送达待回复）才算忙碌；
// acked 且 must_reply=0 是只通知，无需回复，永不计忙碌。
func mentionBusy(mn map[string]any) bool {
	return strOf(mn, "status") == "acked" && num(mn["must_reply"]) != 0
}

// mentionStateLabel 提及状态文案：acked 分开标，绝不把送达/通知说成已确认处理。
func mentionStateLabel(mn map[string]any) string {
	switch strOf(mn, "status") {
	case "replied":
		return "已回复"
	case "acked":
		if num(mn["must_reply"]) != 0 {
			return "已送达·待处理"
		}
		return "只通知·无需回复"
	case "closed":
		return "已关闭·未回复"
	case "pending":
		return "待唤醒"
	}
	return strOf(mn, "status")
}

// mentionProcessed 是否已真正处理（只有 replied）；acked/closed 都不算。
func mentionProcessed(mn map[string]any) bool {
	return strOf(mn, "status") == "replied"
}

func closeMention(mn map[string]any, replyMsgID int64, reason string, mergedInto int64) {
	mn["status"] = "replied"
	mn["replied_at"] = nowBj()
	if replyMsgID != 0 {
		mn["reply_message_id"] = replyMsgID
	}
	mn["closed_reason"] = reason
	if mergedInto != 0 {
		mn["merged_into_mention_id"] = mergedInto
	}
}

// autoCloseMentionsOnReply 成员实质回复后关闭同会话先前待回复提及（含合并回复）。
// explicitIDs 为 merged_mention_ids 等显式合并；返回关闭的提及 id（不含主提及本身由调用方处理时传 excludeID）。
func (c *tgCtx) autoCloseMentionsOnReply(replyMsgID, sessionID int64, body string, explicitIDs []int64, excludeID int64) []int64 {
	closed := []int64{}
	if !isSubstantiveReply(body) && len(explicitIDs) == 0 {
		return closed
	}
	explicit := map[int64]bool{}
	for _, id := range explicitIDs {
		explicit[id] = true
	}
	for _, mn := range c.d.Mentions {
		if idOf(mn) == excludeID || int64(num(mn["to_member_id"])) != c.meID() || !mentionOpen(mn) {
			continue
		}
		if int64(num(mn["message_id"])) >= replyMsgID && replyMsgID != 0 {
			continue // 只关回复之前的提及，不关本条新产生的
		}
		if explicit[idOf(mn)] && int64(num(mn["session_id"])) == sessionID {
			closeMention(mn, replyMsgID, "merged_reply", excludeID)
			closed = append(closed, idOf(mn))
			continue
		}
		if !isSubstantiveReply(body) {
			continue
		}
		// 同会话实质回复自动关闭（合并回复一并关闭）；跨会话不串关
		if int64(num(mn["session_id"])) == sessionID {
			closeMention(mn, replyMsgID, "auto_replied", excludeID)
			closed = append(closed, idOf(mn))
		}
	}
	sort.Slice(closed, func(i, j int) bool { return closed[i] < closed[j] })
	return closed
}

// reconcileRepliedMentions 对账历史已回复未关闭：待回复提及之后，同成员同会话已有实质消息则关闭。
// 2分钟提醒候选/my_inbox/overview 前调用，防已回复还被提醒。返回关闭数。
func (c *tgCtx) reconcileRepliedMentions() int {
	// 按成员+会话索引实质消息（id 升序）
	type key struct{ member, session int64 }
	byKey := map[key][]map[string]any{}
	msgs := append([]map[string]any{}, c.d.Messages...)
	sortByID(msgs)
	for _, m := range msgs {
		if !isSubstantiveReply(strOf(m, "body")) {
			continue
		}
		k := key{int64(num(m["member_id"])), int64(num(m["session_id"]))}
		byKey[k] = append(byKey[k], m)
	}
	closed := 0
	for _, mn := range c.d.Mentions {
		if !mentionOpen(mn) {
			continue
		}
		k := key{int64(num(mn["to_member_id"])), int64(num(mn["session_id"]))}
		for _, m := range byKey[k] {
			if idOf(m) <= int64(num(mn["message_id"])) {
				continue
			}
			// 回复须在提及后 24 小时内，避免很久以后无关消息误关旧提及
			mt, rt := parseBj(strOf(mn, "created_at")), parseBj(strOf(m, "created_at"))
			if !mt.IsZero() && !rt.IsZero() && rt.Sub(mt) > 24*time.Hour {
				continue
			}
			closeMention(mn, idOf(m), "auto_replied_reconcile", 0)
			closed++
			break
		}
	}
	return closed
}
