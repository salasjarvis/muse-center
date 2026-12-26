package main

import "testing"

func TestMentionGrading(t *testing.T) {
	srv := setupSSETest(t)
	// 成员广播 @所有人 只通知，唤醒0
	r := apiCall(t, srv, "messages", "wolong-token", `{"body":"@所有人 处理结果同步一下"}`)
	if len(r["wake_member_ids"].([]any)) != 0 || len(r["mention_ids"].([]any)) == 0 {
		t.Fatalf("broadcast wake %+v", r)
	}
	// 引用字面不自激
	r = apiCall(t, srv, "messages", "wolong-token", `{"body":"登记：正文引用“@所有人”不应唤醒"}`)
	if len(r["mention_ids"].([]any)) != 0 {
		t.Fatalf("quoted self-excite %+v", r)
	}
	// 定向复检 must
	r = apiCall(t, srv, "messages", "wolong-token", `{"body":"@潘凤 请复检"}`)
	if len(r["wake_names"].([]any)) != 1 {
		t.Fatalf("recheck wake %+v", r)
	}
	// 老板点名到达
	r = apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙 处理"}`)
	if len(r["wake_names"].([]any)) != 1 || len(r["mention_ids"].([]any)) != 1 {
		t.Fatalf("boss wake %+v", r)
	}
	// 助理派活 must
	r = apiCall(t, srv, "messages", "jarvis-token", `{"body":"@卧龙 请处理"}`)
	if len(r["wake_names"].([]any)) != 1 {
		t.Fatalf("assistant assign %+v", r)
	}
}
