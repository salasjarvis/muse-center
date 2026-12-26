package main

import "testing"

// 审批160回归：助理带理由批准常规登记，文案含“不作为重大事项/不进老板待拍板”
// 不得误判 major 上报转老板+待补理由；助理层批准应 completed。
func TestApproval160AssistantApproveRoutineNotBoss(t *testing.T) {
	body := "【批准】key=message:1517 审批160，助理层批准。理由：九环口径登记已逐级审核，此为常规登记汇报，不作为重大事项进老板待拍板。"
	isDec, approve, explicit, _ := parseApprovalText(body)
	if !isDec || !approve || !explicit {
		t.Fatalf("parse decision=%v approve=%v explicit=%v", isDec, approve, explicit)
	}
	if extractDecisionReason(body) == "" {
		t.Fatal("reason empty")
	}
	// 存量误转行修复：major+assistant_submitted+老板+待补理由+无判断 -> completed
	d := &DB{Members: []map[string]any{
		{"id": int64(2), "name": "助理"}, {"id": int64(3), "name": "卧龙"},
	}}
	r := map[string]any{
		"id": int64(160), "key": "message:1517", "report_key": "message:1517",
		"status": "pending", "type": "major", "assistant_submitted": true,
		"current_level": "老板", "awaiting_reason": true, "pending_decision": "approve",
		"pending_decision_by_id": int64(2), "pending_decision_by_name": "助理",
		"reporter_id": int64(2), "reporter_name": "助理", "message_id": int64(1530),
		"body": body,
		"history": []any{
			map[string]any{"action": "submit", "by_id": int64(3), "by_name": "卧龙", "message_id": int64(1517)},
			map[string]any{"action": "resubmit", "by_id": int64(2), "by_name": "助理", "message_id": int64(1530)},
		},
	}
	d.Approvals = []map[string]any{r}
	repairApprovals(d)
	if r["status"] != "completed" || r["completed"] != true || r["type"] != "report" ||
		boolOf(r["assistant_submitted"]) || strOf(r, "current_level") != "" ||
		effectiveAwaitingReason(r) || isBossPendingRow(r) {
		t.Fatalf("repair failed %+v", r)
	}
	if strOf(r, "reporter_name") != "卧龙" {
		t.Fatalf("reporter not restored %+v", r)
	}
}
