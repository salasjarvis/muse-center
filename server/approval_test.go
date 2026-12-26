package main

import (
	"strings"
	"testing"
)

func approvalOf(t *testing.T, payload map[string]any) map[string]any {
	t.Helper()
	a, ok := payload["approval"].(map[string]any)
	if !ok || a == nil {
		t.Fatalf("approval missing in %+v", payload)
	}
	return a
}

func TestStructuredApprovalChainCompletedAndPermissions(t *testing.T) {
	srv := setupSSETest(t)
	db.Members = append(db.Members, member(4, "凤雏", "member", "fengchu-token"), member(5, "颜良", "member", "yanliang-token"))
	normalizeDB(&db)

	// 颜良注册汇报：当前层卧龙，未批准/处理中待确认，普通汇报判断被剥
	reg := apiCall(t, srv, "approval_upsert", "yanliang-token",
		`{"key":"rpt-a1","title":"天线测试结果","assistant_judgment":"成员预填不算"}`)
	a := approvalOf(t, reg)
	if a["status"] != "pending" || a["status_label"] != "未批准" || a["current_level"] != "卧龙" ||
		a["next_level"] != "凤雏" || a["processing_status"] != "processing" ||
		a["display_status"] != "处理中待确认" || a["assistant_judgment"] != nil {
		t.Fatalf("register %+v", a)
	}
	// 自己不能批准、非当前层不能批准
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "yanliang-token", `{"key":"rpt-a1"}`); code != 403 {
		t.Fatalf("own approve code=%d want 403", code)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "fengchu-token", `{"key":"rpt-a1"}`); code != 403 {
		t.Fatalf("wrong level code=%d want 403", code)
	}
	// 新规：普通 report 一层批准即 completed，不再逐级传凤雏/助理/老板
	a = approvalOf(t, apiCall(t, srv, "approval_decide", "wolong-token",
		`{"key":"rpt-a1","decision":"approve","reason":"证据齐"}`))
	if a["status"] != "completed" || a["current_level"] != "" || a["completed"] != true ||
		a["approver_name"] != "卧龙" || a["completed_by_name"] != "卧龙" ||
		a["reason"] != "证据齐" || a["decided_at"] == nil || a["boss_pending"] != false {
		t.Fatalf("wolong one-layer approve completed %+v", a)
	}
	// 重大事项才进助理：颜良 major→卧龙批准进助理（不经凤雏逐级），助理带判断进老板
	apiCall(t, srv, "report_submit", "yanliang-token",
		`{"key":"rpt-major","title":"改规则事项","body":"重大事项","type":"major"}`)
	a = approvalOf(t, apiCall(t, srv, "approval_approve", "wolong-token", `{"key":"rpt-major","reason":"重大上报助理汇总"}`))
	if a["status"] != "approved" || a["current_level"] != "助理" || a["completed"] != false {
		t.Fatalf("major wolong approve to assistant %+v", a)
	}
	a = approvalOf(t, apiCall(t, srv, "approval_approve", "jarvis-token",
		`{"key":"rpt-major","assistant_judgment":"可执行，风险低，建议批准"}`))
	if a["current_level"] != "老板" || a["assistant_submitted"] != true ||
		a["assistant_judgment"] != "可执行，风险低，建议批准" {
		t.Fatalf("assistant approve %+v", a)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "jarvis-token", `{"key":"rpt-major"}`); code != 403 {
		t.Fatalf("boss level member code=%d want 403", code)
	}
	a = approvalOf(t, apiCall(t, srv, "approval_confirm", "boss-token", `{"key":"rpt-major"}`))
	if a["status"] != "completed" || a["status_label"] != "已处理完" || a["completed"] != true ||
		a["processing_status"] != "completed" || a["display_status"] != "处理完成" ||
		a["completed_by_name"] != "老板" || a["confirmed_by_name"] != "老板" ||
		a["completed_at"] == nil || a["confirmed_at"] == nil || a["execution_status"] != "completed" {
		t.Fatalf("boss confirm completed %+v", a)
	}
	// 列表可按 completed/approved 读到
	list := apiCall(t, srv, "approvals&status=completed", "boss-token", "")
	if list["count"].(float64) != 2 { // 普通一层完成 + 重大老板确认完成
		t.Fatalf("completed list %+v", list)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "boss-token", `{"key":"rpt-major"}`); code != 409 {
		t.Fatalf("re-approve completed code=%d want 409", code)
	}
	// 驳回
	apiCall(t, srv, "approval_upsert", "yanliang-token", `{"key":"rpt-a2","title":"待整改事项"}`)
	a = approvalOf(t, apiCall(t, srv, "approval_reject", "wolong-token", `{"key":"rpt-a2","reason":"证据不足"}`))
	if a["status"] != "rejected" || a["status_label"] != "已驳回" || a["completed"] != false {
		t.Fatalf("reject %+v", a)
	}
}

