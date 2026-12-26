package main

// 模式隔离 + 回复头 + 批准回执闭环（v1.5.16）
// 总分工是独立模式/分区：mode=total_division、channel=total_division、
// session.kind=total_division、任务 mode=total_division，四处一致才算总分工，
// 与普通/讨论/并行/评审/接力/指挥互不混排、互不串任务。
// 所有模式成员回复统一带回复头：【模式：X｜任务：有/无｜跟踪：是/否｜任务名：Y】
// 服务器自动补头（成员漏写不丢消息），手机据字段显示，不靠猜。
// 批准回执闭环：批准/驳回一落地即生成待回执并通知被批准人（汇报人），
// 被批准人必须回馈 已收到→已执行→已完成（action=approval_receipt），
// 10 分钟未回执自动提醒被批准人+助理，批准才算真正有效闭环。

import (
	"fmt"
	"regexp"
	"strings"
	"time"
)

const modeTotalDivision = "total_division"

var modeLabels = map[string]string{
	"normal": "普通", "discuss": "讨论", "discussion": "讨论",
	"parallel": "并行", "review": "评审", "relay": "接力",
	"commander": "指挥", modeTotalDivision: "总分工",
	"report": "汇报",
}

// normalizeMode 模式归一：中文/别名→英文 slug，未知归普通，绝不串到总分工。
func normalizeMode(v string) string {
	s := strings.TrimSpace(strings.ToLower(v))
	switch s {
	case "total_division", "total-division", "totaldivision", "division", "chief", "chief_split", "总分工", "总分工模式":
		return modeTotalDivision
	case "discuss", "discussion", "讨论", "讨论模式":
		return "discuss"
	case "parallel", "并行", "并行模式":
		return "parallel"
	case "review", "评审", "评审模式":
		return "review"
	case "relay", "接力", "接力模式":
		return "relay"
	case "commander", "指挥", "指挥模式":
		return "commander"
	case "report", "汇报":
		return "report"
	default:
		return "normal"
	}
}

func modeLabel(mode string) string {
	if l, ok := modeLabels[normalizeMode(mode)]; ok {
		return l
	}
	return "普通"
}

// partitionForMode 模式→分区：总分工/讨论各自独立分区，其余普通分区，汇报独立。
func partitionForMode(mode string) string {
	switch normalizeMode(mode) {
	case modeTotalDivision:
		return modeTotalDivision
	case "discuss":
		return "discussion"
	case "report":
		return "report"
	default:
		return "normal"
	}
}

// channelForMode 模式→channel：与分区同口径，总分工 channel=total_division 不混 chat。
func channelForMode(mode string) string {
	switch normalizeMode(mode) {
	case modeTotalDivision:
		return modeTotalDivision
	case "discuss":
		return "discussion"
	case "report":
		return "report"
	default:
		return "chat"
	}
}

// modeFromChannel channel 反推模式（旧消息无 mode 字段时用）。
func modeFromChannel(channel string, discussion bool) string {
	if discussion {
		return "discuss"
	}
	switch strings.TrimSpace(channel) {
	case modeTotalDivision:
		return modeTotalDivision
	case "discussion":
		return "discuss"
	case "report":
		return "report"
	default:
		return "normal"
	}
}

// isTotalDivisionSession 会话是否总分工专属会话。
func isTotalDivisionSession(sess map[string]any) bool {
	if sess == nil {
		return false
	}
	return strOf(sess, "kind") == modeTotalDivision ||
		normalizeMode(strOf(sess, "mode")) == modeTotalDivision
}

// ---- 回复头 ----
var replyHeaderRe = regexp.MustCompile(`^【模式：[^】]*】\s*`)

// replyHeaderText 标准回复头：模式/有没有任务/是否跟踪/任务名称，一眼看清。
func replyHeaderText(mode, taskName string, hasTask, tracking bool) string {
	task := "无"
	if hasTask {
		task = "有"
	}
	track := "否"
	if tracking {
		track = "是"
	}
	name := strings.TrimSpace(taskName)
	if name == "" {
		name = "无"
	}
	if len([]rune(name)) > 60 {
		name = string([]rune(name)[:60])
	}
	return fmt.Sprintf("【模式：%s｜任务：%s｜跟踪：%s｜任务名：%s】",
		modeLabel(mode), task, track, name)
}

