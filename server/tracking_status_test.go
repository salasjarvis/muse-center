package main

import (
	"fmt"
	"testing"
)

func TestMentionStatusStructured(t *testing.T) {
	srv := setupSSETest(t)
	r := apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙 处理跟踪测试"}`)
	mids := r["mention_ids"].([]any)
	if len(mids) != 1 {
		t.Fatalf("mention_ids %+v", r)
	}
	mid := int64(mids[0].(float64))
	msgID := int64(r["id"].(float64))
	// acked 不等于处理中
	tr := apiCall(t, srv, "mention_status", "wolong-token", fmt.Sprintf(`{"mention_id":%d,"status":"acked"}`, mid))
	if tr["status"] != "acked" || tr["blocked_stage"] != "processing" {
		t.Fatalf("acked tracking %+v", tr)
	}
	// 处理中显式上报
	tr = apiCall(t, srv, "mention_status", "wolong-token", fmt.Sprintf(`{"mention_id":%d,"status":"processing"}`, mid))
	if tr["status"] != "processing" {
		t.Fatalf("processing tracking %+v", tr)
	}
	// 假完成拒绝（无 reply_message_id）
	code, _ := apiCallStatus(t, srv, "mention_status", "wolong-token", fmt.Sprintf(`{"mention_id":%d,"status":"completed"}`, mid))
	if code != 409 {
		t.Fatalf("fake completed code %d", code)
	}
	// 他人不能代报
	code, _ = apiCallStatus(t, srv, "mention_status", "panfeng-token", fmt.Sprintf(`{"mention_id":%d,"status":"processing"}`, mid))
	if code != 403 {
		t.Fatalf("other member code %d", code)
	}
	// 真回复后完成
	rep := apiCall(t, srv, "mention_reply", "wolong-token", fmt.Sprintf(`{"mention_id":%d,"body":"处理结果：已完成跟踪测试"}`, mid))
	_ = rep
	tr = apiCall(t, srv, "message_tracking", "boss-token", fmt.Sprintf(`{"message_id":%d}`, msgID))
	if tr["status"] != "replied" && tr["status"] != "completed" {
		t.Fatalf("after reply tracking %+v", tr)
	}
}
