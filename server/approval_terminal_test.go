package main

import (
	"strings"
	"testing"
)

// approval118 死锁回归：助理自报重大事项老板已批准终局后，又被超时升级回助理，
// 助理不能自批卡死。终局后模拟超10分钟扫描：不升级、队列无该项、自批死锁不出现；
// 存量已终局但仍 pending/awaiting/escalated 的记录扫描时纠正为终局。
func TestBossApprovedTerminalNeverEscalatesBackToAssistant(t *testing.T) {
	srv := setupSSETest(t)
	addChainMembers()

	// 助理自报重大事项进老板待拍板，老板批准后直接终局
	reg := apiCall(t, srv, "report_submit", "jarvis-token",
		`{"key":"approval-118","title":"助理自报重大事项","body":"请老板拍板","type":"major","assistant_judgment":"可执行，风险可控，建议批准"}`)
	a := approvalOf(t, reg)
	if a["current_level"] != "老板" || a["boss_pending"] != true {
		t.Fatalf("assistant major to boss %+v", a)
	}
	a = approvalOf(t, apiCall(t, srv, "boss_decision_record", "jarvis-token",
		`{"key":"approval-118","decision":"approve","reason":"老板已批准"}`))
	if a["status"] != "completed" || a["current_level"] != "" || a["awaiting_level"] != "" ||
		a["boss_pending"] != false || a["awaiting_approval"] != false || a["awaiting_reason"] != false ||
		a["escalated"] != false || a["boss_decision"] != "approve" {
		t.Fatalf("boss approve must be terminal %+v", a)
	}

	// 模拟存量坏记录：boss_decision 已记录，但 status 被写回 pending、current 停凤雏、
	// awaiting_reason 挂助理、进入当前层已超10分钟（旧逻辑会超时升级回助理自批死锁）
	var row map[string]any
	for _, r := range db.Approvals {
		if strOf(r, "key") == "approval-118" {
			row = r
		}
	}
	if row == nil {
		t.Fatal("approval-118 row missing")
	}
	row["status"] = "pending"
	row["current_level"] = "凤雏"
	row["next_level"] = "助理"
	row["awaiting_reason"] = true
	row["pending_decision"] = "approve"
	row["pending_decision_by_id"] = int64(2)
	row["pending_decision_by_name"] = "助理"
	row["completed"] = false
	setLevelEntered(row, "2020-01-01 00:00:00") // escalate_at = +10分钟，早已超时
	row["due_at"] = "2020-01-01 02:00:00"

	// 纠正前谓词就必须认终局：不算未决/待补理由/老板待拍板/超时，行透出 awaiting 清零
	if approvalTerminalKind(row) != "completed" || isAwaitingDecision(row) ||
		effectiveAwaitingReason(row) || isBossPendingRow(row) || approvalOverdue(row) ||
		approvalEscalateAt(row) != "" || approvalDueAt(row) != "" {
		t.Fatalf("terminal predicates row=%+v", row)
	}
	er := approvalRow(row)
	if er["status"] != "completed" || er["current_level"] != "" || er["awaiting_level"] != "" ||
		er["awaiting_approval"] != false || er["awaiting_reason"] != false ||
		er["boss_pending"] != false || er["escalated"] != false || er["pending_decision"] != nil {
		t.Fatalf("terminal row exposure %+v", er)
	}

	// 超10分钟扫描（请求时检查）：不升级回助理，助理/凤雏/老板队列都无该项
	for _, token := range []string{"jarvis-token", "fengchu-token", "boss-token"} {
		q := queueKeys(apiCall(t, srv, "my_approval_queue", token, ""))
		if q["approval-118"] != nil {
			t.Fatalf("terminal item in %s queue %+v", token, q["approval-118"])
		}
	}
	// 扫描已把存量坏记录纠正为终局
	if strOf(row, "status") != "completed" || strOf(row, "current_level") != "" ||
		boolOf(row["awaiting_reason"]) || boolOf(row["escalated"]) ||
		strOf(row, "pending_decision") != "" || strOf(row, "escalate_at") != "" {
		t.Fatalf("scan must finalize legacy row %+v", row)
	}
	// 无超时升级/超时提醒消息
	for _, m := range db.Messages {
		body := strOf(m, "body")
		if strings.Contains(body, "approval-118") &&
			(strings.Contains(body, "超时升级") || strings.Contains(body, "超时提醒") ||
				strings.Contains(body, "助理待处理提醒")) {
			t.Fatalf("terminal item escalated/reminded: %s", body)
		}
	}
	// 计数：boss_pending/awaiting/awaiting_reason/pending 全零，completed 计 1
	list := apiCall(t, srv, "approvals&key=approval-118", "boss-token", "")
	counts := list["approval_counts"].(map[string]any)
	if counts["boss_pending"].(float64) != 0 || counts["awaiting"].(float64) != 0 ||
		counts["awaiting_reason"].(float64) != 0 || counts["pending"].(float64) != 0 ||
		counts["completed"].(float64) != 1 || counts["processed"].(float64) != 1 {
		t.Fatalf("terminal counts %+v", counts)
	}
	// 助理再点批准：409 终局已处理完，不是 403 不能自批死锁
	code, body := apiStatus(t, srv.URL, "approval_approve", "jarvis-token",
		`{"key":"approval-118","reason":"再批一次"}`)
	if code != 409 || !strings.Contains(body["error"].(string), "终局") {
		t.Fatalf("assistant re-approve terminal code=%d body=%v want 409 终局", code, body)
	}
	// 再扫一遍幂等：仍终局、队列仍无、仍无升级消息
	q := queueKeys(apiCall(t, srv, "my_approval_queue", "jarvis-token", ""))
	if q["approval-118"] != nil || strOf(row, "status") != "completed" ||
		strOf(row, "current_level") != "" {
		t.Fatalf("second scan not idempotent queue=%+v row=%+v", q, row)
	}
}