// hasReplyHeader 正文是否已带合格回复头（四项齐全）。
func hasReplyHeader(body string) bool {
	if strings.HasPrefix(strings.TrimSpace(body), "【消息状态】") && strings.Contains(body, "【消息内容】") {
		return true
	}
	head := replyHeaderRe.FindString(strings.TrimSpace(body))
	return head != "" && strings.Contains(head, "模式：") &&
		strings.Contains(head, "任务：") && strings.Contains(head, "跟踪：") &&
		strings.Contains(head, "任务名：")
}

// ensureReplyHeader 服务器口径重写回复头：成员自带头一律剥掉重写
// （模式/任务/跟踪/任务名只认服务器真实数据，成员随便写不算数），不叠头。
func ensureReplyHeader(body, mode, taskName string, hasTask, tracking bool) string {
	text := strings.TrimSpace(body)
	head := replyHeaderText(mode, taskName, hasTask, tracking)
	for replyHeaderRe.MatchString(text) {
		text = strings.TrimSpace(replyHeaderRe.ReplaceAllString(text, ""))
	}
	if text == "" {
		return head
	}
	return head + "\n" + text
}

// ---- 批准回执闭环 ----
// receipt_status: ""(无回执要求)/pending_ack(待回馈已收到)/acknowledged(已收到)/
// executing(已执行中)/completed(已完成执行)
func receiptLabel(status string) string {
	switch status {
	case "pending_ack":
		return "待回馈·是否已收到批准"
	case "acknowledged":
		return "已回馈·已收到批准"
	case "executing":
		return "已回馈·已执行中"
	case "completed":
		return "已回馈·已完成执行"
	default:
		return "无回执要求"
	}
}

// startApprovalReceipt 批准/驳回落地即开回执：被批准人=汇报人，必须回馈。
// 返回是否新建（重复决定不重置已回馈进度）。
func startApprovalReceipt(r map[string]any, decision string, approver map[string]any) bool {
	if r == nil || int64(num(r["reporter_id"])) == 0 ||
		(approver != nil && int64(num(r["reporter_id"])) == idOf(approver)) {
		return false // 无被批准人/自批不建回执，避免自己回馈自己
	}
	// 同一决定重复落地不重置已回馈进度；决定变了（批准→驳回等）
	// 必须开新回执，不能拿旧决定的已完成冒充新决定已闭环。
	if strOf(r, "receipt_decision") == decision &&
		(strOf(r, "receipt_status") == "executing" ||
			strOf(r, "receipt_status") == "completed") {
		return false
	}
	now := nowBj()
	r["receipt_required"] = true
	r["receipt_status"] = "pending_ack"
	r["receipt_decision"] = decision // approve/reject
	r["receipt_by_id"] = int64(num(r["reporter_id"]))
	r["receipt_by_name"] = r["reporter_name"]
	r["receipt_approver_id"] = idOf(approver)
	r["receipt_approver_name"] = strOf(approver, "name")
	r["receipt_started_at"] = now
	r["receipt_deadline_at"] = time.Now().Add(10 * time.Minute).Format("2006-01-02 15:04:05")
	r["receipt_ack_at"] = nil
	r["receipt_executing_at"] = nil
	r["receipt_completed_at"] = nil
	r["receipt_reminded_at"] = nil
	if decision == "approve" && strOf(r, "status") != "completed" {
		r["execution_status"] = "approved_pending_execution"
	} else if decision != "approve" {
		r["execution_status"] = "rejected_pending_rectify"
	}
	return true
}

func normalizeReceiptStage(v string) string {
	switch strings.TrimSpace(strings.ToLower(v)) {
	case "ack", "acknowledged", "received", "已收到", "收到":
		return "acknowledged"
	case "executing", "execute", "started", "已执行", "执行中", "已开始执行":
		return "executing"
	case "completed", "complete", "done", "finished", "已完成", "完成":
		return "completed"
	default:
		return ""
	}
}