func TestApprovalTextCompatAndDeviationJudgment(t *testing.T) {
	srv := setupSSETest(t)
	db.Members = append(db.Members, member(4, "凤雏", "member", "fengchu-token"))
	normalizeDB(&db)

	// 汇报消息自动注册 message:<id>，执行完成但待确认
	msg := apiCall(t, srv, "messages", "wolong-token",
		`{"body":"【汇报】链路预算复核\n执行完成，数据齐全","channel":"report"}`)
	a := approvalOf(t, msg)
	key, _ := a["key"].(string)
	if !strings.HasPrefix(key, "message:") || a["status"] != "pending" ||
		a["current_level"] != "凤雏" || a["execution_status"] != "completed" ||
		a["display_status"] != "处理中待确认" {
		t.Fatalf("report register %+v", a)
	}
	// 请批准不落决定
	apiCall(t, srv, "messages", "fengchu-token", `{"body":"卧龙的链路预算复核请批准后再说"}`)
	list := apiCall(t, srv, "approvals&key="+key, "boss-token", "")
	if approvalOf(t, list)["status"] != "pending" {
		t.Fatalf("request should not decide %+v", list)
	}
	// 新规：群文字本层批准普通 report 带 key 自动落结构化，一层即 completed
	msg = apiCall(t, srv, "messages", "fengchu-token",
		`{"body":"【本层批准·进下一层】卧龙「链路预算复核」汇报key=`+key+` 理由：复核无误"}`)
	a = approvalOf(t, msg)
	if a["status"] != "completed" || a["current_level"] != "" || a["completed"] != true ||
		a["approver_name"] != "凤雏" || a["confirmed_by_name"] != "凤雏" {
		t.Fatalf("text approve one-layer completed %+v", a)
	}
	// 已终局后助理再发已确认完成不重复推进，确认人仍为一层批准人凤雏
	msg = apiCall(t, srv, "messages", "jarvis-token",
		`{"body":"卧龙「链路预算复核」已确认完成 汇报key=`+key+` 理由：验收证据齐全"}`)
	a = approvalOf(t, msg)
	if a["status"] != "completed" || a["completed"] != true || a["confirmed_by_name"] != "凤雏" ||
		a["completed_at"] == nil || a["display_status"] != "处理完成" {
		t.Fatalf("text confirm after completed %+v", a)
	}
	// 助理上报偏离规则进老板待拍板带判断；漏洞类型同理
	msg = apiCall(t, srv, "messages", "jarvis-token",
		`{"body":"报告群主：成员偏离规则自创新规则上报老板待拍板\n【助理判断】不可执行，风险高，建议驳回","channel":"report"}`)
	a = approvalOf(t, msg)
	if a["type"] != "rule_deviation" || a["type_label"] != "偏离规则" ||
		a["current_level"] != "老板" || a["assistant_submitted"] != true ||
		!strings.Contains(a["assistant_judgment"].(string), "建议驳回") {
		t.Fatalf("deviation %+v", a)
	}
	reg := apiCall(t, srv, "approval_upsert", "jarvis-token",
		`{"key":"vuln-1","title":"回复流程漏洞","type":"漏洞","assistant_judgment":"可执行修复，建议批准"}`)
	a = approvalOf(t, reg)
	if a["type"] != "vulnerability" || a["current_level"] != "老板" || a["assistant_submitted"] != true {
		t.Fatalf("vuln register %+v", a)
	}
	// 规则下发含结构化/偏离/已完成/自动关闭
	rules := apiCall(t, srv, "rules", "boss-token", "")
	rule, _ := rules["rule"].(string)
	for _, want := range []string{"结构化批准状态", "偏离规则/漏洞", "助理判断", "成员普通汇报不加助理判断",
		"status=completed", "处理完成", "自动关闭", "防误提醒",
		"批准记录本身不算未批准", "待批准只算助理提交老板",
		"report_submit", "必须带理由", "存待补理由", "老板批准/驳回理由可选",
		"审批只走一层", "普通事项一层批准即完成",
		"10分钟未处理低风险自动通过", "重大自动升级助理", "my_approval_queue"} {
		if !strings.Contains(rule, want) {
			t.Fatalf("rules missing %q", want)
		}
	}
}

func TestApprovalBackfillOldMessagesCompleted(t *testing.T) {
	d := DB{Members: []map[string]any{
		member(1, "老板", "admin", "boss-token"),
		member(2, "助理", "member", "jarvis-token"),
		member(3, "卧龙", "member", "wolong-token"),
		member(4, "凤雏", "member", "fengchu-token"),
	}, Messages: []map[string]any{
		{"id": int64(10), "member_id": int64(3), "session_id": nil, "channel": "report",
			"body": "【汇报】旧链路结果\n执行完成", "created_at": "2026-12-24 10:00:00"},
		{"id": int64(11), "member_id": int64(4), "session_id": nil, "channel": "chat",
			"body": "【本层批准·进下一层】卧龙「旧链路结果」汇报key=message:10", "created_at": "2026-12-24 10:05:00"},
		{"id": int64(12), "member_id": int64(2), "session_id": nil, "channel": "chat",
			"body": "卧龙「旧链路结果」已确认完成 汇报key=message:10", "created_at": "2026-12-24 10:10:00"},
		{"id": int64(13), "member_id": int64(3), "session_id": nil, "channel": "report",
			"body": "【汇报】未批旧事项\n执行完成待确认", "created_at": "2026-12-24 11:00:00"},
	}}
	normalizeDB(&d)
	if len(d.Approvals) != 2 {
		t.Fatalf("backfill approvals=%d %+v", len(d.Approvals), d.Approvals)
	}
	c := &tgCtx{d: &d, me: d.Members[0]}
	done := c.approvalByKey("message:10")
	// 新规回填：凤雏一层批准普通旧汇报即 completed，后续助理确认不改确认人
	if done == nil || strOf(done, "status") != "completed" || done["completed"] != true ||
		strOf(done, "current_level") != "" ||
		strOf(done, "confirmed_by_name") != "凤雏" || strOf(done, "completed_at") == "" {
		t.Fatalf("backfill completed %+v", done)
	}
	pend := c.approvalByKey("message:13")
	if pend == nil || strOf(pend, "status") != "pending" {
		t.Fatalf("backfill pending %+v", pend)
	}
}