// normalize 存量清理：completed/rejected/老板已决定/boss_decision 已记录但仍
// pending/awaiting/escalated 的记录纠正为终局；同 key 终局副本优先于 pending 副本；
// 整改重报（resubmit 在老板决定之后）不误判终局。
func TestNormalizeFinalizesLegacyTerminalApprovals(t *testing.T) {
	d := DB{Members: []map[string]any{
		member(1, "老板", "admin", "boss-token"), member(2, "助理", "member", "jarvis-token"),
		member(3, "卧龙", "member", "wolong-token"), member(4, "凤雏", "member", "fengchu-token"),
	}, Approvals: []map[string]any{
		// boss_decision=reject 已记录但 pending+awaiting+escalated 回助理
		{"id": int64(1), "key": "legacy-boss-reject", "title": "老板已驳回", "status": "pending",
			"current_level": "助理", "next_level": "老板", "reporter_id": int64(2), "reporter_name": "助理",
			"type": "major", "assistant_submitted": true, "assistant_judgment": "建议批准",
			"boss_decision": "reject", "boss_decided_at": "2026-12-24 10:00:00",
			"awaiting_reason": true, "pending_decision": "approve", "pending_decision_by_id": int64(2),
			"escalated": true, "escalated_from": "凤雏",
			"created_at": "2026-12-24 09:00:00", "updated_at": "2026-12-24 10:00:00"},
		// 老板已批准（approver=老板）但 status=approved 停凤雏层
		{"id": int64(2), "key": "legacy-boss-approve", "title": "老板已批准", "status": "approved",
			"current_level": "凤雏", "next_level": "助理", "reporter_id": int64(2), "reporter_name": "助理",
			"approver_id": int64(1), "approver_name": "老板", "decision_status": "approved",
			"type": "major", "assistant_submitted": true, "assistant_judgment": "建议批准",
			"created_at": "2026-12-24 09:00:00", "updated_at": "2026-12-24 10:00:00"},
		// completed 但仍挂助理层 awaiting
		{"id": int64(3), "key": "legacy-completed", "title": "已完成", "status": "completed",
			"current_level": "助理", "reporter_id": int64(3), "reporter_name": "卧龙", "type": "report",
			"awaiting_reason": true, "pending_decision": "approve",
			"created_at": "2026-12-24 09:00:00", "updated_at": "2026-12-24 10:00:00"},
		// rejected 但仍挂卧龙层 awaiting
		{"id": int64(4), "key": "legacy-rejected", "title": "已驳回", "status": "rejected",
			"current_level": "卧龙", "reporter_id": int64(3), "reporter_name": "卧龙", "type": "report",
			"awaiting_reason": true, "pending_decision": "reject",
			"created_at": "2026-12-24 09:00:00", "updated_at": "2026-12-24 10:00:00"},
		// 同 key 重复：pending 副本 updated_at 更新，终局副本较旧，终局优先不复活
		{"id": int64(5), "key": "dup-118", "title": "重复行终局", "status": "completed",
			"current_level": "", "reporter_id": int64(2), "reporter_name": "助理", "type": "major",
			"assistant_submitted": true, "assistant_judgment": "建议批准", "boss_decision": "approve",
			"created_at": "2026-12-24 09:00:00", "updated_at": "2026-12-24 10:00:00"},
		{"id": int64(6), "key": "dup-118", "title": "重复行 pending", "status": "pending",
			"current_level": "凤雏", "reporter_id": int64(2), "reporter_name": "助理", "type": "major",
			"assistant_submitted": true, "assistant_judgment": "建议批准",
			"created_at": "2026-12-24 09:00:00", "updated_at": "2026-12-24 11:00:00"},
		// 整改重报：老板决定在前、resubmit 在后，当前 pending 老板层是真待拍板
		{"id": int64(7), "key": "resubmitted-1", "title": "整改重报", "status": "pending",
			"current_level": "老板", "reporter_id": int64(2), "reporter_name": "助理", "type": "major",
			"assistant_submitted": true, "assistant_judgment": "整改后建议批准",
			"history": []any{
				map[string]any{"action": "boss_decision_record", "decision": "reject", "at": "2026-12-24 09:30:00"},
				map[string]any{"action": "resubmit", "from_status": "rejected", "at": "2026-12-24 10:30:00"},
			},
			"created_at": "2026-12-24 09:00:00", "updated_at": "2026-12-24 10:30:00"},
	}}
	d.ApprovalsBackfilled = true
	normalizeDB(&d)

	c := &tgCtx{d: &d, me: d.Members[1]} // 助理视角查队列
	want := map[string]string{
		"legacy-boss-reject": "rejected", "legacy-boss-approve": "completed",
		"legacy-completed": "completed", "legacy-rejected": "rejected", "dup-118": "completed",
	}
	for key, status := range want {
		r := c.approvalByKey(key)
		if r == nil || strOf(r, "status") != status || strOf(r, "current_level") != "" ||
			boolOf(r["awaiting_reason"]) || boolOf(r["escalated"]) || isAwaitingDecision(r) ||
			effectiveAwaitingReason(r) || isBossPendingRow(r) {
			t.Fatalf("legacy terminal %s want %s got %+v", key, status, r)
		}
	}
	// 同 key 只留终局一条
	n := 0
	for _, r := range d.Approvals {
		if strOf(r, "key") == "dup-118" {
			n++
		}
	}
	if n != 1 {
		t.Fatalf("dup-118 rows=%d want 1", n)
	}
	// 助理队列无任何终局项；整改重报仍是真 boss_pending 不误杀
	for _, q := range c.myApprovalQueue() {
		if want[strOf(q, "key")] != "" {
			t.Fatalf("terminal item in assistant queue %+v", q)
		}
	}
	if r := c.approvalByKey("resubmitted-1"); r == nil || strOf(r, "status") != "pending" ||
		!isBossPendingRow(r) {
		t.Fatalf("resubmitted must stay boss_pending %+v", r)
	}
	counts := approvalCounts(&d)
	if counts["boss_pending"].(int) != 1 || counts["awaiting"].(int) != 1 ||
		counts["awaiting_reason"].(int) != 0 || counts["completed"].(int) != 3 ||
		counts["rejected"].(int) != 2 || counts["pending"].(int) != 1 {
		t.Fatalf("normalize terminal counts %+v", counts)
	}
	// 幂等：再 normalize 状态不变
	normalizeDB(&d)
	for key, status := range want {
		if r := c.approvalByKey(key); r == nil || strOf(r, "status") != status ||
			strOf(r, "current_level") != "" {
			t.Fatalf("normalize not idempotent %s %+v", key, r)
		}
	}
}