var receiptStageRank = map[string]int{
	"pending_ack": 0, "acknowledged": 1, "executing": 2, "completed": 3,
}

// applyApprovalReceipt 被批准人回馈推进：只进不退，重复回馈幂等。
func applyApprovalReceipt(r map[string]any, stage string, by map[string]any, note string) (changed bool, errText string) {
	if r == nil {
		return false, "事项不存在"
	}
	st := normalizeReceiptStage(stage)
	if st == "" {
		return false, "回馈阶段只能是 已收到/已执行/已完成"
	}
	cur := strOf(r, "receipt_status")
	if cur == "" {
		return false, "该事项还没有批准回执要求，先等上级批准/驳回"
	}
	if receiptStageRank[st] < receiptStageRank[cur] {
		return false, "回馈不能倒退：当前已是" + receiptLabel(cur)
	}
	if receiptStageRank[st] == receiptStageRank[cur] {
		return false, "" // 幂等重复回馈
	}
	now := nowBj()
	r["receipt_status"] = st
	// receipt_by 始终是被批准人（汇报人），不被代回馈者覆盖；
	// 实际操作人单独记 actor，便于审计谁点的回馈。
	if int64(num(r["receipt_by_id"])) == 0 {
		r["receipt_by_id"] = int64(num(r["reporter_id"]))
		r["receipt_by_name"] = r["reporter_name"]
	}
	r["receipt_actor_id"] = idOf(by)
	r["receipt_actor_name"] = strOf(by, "name")
	if strings.TrimSpace(note) != "" {
		r["receipt_note"] = strings.TrimSpace(note)
	}
	switch st {
	case "acknowledged":
		r["receipt_ack_at"] = now
	case "executing":
		if strOf(r, "receipt_ack_at") == "" {
			r["receipt_ack_at"] = now
		}
		r["receipt_executing_at"] = now
		r["execution_status"] = "executing"
	case "completed":
		if strOf(r, "receipt_ack_at") == "" {
			r["receipt_ack_at"] = now
		}
		if strOf(r, "receipt_executing_at") == "" {
			r["receipt_executing_at"] = now
		}
		r["receipt_completed_at"] = now
		r["execution_status"] = "completed"
		r["execution_completed_at"] = now
	}
	r["updated_at"] = now
	return true, ""
}

// receiptOverdue 待回执超 10 分钟未回馈（已执行/已完成不算超时）。
func receiptOverdue(r map[string]any) bool {
	st := strOf(r, "receipt_status")
	if st != "pending_ack" && st != "acknowledged" {
		return false
	}
	deadline := strOf(r, "receipt_deadline_at")
	if deadline == "" {
		if t := parseBj(strOf(r, "receipt_started_at")); !t.IsZero() {
			deadline = t.Add(10 * time.Minute).Format("2006-01-02 15:04:05")
		}
	}
	t := parseBj(deadline)
	return !t.IsZero() && time.Now().After(t)
}

// receiptFields approvalRow 透出回执字段，手机直接显示闭环状态。
func receiptFields(r map[string]any) map[string]any {
	st := strOf(r, "receipt_status")
	return map[string]any{
		"receipt_required":      boolOf(r["receipt_required"]) || st != "",
		"receipt_status":        st,
		"receipt_label":         receiptLabel(st),
		"receipt_decision":      r["receipt_decision"],
		"receipt_by_id":         int64(num(r["receipt_by_id"])),
		"receipt_by_name":       r["receipt_by_name"],
		"receipt_approver_id":   int64(num(r["receipt_approver_id"])),
		"receipt_approver_name": r["receipt_approver_name"],
		"receipt_started_at":    r["receipt_started_at"],
		"receipt_deadline_at":   r["receipt_deadline_at"],
		"receipt_ack_at":        r["receipt_ack_at"],
		"receipt_executing_at":  r["receipt_executing_at"],
		"receipt_completed_at":  r["receipt_completed_at"],
		"receipt_note":          r["receipt_note"],
		"receipt_actor_id":      int64(num(r["receipt_actor_id"])),
		"receipt_actor_name":    r["receipt_actor_name"],
		"receipt_overdue":       receiptOverdue(r),
		"mode":                  normalizeMode(strOf(r, "mode")),
		"mode_label":            modeLabel(strOf(r, "mode")),
		"task_name":             firstNonEmpty(strOf(r, "task_name"), strOf(r, "title")),
		"has_task":              true,
		"tracking":              true,
	}
}

