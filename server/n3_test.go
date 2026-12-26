package main

import (
	"encoding/json"
	"testing"
	"time"
)

func TestN3MergedCloseIncidentalWatermarkFencing(t *testing.T) {
	srv := setupSSETest(t)
	// 顺带提名：卧龙正文提助理（无@）不生成 must_reply、不进 inbox
	apiCall(t, srv, "messages", "wolong-token", `{"body":"刚才助理汇总得不错，凤雏也盯得紧"}`)
	inbox := apiCall(t, srv, "my_inbox", "jarvis-token", "")
	if ms, _ := inbox["mentions"].([]any); len(ms) != 0 {
		t.Fatalf("incidental naming woke assistant: %+v", ms)
	}
	// 老板@助理 + @卧龙，助理合并回复批量关闭
	apiCall(t, srv, "messages", "boss-token", `{"body":"@助理 请验收一"}`)
	apiCall(t, srv, "messages", "boss-token", `{"body":"@助理 请验收二"}`)
	inbox = apiCall(t, srv, "my_inbox", "jarvis-token", "")
	ms := inbox["mentions"].([]any)
	if len(ms) != 2 {
		t.Fatalf("want 2 mentions got %d %+v", len(ms), ms)
	}
	id1 := int64(ms[0].(map[string]any)["id"].(float64))
	id2 := int64(ms[1].(map[string]any)["id"].(float64))
	b, _ := json.Marshal(map[string]any{"mention_id": id2, "body": "合并验收通过", "merged_mention_ids": []int64{id1}})
	rep := apiCall(t, srv, "mention_reply", "jarvis-token", string(b))
	if rep["merged_closed_count"].(float64) != 1 {
		t.Fatalf("merged close %+v", rep)
	}
	inbox = apiCall(t, srv, "my_inbox", "jarvis-token", "")
	if ms, _ := inbox["mentions"].([]any); len(ms) != 0 {
		t.Fatalf("closed mentions revived: %+v", ms)
	}
	// 水位增量：since=max 后无重复下发
	wm := int64(inbox["mention_watermark"].(float64))
	inc := apiCall(t, srv, "my_inbox&since_mention_id="+itoa(wm), "jarvis-token", "")
	if ms, _ := inc["mentions"].([]any); len(ms) != 0 {
		t.Fatalf("watermark redelivered %+v", ms)
	}
	// 批量关闭 up_to
	apiCall(t, srv, "messages", "boss-token", `{"body":"@助理 旧提及甲"}`)
	apiCall(t, srv, "messages", "boss-token", `{"body":"@助理 旧提及乙"}`)
	bc := apiCall(t, srv, "mention_batch_close", "jarvis-token", `{"up_to_id":999999}`)
	if bc["pending_before"].(float64) != 2 || bc["closed_count"].(float64) != 2 || bc["pending_after"].(float64) != 0 {
		t.Fatalf("batch close %+v", bc)
	}
	// fencing：同成员第二连接顶掉第一，count=1，代次递增，断开原因可查
	c1 := connectSSE(t, srv.URL+"/taskgroup/events", "wolong-token", 0)
	h1 := waitEvent(t, c1, "hello")
	if h1["summary_only"] != true || h1["watermark"] == nil {
		t.Fatalf("hello not summary+watermark %+v", h1)
	}
	c2 := connectSSE(t, srv.URL+"/taskgroup/events", "wolong-token", 0)
	h2 := waitEvent(t, c2, "hello")
	if h2["connection_generation"].(float64) <= h1["connection_generation"].(float64) {
		t.Fatalf("generation not increased %v -> %v", h1["connection_generation"], h2["connection_generation"])
	}
	time.Sleep(200 * time.Millisecond)
	if n := sseConnectionCount("main", 3); n != 1 {
		t.Fatalf("dedup count=%d want 1", n)
	}
	mem := apiCall(t, srv, "members", "boss-token", "")
	found := false
	for _, x := range mem["members"].([]any) {
		m := x.(map[string]any)
		if m["id"].(float64) == 3 {
			found = true
			if m["connection_count"].(float64) != 1 || m["last_disconnect_reason"] != "superseded_by_new_connection" {
				t.Fatalf("disconnect reason/count %+v", m)
			}
		}
	}
	if !found {
		t.Fatal("wolong missing")
	}
	c1.resp.Body.Close()
	c2.resp.Body.Close()
	// 新规则存在
	rules := apiCall(t, srv, "rules", "boss-token", "")
	for _, k := range []string{"test-report-and-speed", "decision-authority"} {
		e := builtinEntry(t, rules, k)
		if e == nil || len(e["body"].(string)) < 20 {
			t.Fatalf("rule %s missing", k)
		}
	}
}

func itoa(v int64) string {
	if v == 0 {
		return "0"
	}
	s := ""
	for v > 0 {
		s = string(rune('0'+v%10)) + s
		v /= 10
	}
	return s
}
