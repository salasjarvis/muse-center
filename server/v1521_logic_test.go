package main

import "testing"

// v1.5.21：acked≠已处理、回执不代签/决定变更重开、总分工 channel 优先。
func TestV1521AckedNotProcessed(t *testing.T) {
	notify := map[string]any{"status": "acked", "must_reply": int64(0)}
	waiting := map[string]any{"status": "acked", "must_reply": int64(1)}
	if mentionBusy(notify) || mentionProcessed(notify) {
		t.Fatal("notify-only acked must not be busy/processed")
	}
	if mentionStateLabel(notify) != "只通知·无需回复" {
		t.Fatal(mentionStateLabel(notify))
	}
	if !mentionBusy(waiting) || mentionProcessed(waiting) {
		t.Fatal("acked+must_reply is busy but not processed")
	}
	if mentionStateLabel(waiting) != "已送达·待处理" {
		t.Fatal(mentionStateLabel(waiting))
	}
	if !mentionProcessed(map[string]any{"status": "replied"}) {
		t.Fatal("replied is processed")
	}
	if mentionStateLabel(map[string]any{"status": "closed"}) != "已关闭·未回复" {
		t.Fatal("closed label")
	}
}

func TestV1521ReceiptActorAndDecisionChange(t *testing.T) {
	r := map[string]any{"reporter_id": int64(3), "reporter_name": "颜良",
		"status": "approved", "receipt_status": "completed",
		"receipt_decision": "approve", "receipt_by_id": int64(3),
		"receipt_by_name": "颜良"}
	approver := map[string]any{"id": int64(1), "name": "老板"}
	if startApprovalReceipt(r, "approve", approver) {
		t.Fatal("same decision must not reset completed receipt")
	}
	if !startApprovalReceipt(r, "reject", approver) {
		t.Fatal("decision change must reopen receipt")
	}
	if r["receipt_status"] != "pending_ack" || r["receipt_decision"] != "reject" {
		t.Fatalf("reopened receipt %+v", r)
	}
	by := map[string]any{"id": int64(3), "name": "颜良"}
	changed, errText := applyApprovalReceipt(r, "acknowledged", by, "")
	if !changed || errText != "" {
		t.Fatalf("apply receipt changed=%v err=%s", changed, errText)
	}
	if int64(num(r["receipt_by_id"])) != 3 || int64(num(r["receipt_actor_id"])) != 3 {
		t.Fatalf("receipt_by/actor %+v", r)
	}
}

func TestV1521TotalDivisionChannelPriority(t *testing.T) {
	d := &DB{Sessions: []map[string]any{
		{"id": int64(9), "kind": "total_division", "mode": "total_division"}}}
	legacy := map[string]any{"mode": "total_division", "channel": "chat",
		"discussion": true, "body": "/discuss 话题", "session_id": int64(0)}
	if messageChannel(d, legacy) != modeTotalDivision || messageIsDiscussion(d, legacy) {
		t.Fatal("total division must win over legacy chat/discussion marks")
	}
	inSess := map[string]any{"channel": "chat", "body": "进展", "session_id": int64(9)}
	if messageChannel(d, inSess) != modeTotalDivision {
		t.Fatal("message in total division session must stay total division")
	}
	normal := map[string]any{"channel": "chat", "body": "你好", "session_id": int64(0)}
	if messageChannel(d, normal) != "chat" {
		t.Fatal("normal stays chat")
	}
}