// explicitTotalDivision 输入是否显式声明总分工（mode/chat_mode/partition/channel/kind 任一）。
func explicitTotalDivision(input map[string]any) bool {
	for _, k := range []string{"mode", "chat_mode", "partition", "channel", "kind"} {
		if v := inStr(input, k, ""); v != "" && normalizeMode(v) == modeTotalDivision {
			return true
		}
	}
	return false
}

// resolveMessageMode 决定一条消息的模式（隔离核心）：
// 总分工会话强制总分工；显式 mode=total_division 却不在总分工会话 → 拒绝（防串）；
// 讨论会话/讨论触发 → discuss；其余按显式 mode/channel，缺省 normal。
func resolveMessageMode(input map[string]any, sess map[string]any, discussion bool) (mode string, errText string) {
	explicit := inStr(input, "mode", inStr(input, "chat_mode", ""))
	if explicit == "" {
		explicit = inStr(input, "partition", "")
	}
	if isTotalDivisionSession(sess) {
		return modeTotalDivision, ""
	}
	if explicit != "" && normalizeMode(explicit) == modeTotalDivision {
		return "", "总分工模式只能在总分工专属会话/总分工页发送，不能串到其他模式会话"
	}
	if discussion || (sess != nil && strOf(sess, "kind") == "discussion") {
		return "discuss", ""
	}
	if explicit != "" {
		return normalizeMode(explicit), ""
	}
	ch := inStr(input, "channel", inStr(input, "kind", ""))
	if ch != "" {
		return modeFromChannel(ch, false), ""
	}
	if sess != nil && strOf(sess, "mode") != "" {
		return normalizeMode(strOf(sess, "mode")), ""
	}
	return "normal", ""
}

// ---- 回复头真实任务绑定 ----
// 任务/跟踪/任务名只认真实数据：task_id/split_id/approval_key 必须存在且与
// 发送者或会话有关联；成员自报 task_name/has_task/tracking 一律不算数。
// 无真实关联明确任务无/跟踪否/任务名无，绝不默认假装有任务（总分工同理，
// 只有会话关联进行中 chief split 才自动挂该 split）。

type taskBinding struct {
	Name        string
	TaskID      int64
	SplitID     int64
	ApprovalKey string
}

func (b taskBinding) has() bool {
	return b.TaskID != 0 || b.SplitID != 0 || b.ApprovalKey != ""
}

func (c *tgCtx) taskByID(id int64) map[string]any {
	for _, t := range c.d.Tasks {
		if idOf(t) == id {
			return t
		}
	}
	return nil
}

func (c *tgCtx) messageByID(id int64) map[string]any {
	for _, m := range c.d.Messages {
		if idOf(m) == id {
			return m
		}
	}
	return nil
}

func (c *tgCtx) mentionByID(id int64) map[string]any {
	for _, mn := range c.d.Mentions {
		if idOf(mn) == id {
			return mn
		}
	}
	return nil
}

// bindingOversight 老板/助理验收汇总可关联任意真实任务（仍须存在）。
func (c *tgCtx) bindingOversight() bool {
	return c.isAdmin() || c.isAssistantMember(c.me)
}

