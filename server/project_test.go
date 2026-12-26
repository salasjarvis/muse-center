package main

import (
	"fmt"
	"testing"
)

func TestProjectParallelDiscussionIsolation(t *testing.T) {
	srv := setupSSETest(t)
	p1 := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"项目一"}`)["session"].(map[string]any)
	p2 := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"项目二"}`)["session"].(map[string]any)
	id1, id2 := int64(p1["id"].(float64)), int64(p2["id"].(float64))
	r1 := apiCall(t, srv, "messages", "boss-token", fmt.Sprintf(`{"body":"/discuss 项目一话题 @所有人","project_id":%d,"channel":"discussion"}`, id1))
	r2 := apiCall(t, srv, "messages", "boss-token", fmt.Sprintf(`{"body":"/discuss 项目二话题 @所有人","project_id":%d,"channel":"discussion"}`, id2))
	if int64(r1["project_id"].(float64)) != id1 || int64(r2["project_id"].(float64)) != id2 {
		t.Fatalf("project ids %v %v", r1, r2)
	}
	// 停项目一不影响项目二
	apiCall(t, srv, "messages", "boss-token", fmt.Sprintf(`{"body":"【停止全部对话】","project_id":%d,"channel":"discussion"}`, id1))
	var s1, s2 map[string]any
	for _, x := range db.Sessions {
		if idOf(x) == id1 {
			s1 = x
		}
		if idOf(x) == id2 {
			s2 = x
		}
	}
	if strOf(s1, "discussion_status") != "stopped" || strOf(s2, "discussion_status") != "active" {
		t.Fatalf("parallel stop isolation s1=%v s2=%v", s1, s2)
	}
	// 项目列表字段
	list := apiCall(t, srv, "sessions", "boss-token", "")
	found := 0
	for _, x := range list["sessions"].([]any) {
		m := x.(map[string]any)
		if m["kind"] == "chat" && (int64(m["id"].(float64)) == id1 || int64(m["id"].(float64)) == id2) {
			found++
			if _, ok := m["pending_reply"]; !ok {
				t.Fatalf("missing pending_reply %+v", m)
			}
		}
	}
	if found != 2 {
		t.Fatalf("projects found %d", found)
	}
	// 新规则存在且可编辑清单含 key
	rules := apiCall(t, srv, "rules", "boss-token", "")
	_ = rules
	ok := false
	for _, r := range builtinRules {
		if r.Key == "project-parallel-isolation" {
			ok = true
		}
	}
	if !ok {
		t.Fatal("project rule missing")
	}
}
