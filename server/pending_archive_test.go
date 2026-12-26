package main

import (
	"strings"
	"testing"
)

func TestArchiveStaleBroadcastAndPlaceholder(t *testing.T) {
	d := &DB{Members: []map[string]any{
		{"id": int64(10), "name": "1"}, {"id": int64(12), "name": "马超"}, {"id": int64(8), "name": "潘凤"},
	}}
	d.Mentions = []map[string]any{
		{"id": int64(1), "to_member_id": int64(10), "status": "pending", "must_reply": int64(1), "trigger_type": "all", "created_at": "2026-12-24 09:00:00"},
		{"id": int64(2), "to_member_id": int64(12), "status": "pending", "must_reply": int64(1), "trigger_type": "all", "created_at": "2026-12-24 02:33:01"},
		{"id": int64(3), "to_member_id": int64(12), "status": "pending", "must_reply": int64(1), "trigger_type": "at", "created_at": nowBj()},
		{"id": int64(4), "to_member_id": int64(8), "status": "acked", "must_reply": int64(0), "trigger_type": "all", "created_at": nowBj()},
	}
	if n := archiveStaleBroadcastMentions(d); n != 2 {
		t.Fatalf("archived=%d want 2", n)
	}
	if mentionOpen(d.Mentions[0]) || mentionOpen(d.Mentions[1]) || !mentionOpen(d.Mentions[2]) || mentionOpen(d.Mentions[3]) {
		t.Fatalf("open flags wrong %+v", d.Mentions)
	}
	if d.Mentions[1]["archived_reason"] == nil || d.Mentions[1]["closed_reason"] != "pre_grading_broadcast_archive" {
		t.Fatalf("audit fields missing %+v", d.Mentions[1])
	}
}

func TestFinalizeInheritsTaskAndNoZero(t *testing.T) {
	d := &DB{
		Members: []map[string]any{{"id": int64(8), "name": "潘凤"}},
		Tasks:   []map[string]any{{"id": int64(77), "title": "复测任务", "status": "doing"}},
		Messages: []map[string]any{
			{"id": int64(100), "member_id": int64(2), "task_id": int64(77), "task_name": "复测任务", "body": "派活", "created_at": "2026-12-25 10:00:00"},
			{"id": int64(101), "member_id": int64(8), "body": "复测结论", "created_at": "2026-12-25 10:01:00"},
			{"id": int64(102), "member_id": int64(8), "body": "闲聊", "created_at": "2026-12-25 10:02:00"},
		},
		Mentions: []map[string]any{
			{"id": int64(9), "message_id": int64(100), "to_member_id": int64(8), "status": "replied", "must_reply": int64(1), "reply_message_id": int64(101)},
		},
	}
	c := &tgCtx{d: d, me: d.Members[0]}
	c.finalizeMessageFormat(d.Messages[1], nil, nil, 1, "潘凤")
	body := strOf(d.Messages[1], "body")
	if !strings.Contains(body, "任务ID：77") || !strings.Contains(body, "任务名：复测任务") ||
		!strings.Contains(body, "跟踪：是") || !strings.Contains(body, "唤醒名单：潘凤") {
		t.Fatalf("inherit failed: %s", body)
	}
	c.finalizeMessageFormat(d.Messages[2], nil, nil, 0, "潘凤")
	body = strOf(d.Messages[2], "body")
	if strings.Contains(body, "任务ID：0") || !strings.Contains(body, "任务ID：无") || !strings.Contains(body, "跟踪：否") {
		t.Fatalf("no-task display wrong: %s", body)
	}
}