func TestMentionAutoCloseOnSubstantiveReply(t *testing.T) {
	srv := setupSSETest(t)
	// 老板@助理，助理只发确认占位不关闭
	apiCall(t, srv, "messages", "boss-token", `{"body":"@助理 请验收甲"}`)
	apiCall(t, srv, "messages", "jarvis-token", `{"body":"收到"}`)
	pend := apiCall(t, srv, "pending_mentions", "jarvis-token", "")
	if pend["count"].(float64) != 1 {
		t.Fatalf("ack-only should stay pending %+v", pend)
	}
	// 实质普通回复自动关闭，2分钟候选为空
	msg := apiCall(t, srv, "messages", "jarvis-token", `{"body":"甲已验收，证据齐全无问题"}`)
	if ids, _ := msg["auto_closed_mention_ids"].([]any); len(ids) != 1 {
		t.Fatalf("auto closed %+v", msg)
	}
	pend = apiCall(t, srv, "pending_mentions", "jarvis-token", "")
	if pend["count"].(float64) != 0 {
		t.Fatalf("replied should not remind %+v", pend)
	}
	// 历史已回复未关闭对账：手工造 pending + 其后实质消息，pending_mentions 不再包含
	db.Mentions = append(db.Mentions, map[string]any{"id": int64(900), "message_id": int64(1),
		"from_member_id": int64(1), "to_member_id": int64(2), "session_id": int64(0),
		"status": "pending", "must_reply": int64(1), "trigger_type": "at",
		"created_at": nowBj()})
	pend = apiCall(t, srv, "pending_mentions", "jarvis-token", "")
	for _, x := range pend["mentions"].([]any) {
		if x.(map[string]any)["id"].(float64) == 900 {
			t.Fatalf("reconcile failed %+v", pend)
		}
	}
	// 跨会话不串关（单元）
	d := DB{Members: db.Members, Mentions: []map[string]any{
		{"id": int64(1), "message_id": int64(1), "to_member_id": int64(2), "session_id": int64(7),
			"status": "pending", "must_reply": int64(1)},
	}}
	normalizeDB(&d)
	c := &tgCtx{d: &d, me: d.Members[1]}
	if closed := c.autoCloseMentionsOnReply(5, 0, "主群实质回复内容", nil, 0); len(closed) != 0 {
		t.Fatalf("cross session closed %v", closed)
	}
	if closed := c.autoCloseMentionsOnReply(5, 7, "同会话实质回复内容", nil, 0); len(closed) != 1 {
		t.Fatalf("same session not closed %v", closed)
	}
}

func TestConcurrentApprovalNormalizeNoCrash(t *testing.T) {
	srv := setupSSETest(t)
	apiCall(t, srv, "approval_upsert", "wolong-token", `{"key":"conc-1","title":"并发事项"}`)
	done := make(chan bool, 40)
	for i := 0; i < 40; i++ {
		go func(n int) {
			action := "approvals"
			if n%2 == 0 {
				action = "messages"
			}
			code, _ := apiStatus(t, srv.URL, action, "boss-token", "")
			done <- code == 200
		}(i)
	}
	for i := 0; i < 40; i++ {
		if !<-done {
			t.Fatal("concurrent request failed")
		}
	}
}

func TestReportBodySelfConfirmNotDecision(t *testing.T) {
	srv := setupSSETest(t)
	msg := apiCall(t, srv, "messages", "wolong-token",
		`{"body":"【汇报】自述事项\n执行完成，已确认无误，已批准入卷","channel":"report"}`)
	a := approvalOf(t, msg)
	if a["status"] != "pending" || a["completed"] != false {
		t.Fatalf("self confirm should stay pending %+v", a)
	}
	pend := apiCall(t, srv, "pending_mentions", "jarvis-token", "")
	for _, x := range pend["mentions"].([]any) {
		if x.(map[string]any)["must_reply"] != true {
			t.Fatalf("reminder candidate must_reply only %+v", pend)
		}
	}
}

func TestApproveMessageMentioningRejectNotRejected(t *testing.T) {
	if isDec, approve, _, _ := parseApprovalText("【本层批准·进下一层】卧龙事项，驳回退回整改口径不变"); !isDec || !approve {
		t.Fatal("explicit approve should win over reject wording")
	}
	if isDec, approve, _, _ := parseApprovalText("【汇报驳回·退回整改】卧龙事项证据不足"); !isDec || approve {
		t.Fatal("explicit reject should parse")
	}
}

func addChainMembers() {
	db.Members = append(db.Members,
		member(4, "凤雏", "member", "fengchu-token"),
		member(5, "颜良", "member", "yanliang-token"),
		member(6, "文丑", "member", "wenchou-token"))
	normalizeDB(&db)
}

func queueKeys(payload map[string]any) map[string]map[string]any {
	out := map[string]map[string]any{}
	for _, x := range payload["queue"].([]any) {
		r := x.(map[string]any)
		out[r["key"].(string)] = r
	}
	return out
}