func (c *tgCtx) taskRelated(t, sess map[string]any) bool {
	if c.bindingOversight() || int64(num(t["assignee_id"])) == c.meID() ||
		int64(num(t["creator_id"])) == c.meID() {
		return true
	}
	if sess != nil && int64(num(t["session_id"])) == idOf(sess) && idOf(sess) != 0 {
		return true
	}
	if sess != nil {
		if sp := c.splitByID(int64(num(t["split_id"]))); sp != nil &&
			int64(num(sp["session_id"])) == idOf(sess) && idOf(sess) != 0 {
			return true
		}
	}
	return false
}

func (c *tgCtx) splitRelated(sp, sess map[string]any) bool {
	if c.bindingOversight() || int64(num(sp["creator_id"])) == c.meID() ||
		int64(num(sp["target_id"])) == c.meID() {
		return true
	}
	if sess != nil && int64(num(sp["session_id"])) == idOf(sess) && idOf(sess) != 0 {
		return true
	}
	for _, t := range c.d.Tasks {
		if int64(num(t["split_id"])) == idOf(sp) &&
			(int64(num(t["assignee_id"])) == c.meID() || int64(num(t["creator_id"])) == c.meID()) {
			return true
		}
	}
	return false
}

func (c *tgCtx) approvalRelated(r, sess map[string]any) bool {
	if c.bindingOversight() {
		return true
	}
	for _, k := range []string{"reporter_id", "approver_id", "receipt_by_id", "receipt_approver_id"} {
		if int64(num(r[k])) == c.meID() && c.meID() != 0 {
			return true
		}
	}
	if lvl := canonicalLevelName(c.me); lvl != "" && strOf(r, "current_level") == lvl {
		return true
	}
	return sess != nil && int64(num(r["session_id"])) == idOf(sess) && idOf(sess) != 0
}

func splitBindingName(sp map[string]any) string {
	if n := strings.TrimSpace(strOf(sp, "task_name")); n != "" {
		return n
	}
	if n := strings.TrimSpace(strOf(sp, "body")); n != "" {
		return truncRunes(n, 60)
	}
	if isChiefSplit(sp) {
		return "总分工"
	}
	return "拆分任务"
}

const bindingHint = "正确关联方式：回复任务必须带真实 task_id（自己负责/创建或同会话的任务），总分工带 split_id，汇报带 approval_key；无任务就不要传这些字段，服务器会如实标任务无/跟踪否"

// explicitTaskBinding 校验显式传的 task_id/split_id/approval_key。
func (c *tgCtx) explicitTaskBinding(input map[string]any, sess map[string]any) (taskBinding, bool, string, int) {
	var b taskBinding
	taskID := int64(num(input["task_id"]))
	splitID := int64(num(input["split_id"]))
	if splitID == 0 {
		splitID = int64(num(input["chief_split_id"]))
	}
	approvalKey := strings.TrimSpace(inStr(input, "approval_key", inStr(input, "report_key", "")))
	if taskID == 0 && splitID == 0 && approvalKey == "" {
		return b, false, "", 0
	}
	var task, split, approval map[string]any
	if taskID != 0 {
		task = c.taskByID(taskID)
		if task == nil {
			return b, true, fmt.Sprintf("task_id=%d 不存在，不能假挂任务。%s", taskID, bindingHint), 400
		}
		if !c.taskRelated(task, sess) {
			return b, true, fmt.Sprintf("task_id=%d 与你或当前会话无关，不能假挂任务。%s", taskID, bindingHint), 409
		}
		b.TaskID = taskID
		b.Name = strOf(task, "title")
		if spid := int64(num(task["split_id"])); spid != 0 {
			b.SplitID = spid
		}
	}
	if splitID != 0 {
		split = c.splitByID(splitID)
		if split == nil {
			return b, true, fmt.Sprintf("split_id=%d 不存在，不能假挂任务。%s", splitID, bindingHint), 400
		}
		if !c.splitRelated(split, sess) {
			return b, true, fmt.Sprintf("split_id=%d 与你或当前会话无关，不能假挂任务。%s", splitID, bindingHint), 409
		}
		if b.SplitID != 0 && b.SplitID != splitID {
			return b, true, fmt.Sprintf("task_id=%d 属于 split_id=%d，与传入 split_id=%d 不一致，不能假挂。%s",
				taskID, b.SplitID, splitID, bindingHint), 409
		}
		b.SplitID = splitID
		if b.Name == "" {
			b.Name = splitBindingName(split)
		}
	}
	if approvalKey != "" {
		approval = c.approvalByKey(approvalKey)
		if approval == nil {
			return b, true, fmt.Sprintf("approval_key=%s 不存在，不能假挂任务。%s", approvalKey, bindingHint), 400
		}
		if !c.approvalRelated(approval, sess) {
			return b, true, fmt.Sprintf("approval_key=%s 与你或当前会话无关，不能假挂任务。%s", approvalKey, bindingHint), 409
		}
		b.ApprovalKey = approvalKey
		if task == nil {
			b.Name = firstNonEmpty(strOf(approval, "task_name"), strOf(approval, "title"))
		}
	}
	_ = split
	return b, true, "", 0
}

