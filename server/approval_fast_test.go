package main

import "testing"

func TestApprovalFastOneLayer(t *testing.T) {
	d := &DB{Members: []map[string]any{{"id": int64(1), "name": "老板", "role": "admin"}, {"id": int64(2), "name": "Jarvis"}, {"id": int64(3), "name": "卧龙"}, {"id": int64(4), "name": "颜良"}}}
	c := &tgCtx{d: d, me: d.Members[2]}
	r := map[string]any{"key": "fast1", "title": "普通改动", "status": "pending", "current_level": "卧龙", "type": "report", "reporter_id": int64(4), "reporter_name": "颜良"}
	d.Approvals = []map[string]any{r}
	c.decideApproval(r, true, d.Members[2], "技术拍板", "", "test", 0)
	if r["status"] != "completed" || strOf(r, "current_level") != "" {
		t.Fatalf("one layer not completed: %v", r)
	}
	// major goes assistant
	r2 := map[string]any{"key": "fast2", "title": "改规则", "status": "pending", "current_level": "卧龙", "type": "major", "reporter_id": int64(4), "reporter_name": "颜良"}
	d.Approvals = append(d.Approvals, r2)
	c.decideApproval(r2, true, d.Members[2], "重大上报", "", "test", 0)
	if strOf(r2, "current_level") != "助理" {
		t.Fatalf("major should go assistant: %v", r2)
	}
}
