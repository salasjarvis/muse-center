package main

import (
	"fmt"
	"strings"
	"testing"
)

func TestBossInstructionCreatesTrackedTask(t *testing.T) {
	srv := setupSSETest(t)
	sess := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"修复muse中心问题"}`)["session"].(map[string]any)
	sid := int64(sess["id"].(float64))
	res := apiCall(t, srv, "send", "boss-token", fmt.Sprintf(`{"body":"助理把muse中心代码发群里，按照标准流程分析处理","session_id":%d}`, sid))
	if res["has_task"] != true || res["tracking"] != true || int64(res["task_id"].(float64)) == 0 {
		t.Fatalf("boss instruction not tracked: %+v", res)
	}
	if !strings.Contains(fmt.Sprint(res["reply_header"]), "任务：有｜跟踪：是") {
		t.Fatalf("header wrong: %+v", res["reply_header"])
	}
	// acked must_reply 提及计入项目待回复，不再显示0
	for _, mn := range db.Mentions {
		if int64(num(mn["message_id"])) == int64(res["id"].(float64)) {
			mn["status"] = "acked"
		}
	}
	list := apiCall(t, srv, "sessions", "boss-token", "")["sessions"].([]any)
	found := false
	for _, x := range list {
		m := x.(map[string]any)
		if int64(m["id"].(float64)) == sid {
			found = true
			if int64(m["pending_reply"].(float64)) < 1 {
				t.Fatalf("pending_reply=%v want>=1", m["pending_reply"])
			}
		}
	}
	if !found {
		t.Fatal("session not listed")
	}
	// 纯提问不建任务
	q := apiCall(t, srv, "send", "boss-token", fmt.Sprintf(`{"body":"为什么没人回复","session_id":%d}`, sid))
	if q["has_task"] == true {
		t.Fatalf("question created task: %+v", q)
	}
}

func TestLiteMessagesOmitsApprovals(t *testing.T) {
	srv := setupSSETest(t)
	full := apiCall(t, srv, "messages", "boss-token", "")
	lite := apiCall(t, srv, "messages&lite=1", "boss-token", "")
	if len(lite["approvals"].([]any)) != 0 {
		t.Fatal("lite still has approvals")
	}
	if lite["approval_counts"] == nil || full["messages"] == nil {
		t.Fatal("lite lost counts/messages")
	}
}