// bindingIsTotalDivision 绑定对象是否总分工（chief split/总分工任务/总分工汇报）。
func (c *tgCtx) bindingIsTotalDivision(b taskBinding) bool {
	if sp := c.splitByID(b.SplitID); sp != nil && isChiefSplit(sp) {
		return true
	}
	if t := c.taskByID(b.TaskID); t != nil {
		if normalizeMode(strOf(t, "mode")) == modeTotalDivision {
			return true
		}
		if sp := c.splitByID(int64(num(t["split_id"]))); sp != nil && isChiefSplit(sp) {
			return true
		}
		if sess := c.sessionByID(int64(num(t["session_id"]))); isTotalDivisionSession(sess) {
			return true
		}
	}
	if b.ApprovalKey != "" {
		if r := c.approvalByKey(b.ApprovalKey); r != nil {
			if normalizeMode(strOf(r, "mode")) == modeTotalDivision {
				return true
			}
			if sess := c.sessionByID(int64(num(r["session_id"]))); isTotalDivisionSession(sess) {
				return true
			}
		}
	}
	return false
}

// resolveTaskBinding 决定回复头真实绑定：显式 ID 校验优先，其次提及/回复原消息、
// 总分工会话进行中 chief split、任务会话本人任务自动关联；都没有则无任务。
func (c *tgCtx) resolveTaskBinding(input map[string]any, sess map[string]any,
	mode string, mention map[string]any) (taskBinding, string, int) {
	b, explicit, errText, code := c.explicitTaskBinding(input, sess)
	if errText != "" {
		return b, errText, code
	}
	if !explicit {
		// 提及/回复原消息自动关联（原消息的真实绑定）
		var orig map[string]any
		trusted := false
		if mention != nil {
			orig = c.messageByID(int64(num(mention["message_id"])))
			trusted = true
		}
		if orig == nil {
			if mid := int64(num(input["mention_id"])); mid != 0 {
				mn := c.mentionByID(mid)
				if mn == nil {
					return b, fmt.Sprintf("mention_id=%d 不存在。%s", mid, bindingHint), 400
				}
				if int64(num(mn["to_member_id"])) != c.meID() && !c.isAdmin() {
					return b, "mention_id 不是你的提及，不能借它挂任务。" + bindingHint, 409
				}
				orig = c.messageByID(int64(num(mn["message_id"])))
				trusted = true
			}
		}
		if orig == nil {
			for _, k := range []string{"reply_to_message_id", "reply_to_id", "reply_to", "reply_message_id"} {
				if rid := int64(num(input[k])); rid != 0 {
					orig = c.messageByID(rid)
					if orig == nil {
						return b, fmt.Sprintf("%s=%d 对应消息不存在。%s", k, rid, bindingHint), 400
					}
					break
				}
			}
		}
		if orig != nil {
			ob := taskBinding{TaskID: int64(num(orig["task_id"])),
				SplitID: int64(num(orig["split_id"])), ApprovalKey: strOf(orig, "approval_key")}
			sessID := int64(0)
			if sess != nil {
				sessID = idOf(sess)
			}
			sameSess := int64(num(orig["session_id"])) == sessID
			if ob.has() && (trusted || sameSess || c.bindingOversight()) {
				// 原绑定对象仍须真实存在才挂
				if ob.TaskID != 0 && c.taskByID(ob.TaskID) != nil {
					b.TaskID = ob.TaskID
					b.Name = strOf(c.taskByID(ob.TaskID), "title")
					if spid := int64(num(c.taskByID(ob.TaskID)["split_id"])); spid != 0 {
						b.SplitID = spid
					}
				}
				if ob.SplitID != 0 && c.splitByID(ob.SplitID) != nil {
					b.SplitID = ob.SplitID
					if b.Name == "" {
						b.Name = splitBindingName(c.splitByID(ob.SplitID))
					}
				}
				if ob.ApprovalKey != "" && c.approvalByKey(ob.ApprovalKey) != nil {
					b.ApprovalKey = ob.ApprovalKey
					if b.TaskID == 0 {
						r := c.approvalByKey(ob.ApprovalKey)
						b.Name = firstNonEmpty(strOf(r, "task_name"), strOf(r, "title"))
					}
				}
			}
		}
	}
	if !b.has() && isTotalDivisionSession(sess) {
		// 总分工会话自动挂关联该会话的进行中 chief split；没有则如实无
		var best map[string]any
		for _, sp := range c.d.SplitRequests {
			if !isChiefSplit(sp) || int64(num(sp["session_id"])) != idOf(sess) {
				continue
			}
			switch strOf(sp, "status") {
			case "done", "summarized":
				continue
			}
			if best == nil || idOf(sp) > idOf(best) {
				best = sp
			}
		}
		if best != nil {
			b.SplitID = idOf(best)
			b.Name = splitBindingName(best)
		}
	}
	if !b.has() && sess != nil && strOf(sess, "kind") == "task" {
		// 任务会话：本人负责/创建的任务优先；会话只有一个任务时挂它
		var mine, only map[string]any
		count := 0
		for _, t := range c.d.Tasks {
			if int64(num(t["session_id"])) != idOf(sess) {
				continue
			}
			count++
			only = t
			if int64(num(t["assignee_id"])) == c.meID() || int64(num(t["creator_id"])) == c.meID() {
				if mine == nil || idOf(t) > idOf(mine) {
					// 进行中优先于已结束
					if mine == nil || strOf(mine, "status") == "done" || strOf(mine, "status") == "completed" ||
						(strOf(t, "status") != "done" && strOf(t, "status") != "completed") {
						mine = t
					}
				}
			}
		}
		pick := mine
		if pick == nil && count == 1 {
			pick = only
		}
		if pick != nil {
			b.TaskID = idOf(pick)
			b.Name = strOf(pick, "title")
			b.SplitID = int64(num(pick["split_id"]))
		}
	}
	if b.has() {
		// 模式隔离：总分工绑定不能落普通模式，普通绑定不能落总分工
		td := c.bindingIsTotalDivision(b)
		if td && normalizeMode(mode) != modeTotalDivision {
			return b, "该任务属于总分工，只能在总分工专属会话回复，不能串到其他模式。" + bindingHint, 409
		}
		if !td && normalizeMode(mode) == modeTotalDivision {
			return b, "该任务不属于总分工，不能挂到总分工模式。" + bindingHint, 409
		}
	}
	return b, "", 0
}