// 截图场景：凤雏在项目「学习」发【类型：汇报结果】已批准卧龙消息…，channel=report
// 不得把批准记录注册 pending 待助理；落到卧龙普通事项一层批准即 completed，不算老板待批准。
func TestScreenshotApprovalRecordNotPending(t *testing.T) {
	srv := setupSSETest(t)
	addChainMembers()
	sess := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"学习"}`)["session"].(map[string]any)
	sid := int64(sess["id"].(float64))
	// 卧龙在项目里汇报（消息 id 记下模拟 815）
	msg := apiCall(t, srv, "messages", "wolong-token",
		`{"body":"【汇报】学习项目阶段结果\n执行完成，证据齐全","channel":"report","session_id":`+itoa(sid)+`}`)
	wolongMsgID := int64(msg["id"].(float64))
	a := approvalOf(t, msg)
	if a["status"] != "pending" || a["current_level"] != "凤雏" || a["boss_pending"] != false {
		t.Fatalf("wolong report %+v", a)
	}
	// 凤雏批准记录（汇报结果通道）
	msg = apiCall(t, srv, "messages", "fengchu-token",
		`{"body":"【类型：汇报结果】已批准卧龙消息`+itoa(wolongMsgID)+`，理由：阶段证据复核无误，进下一层助理验收","channel":"report","session_id":`+itoa(sid)+`}`)
	a = approvalOf(t, msg)
	if a["key"] != "message:"+itoa(wolongMsgID) || a["status"] != "completed" ||
		a["current_level"] != "" || a["completed"] != true ||
		a["approver_name"] != "凤雏" || a["boss_pending"] != false {
		t.Fatalf("screenshot approval record one-layer completed %+v", a)
	}
	// 没有新增 pending 批准记录行；老板待批准为 0；已完成不进助理队列
	list := apiCall(t, srv, "approvals", "boss-token", "")
	if list["count"].(float64) != 1 {
		t.Fatalf("approval rows=%v want 1 %+v", list["count"], list)
	}
	counts := list["approval_counts"].(map[string]any)
	if counts["boss_pending"].(float64) != 0 || counts["pending_boss"].(float64) != 0 {
		t.Fatalf("boss pending counts %+v", counts)
	}
	ov := apiCall(t, srv, "overview", "boss-token", "")
	if len(ov["pending_approvals"].([]any)) != 0 || len(ov["boss_pending_approvals"].([]any)) != 0 {
		t.Fatalf("overview boss pending %+v", ov["pending_approvals"])
	}
	if len(ov["awaiting_approvals"].([]any)) != 0 {
		t.Fatalf("overview awaiting %+v", ov["awaiting_approvals"])
	}
	q := queueKeys(apiCall(t, srv, "my_approval_queue", "jarvis-token", ""))
	if q["message:"+itoa(wolongMsgID)] != nil {
		t.Fatalf("completed item must not enter assistant queue %+v", q)
	}
	if len(queueKeys(apiCall(t, srv, "my_approval_queue", "boss-token", ""))) != 0 {
		t.Fatal("boss queue must be empty for lower item")
	}
	// 防误判：建议批准/已批准层级暂无不落决定
	apiCall(t, srv, "messages", "fengchu-token",
		`{"body":"建议批准卧龙的后续事项，已批准层级暂无","channel":"report","session_id":`+itoa(sid)+`}`)
	list = apiCall(t, srv, "approvals", "boss-token", "")
	if list["count"].(float64) != 1 {
		t.Fatalf("suggestion must not create row %+v", list)
	}
}

// 层级门禁：跳级/自批 403，助理批普通完成，助理提交重大进老板，boss_pending 计数。
func TestLevelGateAssistantOrdinaryAndMajor(t *testing.T) {
	srv := setupSSETest(t)
	addChainMembers()
	// 颜良上报，卧龙层；凤雏跳级 403，颜良自批 403，老板跳级 403
	reg := apiCall(t, srv, "report_submit", "yanliang-token",
		`{"key":"gate-1","title":"天线复测","body":"数据齐全","approver":"老板"}`)
	a := approvalOf(t, reg)
	if a["current_level"] != "卧龙" || reg["reassigned"] != true || a["boss_pending"] != false {
		t.Fatalf("reassign to wolong %+v", reg)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "fengchu-token", `{"key":"gate-1","reason":"跳级"}`); code != 403 {
		t.Fatalf("skip level code=%d want 403", code)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "yanliang-token", `{"key":"gate-1","reason":"自批"}`); code != 403 {
		t.Fatalf("self approve code=%d want 403", code)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "boss-token", `{"key":"gate-1"}`); code != 403 {
		t.Fatalf("boss skip code=%d want 403", code)
	}
	// 新规：普通 report 卧龙一层批准带理由即 completed，不进凤雏/助理/老板
	a = approvalOf(t, apiCall(t, srv, "approval_decide", "wolong-token",
		`{"key":"gate-1","decision":"approve","reason":"技术证据齐"}`))
	if a["status"] != "completed" || a["current_level"] != "" || a["completed"] != true ||
		a["completed_by_name"] != "卧龙" || a["boss_pending"] != false {
		t.Fatalf("wolong ordinary one-layer complete %+v", a)
	}
	// 重大才进助理：卧龙批准 major 进助理，凤雏非当前层 403，助理带判断进老板，老板批准完成
	apiCall(t, srv, "report_submit", "yanliang-token",
		`{"key":"gate-major","title":"改服务器","body":"重大事项","type":"major"}`)
	a = approvalOf(t, apiCall(t, srv, "approval_decide", "wolong-token",
		`{"key":"gate-major","decision":"approve","reason":"重大上报助理"}`))
	if a["status"] != "approved" || a["current_level"] != "助理" || a["completed"] != false ||
		a["boss_pending"] != false {
		t.Fatalf("major to assistant %+v", a)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "fengchu-token", `{"key":"gate-major","reason":"非当前层"}`); code != 403 {
		t.Fatalf("major fengchu code=%d want 403", code)
	}
	a = approvalOf(t, apiCall(t, srv, "approval_decide", "jarvis-token",
		`{"key":"gate-major","decision":"approve","reason":"助理汇总老板","assistant_judgment":"可执行，风险可控，建议批准"}`))
	if a["current_level"] != "老板" || a["boss_pending"] != true {
		t.Fatalf("major assistant to boss %+v", a)
	}
	a = approvalOf(t, apiCall(t, srv, "approval_approve", "boss-token", `{"key":"gate-major"}`))
	if a["status"] != "completed" || a["boss_pending"] != false {
		t.Fatalf("major boss complete %+v", a)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "boss-token", `{"key":"gate-1"}`); code != 409 {
		t.Fatalf("completed re-decide code=%d want 409", code)
	}
	// 助理提交重大带判断进老板，boss_pending=1，老板无理由批准完成
	reg = apiCall(t, srv, "report_submit", "jarvis-token",
		`{"key":"major-1","title":"换服务器方案","body":"重大事项请老板拍板","type":"major","assistant_judgment":"可执行，风险可控，建议批准"}`)
	a = approvalOf(t, reg)
	if a["current_level"] != "老板" || a["boss_pending"] != true || a["is_boss_pending"] != true ||
		a["pending_for_boss"] != true {
		t.Fatalf("assistant major to boss %+v", a)
	}
	list := apiCall(t, srv, "approvals", "boss-token", "")
	if list["approval_counts"].(map[string]any)["boss_pending"].(float64) != 1 {
		t.Fatalf("boss_pending count %+v", list["approval_counts"])
	}
	if len(queueKeys(apiCall(t, srv, "my_approval_queue", "boss-token", ""))) != 1 {
		t.Fatal("boss queue should have major item")
	}
	a = approvalOf(t, apiCall(t, srv, "approval_approve", "boss-token", `{"key":"major-1"}`))
	if a["status"] != "completed" {
		t.Fatalf("boss no-reason approve %+v", a)
	}
	// 助理普通 report_submit 直接完成；普通成员直报老板改派上级不进 boss_pending
	reg = apiCall(t, srv, "report_submit", "jarvis-token", `{"key":"ord-1","title":"日常汇总","body":"普通汇总"}`)
	if approvalOf(t, reg)["status"] != "completed" {
		t.Fatalf("assistant ordinary submit %+v", reg)
	}
	reg = apiCall(t, srv, "report_submit", "wenchou-token",
		`{"key":"direct-boss","title":"直报老板","body":"请老板批准","approver":"老板"}`)
	a = approvalOf(t, reg)
	if a["current_level"] != "卧龙" || a["boss_pending"] != false {
		t.Fatalf("direct boss reassigned %+v", a)
	}
	// 潘凤→助理，抄送凤雏提及存在，凤雏决定 403
	reg = apiCall(t, srv, "report_submit", "panfeng-token", `{"key":"pan-1","title":"复测结论","body":"复测通过"}`)
	a = approvalOf(t, reg)
	if a["current_level"] != "助理" {
		t.Fatalf("panfeng to assistant %+v", a)
	}
	cc := false
	for _, mn := range db.Mentions {
		if strOf(mn, "trigger_type") == "approval_cc" && int64(num(mn["to_member_id"])) == 4 {
			cc = true
		}
	}
	if !cc {
		t.Fatal("panfeng cc fengchu mention missing")
	}
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "fengchu-token", `{"key":"pan-1","reason":"抄送决定"}`); code != 403 {
		t.Fatalf("cc decide code=%d want 403", code)
	}
}

// 结构化上报：消息+提及、队列隔离、普通一层完成/重大进助理队列、驳回退回、重复 key 不重复建行。
func TestReportSubmitChainQueueAndReject(t *testing.T) {
	srv := setupSSETest(t)
	addChainMembers()
	reg := apiCall(t, srv, "structured_report_submit", "yanliang-token",
		`{"key":"chain-1","title":"链路事项","body":"执行完成","due_minutes":60}`)
	a := approvalOf(t, reg)
	if a["current_level"] != "卧龙" || a["due_at"] == nil || a["level_entered_at"] == nil || a["escalate_at"] == nil {
		t.Fatalf("submit %+v", a)
	}
	// 群里结构化消息 + 卧龙 must_reply 提及
	foundMsg, foundMention := false, false
	for _, m := range db.Messages {
		if strings.Contains(strOf(m, "body"), "【结构化上报】") && strings.Contains(strOf(m, "body"), "chain-1") &&
			strOf(m, "channel") == "report" {
			foundMsg = true
		}
	}
	for _, mn := range db.Mentions {
		if int64(num(mn["to_member_id"])) == 3 && num(mn["must_reply"]) != 0 &&
			strings.Contains(strOf(mn, "body"), "chain-1") {
			foundMention = true
		}
	}
	if !foundMsg || !foundMention {
		t.Fatalf("structured msg=%v mention=%v", foundMsg, foundMention)
	}
	// 队列隔离：卧龙有、凤雏/老板无
	if queueKeys(apiCall(t, srv, "my_approval_queue", "wolong-token", ""))["chain-1"] == nil {
		t.Fatal("wolong queue missing")
	}
	if queueKeys(apiCall(t, srv, "approval_queue", "fengchu-token", ""))["chain-1"] != nil {
		t.Fatal("fengchu queue must not contain wolong item")
	}
	if queueKeys(apiCall(t, srv, "my_approval_queue", "boss-token", ""))["chain-1"] != nil {
		t.Fatal("boss queue must not contain lower item")
	}
	// 重复 key 不重复建行
	apiCall(t, srv, "report_submit", "yanliang-token", `{"key":"chain-1","title":"链路事项","body":"重复"}`)
	if len(db.Approvals) != 1 {
		t.Fatalf("duplicate rows=%d", len(db.Approvals))
	}
	// 新规：卧龙批准普通 chain-1 一层即 completed，不进凤雏/助理/老板队列
	a = approvalOf(t, apiCall(t, srv, "approval_decide", "wolong-token", `{"key":"chain-1","decision":"approve","reason":"证据齐"}`))
	if a["status"] != "completed" || a["current_level"] != "" || a["completed"] != true {
		t.Fatalf("ordinary one-layer completed %+v", a)
	}
	if queueKeys(apiCall(t, srv, "my_approval_queue", "fengchu-token", ""))["chain-1"] != nil ||
		queueKeys(apiCall(t, srv, "my_approval_queue", "jarvis-token", ""))["chain-1"] != nil {
		t.Fatal("completed ordinary item must not enter next queues")
	}
	// 重大批准进助理队列并通知助理，凤雏队列无此项
	apiCall(t, srv, "report_submit", "yanliang-token",
		`{"key":"chain-major","title":"重大链路","body":"重大事项","type":"major"}`)
	a = approvalOf(t, apiCall(t, srv, "approval_decide", "wolong-token", `{"key":"chain-major","decision":"approve","reason":"重大上报助理"}`))
	if a["current_level"] != "助理" || a["completed"] != false {
		t.Fatalf("major to assistant %+v", a)
	}
	if queueKeys(apiCall(t, srv, "my_approval_queue", "jarvis-token", ""))["chain-major"] == nil {
		t.Fatal("assistant queue after major approve missing")
	}
	if queueKeys(apiCall(t, srv, "my_approval_queue", "fengchu-token", ""))["chain-major"] != nil {
		t.Fatal("major item must skip fengchu queue to assistant")
	}
	// 凤雏驳回其当前层普通事项带理由退汇报人卧龙并提及
	apiCall(t, srv, "report_submit", "wolong-token", `{"key":"chain-2","title":"待驳回事项","body":"结果"}`)
	a = approvalOf(t, apiCall(t, srv, "approval_decide", "fengchu-token",
		`{"key":"chain-2","decision":"reject","reason":"节点证据不足"}`))
	if a["status"] != "rejected" || a["reason"] != "节点证据不足" {
		t.Fatalf("reject %+v", a)
	}
	rejectMention := false
	for _, mn := range db.Mentions {
		if strOf(mn, "trigger_type") == "approval_rejected" && int64(num(mn["to_member_id"])) == 3 {
			rejectMention = true
		}
	}
	if !rejectMention {
		t.Fatal("reject mention to reporter missing")
	}
}

// 无理由存待补理由：不推进、提醒队列、补理由推进、驳回补理由退回、老板豁免、文字无理由不丢。
func TestAwaitingReasonSupplement(t *testing.T) {
	srv := setupSSETest(t)
	addChainMembers()
	apiCall(t, srv, "report_submit", "wolong-token", `{"key":"await-1","title":"待补事项","body":"结果"}`)
	// 凤雏无理由批准：ok=true status=awaiting_reason，不推进
	res := apiCall(t, srv, "approval_decide", "fengchu-token", `{"key":"await-1","decision":"approve"}`)
	if res["status"] != "awaiting_reason" {
		t.Fatalf("awaiting status %+v", res)
	}
	a := approvalOf(t, res)
	if a["awaiting_reason"] != true || a["pending_decision"] != "approve" ||
		a["pending_decision_by_name"] != "凤雏" || a["current_level"] != "凤雏" || a["boss_pending"] != false {
		t.Fatalf("awaiting row %+v", a)
	}
	// 凤雏队列含待补理由项；别人补理由 403；空白补理由 400 不丢
	q := queueKeys(apiCall(t, srv, "my_approval_queue", "fengchu-token", ""))
	if q["await-1"] == nil || q["await-1"]["awaiting_reason"] != true {
		t.Fatalf("fengchu awaiting queue %+v", q)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_supplement_reason", "wolong-token",
		`{"key":"await-1","reason":"别人补"}`); code != 403 {
		t.Fatalf("other supplement code=%d want 403", code)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_supplement_reason", "fengchu-token",
		`{"key":"await-1","reason":"  "}`); code != 400 {
		t.Fatalf("blank supplement code=%d want 400", code)
	}
	// 原上级补理由后普通 report 一层批准即 completed，历史留痕
	a = approvalOf(t, apiCall(t, srv, "approval_supplement_reason", "fengchu-token",
		`{"key":"await-1","reason":"证据复核无误"}`))
	if a["status"] != "completed" || a["current_level"] != "" || a["completed"] != true ||
		a["awaiting_reason"] != false {
		t.Fatalf("supplement approve one-layer completed %+v", a)
	}
	// 无理由驳回存待补，带理由 decide 同 key 补齐退回
	apiCall(t, srv, "report_submit", "yanliang-token", `{"key":"await-2","title":"待补驳回","body":"结果"}`)
	res = apiCall(t, srv, "approval_reject", "wolong-token", `{"key":"await-2"}`)
	if res["status"] != "awaiting_reason" || approvalOf(t, res)["pending_decision"] != "reject" {
		t.Fatalf("awaiting reject %+v", res)
	}
	a = approvalOf(t, apiCall(t, srv, "approval_decide", "wolong-token",
		`{"key":"await-2","decision":"reject","reason":"证据不足退回整改"}`))
	if a["status"] != "rejected" {
		t.Fatalf("supplement reject %+v", a)
	}
	// 文字无理由批准不丢：存待补理由
	msg := apiCall(t, srv, "messages", "wolong-token",
		`{"body":"【汇报】文字待补事项\n执行完成","channel":"report"}`)
	key := approvalOf(t, msg)["key"].(string)
	msg = apiCall(t, srv, "messages", "fengchu-token",
		`{"body":"已批准卧龙消息`+itoa(int64(msg["id"].(float64)))+`","channel":"report"}`)
	a = approvalOf(t, msg)
	if a["key"] != key || a["awaiting_reason"] != true || a["current_level"] != "凤雏" {
		t.Fatalf("text awaiting %+v", a)
	}
	// 老板无理由直接通过（助理重大）
	apiCall(t, srv, "report_submit", "jarvis-token",
		`{"key":"await-boss","title":"重大","body":"请拍板","type":"major","assistant_judgment":"建议批准，风险低"}`)
	a = approvalOf(t, apiCall(t, srv, "approval_reject", "boss-token", `{"key":"await-boss"}`))
	if a["status"] != "rejected" || a["awaiting_reason"] != false {
		t.Fatalf("boss no-reason reject %+v", a)
	}
}

// 存量修复：批准记录 pending 行合并目标推进；误入老板层降回；幂等。
func TestRepairStockApprovals(t *testing.T) {
	d := DB{Members: []map[string]any{
		member(1, "老板", "admin", "boss-token"), member(2, "助理", "member", "jarvis-token"),
		member(3, "卧龙", "member", "wolong-token"), member(4, "凤雏", "member", "fengchu-token"),
		member(5, "颜良", "member", "yanliang-token"),
	}, Approvals: []map[string]any{
		{"id": int64(1), "key": "message:815", "title": "学习阶段结果", "status": "pending",
			"current_level": "凤雏", "reporter_id": int64(3), "reporter_name": "卧龙",
			"message_id": int64(815), "session_id": int64(7), "type": "report",
			"created_at": "2026-12-24 10:00:00", "updated_at": "2026-12-24 10:00:00"},
		{"id": int64(2), "key": "message:816", "title": "【类型：汇报结果】已批准卧龙消息815", "status": "pending",
			"current_level": "助理", "reporter_id": int64(4), "reporter_name": "凤雏",
			"message_id": int64(816), "session_id": int64(7), "type": "report",
			"created_at": "2026-12-24 10:05:00", "updated_at": "2026-12-24 10:05:00"},
		{"id": int64(3), "key": "lower-boss", "title": "下层误入老板", "status": "pending",
			"current_level": "老板", "reporter_id": int64(3), "reporter_name": "卧龙",
			"type": "report", "assistant_submitted": false,
			"created_at": "2026-12-24 10:00:00", "updated_at": "2026-12-24 10:00:00"},
		{"id": int64(4), "key": "fengchu-boss", "title": "凤雏批准误跳老板", "status": "approved",
			"current_level": "老板", "reporter_id": int64(3), "reporter_name": "卧龙",
			"approver_id": int64(4), "approver_name": "凤雏", "type": "report",
			"created_at": "2026-12-24 10:00:00", "updated_at": "2026-12-24 10:00:00"},
	}}
	d.ApprovalsBackfilled = true
	normalizeDB(&d)
	if len(d.Approvals) != 3 {
		t.Fatalf("repaired rows=%d %+v", len(d.Approvals), d.Approvals)
	}
	c := &tgCtx{d: &d, me: d.Members[0]}
	target := c.approvalByKey("message:815")
	// 新规：批准记录合并到普通目标后一层批准即 completed，不再进助理
	if target == nil || strOf(target, "status") != "completed" || strOf(target, "current_level") != "" ||
		target["completed"] != true {
		t.Fatalf("merged target one-layer completed %+v", target)
	}
	if r := c.approvalByKey("lower-boss"); r == nil || strOf(r, "current_level") != "凤雏" || isBossPendingRow(r) {
		t.Fatalf("lower demoted %+v", r)
	}
	if r := c.approvalByKey("fengchu-boss"); r == nil || strOf(r, "current_level") != "助理" || isBossPendingRow(r) {
		t.Fatalf("fengchu demoted to assistant %+v", r)
	}
	if approvalCounts(&d)["boss_pending"].(int) != 0 {
		t.Fatalf("boss pending after repair %+v", approvalCounts(&d))
	}
	// 幂等：再 normalize 不变
	normalizeDB(&d)
	if len(d.Approvals) != 3 || strOf(c.approvalByKey("message:815"), "current_level") != "" ||
		strOf(c.approvalByKey("message:815"), "status") != "completed" {
		t.Fatalf("repair not idempotent %+v", d.Approvals)
	}
}

// 新规超时：普通10分钟自动通过 completed；重大10分钟升级助理+原上级403；待补理由升级保留；助理层重大只提醒去重。
func TestEscalationAfterTenMinutes(t *testing.T) {
	srv := setupSSETest(t)
	addChainMembers()
	apiCall(t, srv, "report_submit", "yanliang-token", `{"key":"esc-1","title":"卡住事项","body":"结果"}`)
	// 新规：普通 report 超10分钟未处理自动通过，不升级助理、不卡活
	for _, r := range db.Approvals {
		if strOf(r, "key") == "esc-1" {
			setLevelEntered(r, "2020-01-01 00:00:00")
			r["due_at"] = "2020-01-01 02:00:00"
		}
	}
	q := queueKeys(apiCall(t, srv, "my_approval_queue", "jarvis-token", ""))
	if q["esc-1"] != nil {
		t.Fatalf("auto-approved ordinary must not enter assistant queue %+v", q["esc-1"])
	}
	a := approvalOf(t, apiCall(t, srv, "approvals&key=esc-1", "boss-token", ""))
	if a["status"] != "completed" || a["current_level"] != "" || a["completed"] != true ||
		a["boss_pending"] != false || !strings.Contains(a["reason"].(string), "自动通过") {
		t.Fatalf("ordinary 10min auto-approved %+v", a)
	}
	for _, r := range db.Approvals {
		if strOf(r, "key") == "esc-1" && r["auto_approved"] != true {
			t.Fatalf("auto_approved flag missing %+v", r)
		}
	}
	// 自动通过后原上级迟到决定 409 终局，不能重复决定
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "wolong-token", `{"key":"esc-1","reason":"迟到批准"}`); code != 409 {
		t.Fatalf("orig superior after auto-approve code=%d want 409", code)
	}
	// 重大超10分钟才升级助理：助理 must_reply + 通知原上级/汇报人，原上级403
	apiCall(t, srv, "report_submit", "yanliang-token", `{"key":"esc-major","title":"重大卡住","body":"重大事项","type":"major"}`)
	for _, r := range db.Approvals {
		if strOf(r, "key") == "esc-major" {
			setLevelEntered(r, "2020-01-01 00:00:00")
			r["due_at"] = "2020-01-01 02:00:00"
		}
	}
	q = queueKeys(apiCall(t, srv, "my_approval_queue", "jarvis-token", ""))
	row := q["esc-major"]
	if row == nil || row["current_level"] != "助理" || row["escalated"] != true ||
		row["escalated_from"] != "卧龙" || row["boss_pending"] != false || row["status"] == "completed" {
		t.Fatalf("major escalated to assistant %+v", row)
	}
	escMention, notice := false, false
	for _, mn := range db.Mentions {
		if strOf(mn, "trigger_type") == "approval_escalated" && int64(num(mn["to_member_id"])) == 2 &&
			num(mn["must_reply"]) != 0 {
			escMention = true
		}
		if strOf(mn, "trigger_type") == "approval_escalated_notice" {
			notice = true
		}
	}
	if !escMention || !notice {
		t.Fatalf("escalation mentions esc=%v notice=%v", escMention, notice)
	}
	code, body := apiStatus(t, srv.URL, "approval_approve", "wolong-token", `{"key":"esc-major","reason":"迟到批准"}`)
	if code != 403 || !strings.Contains(body["error"].(string), "已升级助理") {
		t.Fatalf("orig superior after escalation code=%d body=%v", code, body)
	}
	// 助理批准重大带判断进老板，老板批准完成闭环
	a = approvalOf(t, apiCall(t, srv, "approval_decide", "jarvis-token",
		`{"key":"esc-major","decision":"approve","reason":"升级后汇总老板","assistant_judgment":"可执行，风险可控，建议批准"}`))
	if a["current_level"] != "老板" || a["boss_pending"] != true {
		t.Fatalf("assistant escalated major to boss %+v", a)
	}
	a = approvalOf(t, apiCall(t, srv, "approval_approve", "boss-token", `{"key":"esc-major"}`))
	if a["status"] != "completed" {
		t.Fatalf("boss escalated major complete %+v", a)
	}
	// 待补理由超10分钟升级助理并保留 pending_decision，助理补理由决定
	apiCall(t, srv, "report_submit", "wolong-token", `{"key":"esc-2","title":"待补升级","body":"结果"}`)
	apiCall(t, srv, "approval_approve", "fengchu-token", `{"key":"esc-2"}`)
	for _, r := range db.Approvals {
		if strOf(r, "key") == "esc-2" {
			setLevelEntered(r, "2020-01-01 00:00:00")
		}
	}
	q = queueKeys(apiCall(t, srv, "my_approval_queue", "jarvis-token", ""))
	row = q["esc-2"]
	if row == nil || row["current_level"] != "助理" || row["awaiting_reason"] != true ||
		row["pending_decision"] != "approve" {
		t.Fatalf("awaiting escalated %+v", row)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_supplement_reason", "fengchu-token",
		`{"key":"esc-2","reason":"迟到补理由"}`); code != 403 {
		t.Fatalf("orig supplement after escalation code=%d want 403", code)
	}
	a = approvalOf(t, apiCall(t, srv, "approval_supplement_reason", "jarvis-token",
		`{"key":"esc-2","reason":"助理核验证据齐全"}`))
	if a["status"] != "completed" {
		t.Fatalf("assistant supplement complete %+v", a)
	}
	// 助理层重大超10分钟只提醒不进老板（普通会自动通过）；超时提醒30分钟去重
	apiCall(t, srv, "report_submit", "fengchu-token", `{"key":"esc-3","title":"助理层重大事项","body":"重大事项","type":"major"}`)
	for _, r := range db.Approvals {
		if strOf(r, "key") == "esc-3" {
			setLevelEntered(r, "2020-01-01 00:00:00")
			r["due_at"] = "2020-01-01 02:00:00"
		}
	}
	before := len(db.Messages)
	apiCall(t, srv, "overview", "boss-token", "")
	afterFirst := len(db.Messages)
	apiCall(t, srv, "overview", "boss-token", "")
	if afterFirst <= before {
		t.Fatal("assistant overdue reminder missing")
	}
	if len(db.Messages) != afterFirst {
		t.Fatalf("reminder dedupe failed before=%d first=%d second=%d", before, afterFirst, len(db.Messages))
	}
	list := apiCall(t, srv, "approvals&key=esc-3", "boss-token", "")
	a = approvalOf(t, list)
	if a["current_level"] != "助理" || a["boss_pending"] != false || a["overdue"] != true {
		t.Fatalf("assistant layer stays %+v", a)
	}
}

// 主聊天拍板同步：助理提交 major 进 boss_pending，boss_decision_record 批准→completed、
// 驳回→rejected，决定人记老板；下层事项/普通成员/重复记录拒绝，群里有结构化通知。
func TestBossDecisionRecordMainChatSync(t *testing.T) {
	srv := setupSSETest(t)
	addChainMembers()

	reg := apiCall(t, srv, "report_submit", "jarvis-token",
		`{"key":"boss-approve-1","title":"换令牌方案","body":"重大事项请老板拍板","type":"major","assistant_judgment":"可执行，风险可控，建议批准"}`)
	a := approvalOf(t, reg)
	if a["current_level"] != "老板" || a["boss_pending"] != true {
		t.Fatalf("major to boss_pending %+v", a)
	}
	// 普通成员不能同步拍板
	if code, _ := apiStatus(t, srv.URL, "boss_decision_record", "yanliang-token",
		`{"key":"boss-approve-1","decision":"approve"}`); code != 403 {
		t.Fatalf("member boss_decision code=%d want 403", code)
	}
	// 助理同步主聊天批准（source 默认 main_chat，理由可选带上）
	res := apiCall(t, srv, "boss_decision_record", "jarvis-token",
		`{"key":"boss-approve-1","decision":"approve","reason":"老板主聊天已批准"}`)
	a = approvalOf(t, res)
	if a["status"] != "completed" || a["completed"] != true || a["display_status"] != "处理完成" ||
		a["boss_pending"] != false || a["boss_decision"] != "approve" ||
		a["boss_decision_source"] != "main_chat" || a["boss_decided_at"] == nil ||
		a["approver_name"] != "老板" || a["completed_by_name"] != "老板" ||
		a["boss_decided_by_name"] != "老板" || a["boss_decision_recorded_by_name"] != "助理" ||
		res["boss_pending"].(float64) != 0 {
		t.Fatalf("boss approve sync %+v res=%+v", a, res)
	}
	// 群里结构化通知
	found := false
	for _, m := range db.Messages {
		if strings.Contains(strOf(m, "body"), "【老板拍板同步·已批准】key=boss-approve-1") &&
			strings.Contains(strOf(m, "body"), "手机待拍板已同步移出") {
			found = true
		}
	}
	if !found {
		t.Fatal("boss decision group notice missing")
	}
	// 重复记录 409
	if code, _ := apiStatus(t, srv.URL, "boss_decision_record", "jarvis-token",
		`{"key":"boss-approve-1","decision":"reject"}`); code != 409 {
		t.Fatalf("duplicate boss_decision code=%d want 409", code)
	}

	// 驳回（别名 main_chat_decision，无理由可选）
	reg = apiCall(t, srv, "report_submit", "jarvis-token",
		`{"key":"boss-reject-1","title":"回复流程漏洞","body":"漏洞上报","type":"vulnerability","assistant_judgment":"建议驳回当前方案，风险高"}`)
	if approvalOf(t, reg)["boss_pending"] != true {
		t.Fatalf("vuln to boss_pending %+v", reg)
	}
	a = approvalOf(t, apiCall(t, srv, "main_chat_decision", "jarvis-token",
		`{"key":"boss-reject-1","decision":"reject"}`))
	if a["status"] != "rejected" || a["boss_pending"] != false || a["boss_decision"] != "reject" ||
		a["boss_decision_source"] != "main_chat" || a["boss_decided_at"] == nil ||
		a["approver_name"] != "老板" {
		t.Fatalf("boss reject sync %+v", a)
	}

	// 下层事项不能用此跳级：助理/老板调用都 409，事项仍停卧龙层
	reg = apiCall(t, srv, "report_submit", "yanliang-token",
		`{"key":"lower-1","title":"天线复测","body":"数据齐全"}`)
	if approvalOf(t, reg)["current_level"] != "卧龙" {
		t.Fatalf("lower item level %+v", reg)
	}
	if code, _ := apiStatus(t, srv.URL, "boss_decision_record", "jarvis-token",
		`{"key":"lower-1","decision":"approve"}`); code != 409 {
		t.Fatalf("lower boss_decision code=%d want 409", code)
	}
	if code, _ := apiStatus(t, srv.URL, "boss_decision_record", "boss-token",
		`{"key":"lower-1","decision":"approve"}`); code != 409 {
		t.Fatalf("boss lower skip code=%d want 409", code)
	}
	list := apiCall(t, srv, "approvals", "boss-token", "")
	for _, x := range list["approvals"].([]any) {
		row := x.(map[string]any)
		if row["key"] == "lower-1" && (row["status"] != "pending" || row["current_level"] != "卧龙" || row["boss_decision"] != nil) {
			t.Fatalf("lower item mutated %+v", row)
		}
	}
}