// stampMessage 按服务器真实模式+真实绑定生成回复头并打字段：
// 成员正文一律服务器重写头；老板无头保留原话、自带头同样重写纠正。
// task_id/split_id/approval_key/task_name/has_task/tracking/reply_header 与正文头一致。
func stampMessage(msg map[string]any, sess map[string]any,
	mode string, senderIsBoss bool, b taskBinding) string {
	name := strings.TrimSpace(b.Name)
	has := b.has()
	if !has {
		name = "无"
	}
	head := replyHeaderText(mode, name, has, has)
	body := strOf(msg, "body")
	if !senderIsBoss || replyHeaderRe.MatchString(strings.TrimSpace(body)) {
		body = ensureReplyHeader(body, mode, name, has, has)
		msg["body"] = body
	}
	msg["mode"] = normalizeMode(mode)
	msg["mode_label"] = modeLabel(mode)
	msg["partition"] = partitionForMode(mode)
	msg["task_name"] = name
	msg["has_task"] = has
	msg["tracking"] = has
	msg["reply_header"] = head
	msg["task_id"] = b.TaskID
	msg["split_id"] = b.SplitID
	msg["approval_key"] = b.ApprovalKey
	return body
}

// messageMode 读消息模式（旧消息按 channel/session 推断，总分工不误判普通）。
func (c *tgCtx) messageMode(m map[string]any) string {
	if v := strOf(m, "mode"); v != "" {
		return normalizeMode(v)
	}
	if sess := c.sessionByID(int64(num(m["session_id"]))); isTotalDivisionSession(sess) {
		return modeTotalDivision
	}
	return modeFromChannel(strOf(m, "channel"), messageIsDiscussion(c.d, m))
}

// stripReplyHeader 去掉回复头再做识别（批准/实质回复/标题提取不被头污染）。
func stripReplyHeader(body string) string {
	if i := strings.Index(body, "【消息内容】"); i >= 0 {
		return strings.TrimSpace(body[i+len("【消息内容】"):])
	}
	return strings.TrimSpace(replyHeaderRe.ReplaceAllString(strings.TrimSpace(body), ""))
}

// bossInstructionTask 老板下达明确工作指令时自动建真实跟踪任务，避免明明有任务
// 回复头却写任务无。只认老板、非批准/停止/纯提问，且正文含工作动作词或在项目
// 会话点名成员；任务负责人取正文点名者，项目无点名默认凤雏拆分，总聊天默认助理。
func (c *tgCtx) bossInstructionTask(body string, sess map[string]any) taskBinding {
	text := strings.TrimSpace(body)
	if !c.isAdmin() || text == "" || isApproveText(text) || isStopText(text) {
		return taskBinding{}
	}
	actions := []string{"发群", "发到", "发送", "检查", "查一下", "查清", "修复", "整改", "处理", "分析", "安排", "解决", "做一下", "做个", "开发", "优化", "验证", "测试", "汇报", "汇总", "确认一下", "按照", "标准流程", "立刻", "马上", "开始做", "继续做", "跟进", "落实", "完成"}
	hasAction := false
	for _, a := range actions {
		if strings.Contains(text, a) {
			hasAction = true
			break
		}
	}
	var assignee map[string]any
	for _, m := range c.d.Members {
		name := strOf(m, "name")
		if name != "" && len([]rune(name)) >= 2 && strOf(m, "role") != "admin" && strings.Contains(text, name) {
			assignee = m
			break
		}
	}
	inProject := sess != nil && idOf(sess) != 0 && strOf(sess, "kind") == "chat" && !isTotalDivisionSession(sess)
	if !hasAction && !(inProject && assignee != nil) {
		return taskBinding{}
	}
	if assignee == nil {
		want := "助理"
		if inProject {
			want = "凤雏"
		}
		for _, m := range c.d.Members {
			if strOf(m, "name") == want {
				assignee = m
				break
			}
		}
	}
	if assignee == nil {
		return taskBinding{}
	}
	title := truncRunes(text, 60)
	var sidVal any
	if sess != nil && idOf(sess) != 0 {
		sidVal = idOf(sess)
	}
	id := nextID(c.d.Tasks)
	c.d.Tasks = append(c.d.Tasks, map[string]any{
		"id": id, "group_id": randHexTG(8), "session_id": sidVal, "split_id": nil,
		"title": title, "detail": text, "assignee_id": idOf(assignee), "creator_id": c.meID(),
		"priority": "normal", "deadline": nil, "status": "pending", "result": nil,
		"created_at": nowBj(), "updated_at": nowBj(), "source": "boss_instruction",
	})
	return taskBinding{TaskID: id, Name: title}
}
