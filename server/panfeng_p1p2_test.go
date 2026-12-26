package main

// 潘凤 P1/P2 整改回归：
//   P1 session_id=0（总聊天）文件上传不得误拦；成员/大小/类型/会话/提及归属仍校验。
//   P1 @无空格最长前缀匹配单测（此前缺失）：单人连写、连写多人、最长前缀、全角/引用。
//   P2 SSE 增量：事件带 delta（新消息/本人新提及 id），重连可按水位补增量。

import (
	"bytes"
	"encoding/json"
	"fmt"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"sort"
	"testing"
	"time"
)

func uploadCall(t *testing.T, srv *httptest.Server, token, filename string, content []byte, fields map[string]string) (int, map[string]any) {
	t.Helper()
	var buf bytes.Buffer
	mw := multipart.NewWriter(&buf)
	fw, err := mw.CreateFormFile("file", filename)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := fw.Write(content); err != nil {
		t.Fatal(err)
	}
	keys := make([]string, 0, len(fields))
	for k := range fields {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		if err := mw.WriteField(k, fields[k]); err != nil {
			t.Fatal(err)
		}
	}
	mw.Close()
	req, _ := http.NewRequest("POST", srv.URL+"/taskgroup/api.php?action=upload_file", &buf)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	req.Header.Set("Content-Type", mw.FormDataContentType())
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var m map[string]any
	json.NewDecoder(resp.Body).Decode(&m)
	return resp.StatusCode, m
}

func TestUploadSessionZeroTotalChat(t *testing.T) {
	srv := setupSSETest(t)

	// 总聊天 session_id=0：普通成员可上传，落总聊天（session 0 / chat / normal）
	code, up := uploadCall(t, srv, "wolong-token", "总聊天文件.txt", []byte("hello-total"),
		map[string]string{"session_id": "0", "note": "总聊天文件"})
	if code != 200 || up["ok"] != true || int64(up["session_id"].(float64)) != 0 ||
		up["channel"] != "chat" || up["mode"] != "normal" {
		t.Fatalf("session0 upload code=%d %+v", code, up)
	}
	msgID := int64(up["message_id"].(float64))
	_, main := apiStatus(t, srv.URL, "messages&session_id=0", "boss-token", "")
	if msgIDs(main)[msgID] == nil {
		t.Fatalf("session0 file message not in total chat: %+v", main)
	}

	// 不带 session_id 同样是总聊天；老板 session_id=0 也可上传
	if code, up := uploadCall(t, srv, "boss-token", "老板文件.txt", []byte("boss"),
		map[string]string{"session_id": "0", "note": "老板文件"}); code != 200 || up["ok"] != true {
		t.Fatalf("boss session0 upload code=%d %+v", code, up)
	}
	if code, up := uploadCall(t, srv, "panfeng-token", "无会话字段.txt", []byte("x"),
		map[string]string{"note": "无会话字段"}); code != 200 || int64(up["session_id"].(float64)) != 0 {
		t.Fatalf("no-session upload code=%d %+v", code, up)
	}

	// 权限仍校验：无令牌 401、危险类型 400、不存在会话 404（不落总聊天）
	if code, _ := uploadCall(t, srv, "", "x.txt", []byte("x"),
		map[string]string{"session_id": "0"}); code != 401 {
		t.Fatalf("no-token upload code=%d want 401", code)
	}
	for _, name := range []string{"evil.exe", "evil.php", "evil.sh", "evil.php "} {
		if code, up := uploadCall(t, srv, "wolong-token", name, []byte("x"),
			map[string]string{"session_id": "0"}); code != 400 {
			t.Fatalf("bad ext %q code=%d want 400 %+v", name, code, up)
		}
	}
	if code, _ := uploadCall(t, srv, "wolong-token", "x.txt", []byte("x"),
		map[string]string{"session_id": "9999"}); code != 404 {
		t.Fatalf("invalid session upload code=%d want 404", code)
	}
	for _, bad := range []string{"abc", "-1"} {
		if code, _ := uploadCall(t, srv, "wolong-token", "x.txt", []byte("x"),
			map[string]string{"session_id": bad}); code != 400 {
			t.Fatalf("malformed session_id %q code=%d want 400", bad, code)
		}
	}
	// 大小仍校验：超过 32MB 拒绝
	if code, up := uploadCall(t, srv, "wolong-token", "big.bin", make([]byte, (32<<20)+1),
		map[string]string{"session_id": "0"}); code != 413 {
		t.Fatalf("oversize upload code=%d want 413 %+v", code, up)
	}
	// 未带 session_id 时 project_id 兜底进项目会话；显式 session_id=0 优先于 project_id
	proj := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"上传项目"}`)["session"].(map[string]any)
	projID := int64(proj["id"].(float64))
	if code, up := uploadCall(t, srv, "wolong-token", "项目文件.txt", []byte("p"),
		map[string]string{"project_id": fmt.Sprint(projID)}); code != 200 ||
		int64(up["session_id"].(float64)) != projID {
		t.Fatalf("project_id fallback upload code=%d %+v", code, up)
	}
	if code, up := uploadCall(t, srv, "wolong-token", "总聊天优先.txt", []byte("p"),
		map[string]string{"session_id": "0", "project_id": fmt.Sprint(projID)}); code != 200 ||
		int64(up["session_id"].(float64)) != 0 {
		t.Fatalf("explicit session0 over project_id code=%d %+v", code, up)
	}

	// 提及归属仍校验：借他人 mention_id / 不存在 mention_id 不得上传落文件
	r := apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙 处理附件"}`)
	mids := r["mention_ids"].([]any)
	if len(mids) != 1 {
		t.Fatalf("mention setup %+v", r)
	}
	mid := int64(mids[0].(float64))
	if code, up := uploadCall(t, srv, "panfeng-token", "借提及.txt", []byte("x"),
		map[string]string{"session_id": "0", "mention_id": fmt.Sprint(mid)}); code != 403 && code != 409 {
		t.Fatalf("borrow mention upload code=%d want 403/409 %+v", code, up)
	}
	if code, up := uploadCall(t, srv, "wolong-token", "假提及.txt", []byte("x"),
		map[string]string{"session_id": "0", "mention_id": "999999"}); code != 404 {
		t.Fatalf("missing mention upload code=%d want 404 %+v", code, up)
	}
	// 本人提及 + session_id=0：可上传并关闭该提及
	if code, up := uploadCall(t, srv, "wolong-token", "本人附件.txt", []byte("mine"),
		map[string]string{"session_id": "0", "mention_id": fmt.Sprint(mid), "note": "本人附件"}); code != 200 || up["ok"] != true {
		t.Fatalf("own mention session0 upload code=%d %+v", code, up)
	}
}

func wakeIDSet(r map[string]any) map[int64]bool {
	out := map[int64]bool{}
	for _, x := range r["wake_member_ids"].([]any) {
		out[int64(x.(float64))] = true
	}
	return out
}

func TestMentionNoSpaceLongestPrefix(t *testing.T) {
	srv := setupSSETest(t)

	// 用例1：@名字后无空格直接接正文，老板点名只唤醒该成员
	r := apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙处理一下这个"}`)
	if w := wakeIDSet(r); len(w) != 1 || !w[3] {
		t.Fatalf("case1 @no-space wake=%v %+v", w, r)
	}

	// 用例2：连写多个 @ 无空格分隔，两个都唤醒、不串第三人
	r = apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙@潘凤一起处理"}`)
	if w := wakeIDSet(r); len(w) != 2 || !w[3] || !w[8] {
		t.Fatalf("case2 consecutive @ wake=%v %+v", w, r)
	}

	// 用例3：最长前缀——存在「卧龙先生」时 @卧龙先生只唤醒长名，不误唤醒「卧龙」；
	// 反之 @卧龙处理仍只唤醒「卧龙」。
	added := apiCall(t, srv, "admin_add_member", "boss-token", `{"name":"卧龙先生","duty":"测试"}`)
	longID := int64(added["member"].(map[string]any)["id"].(float64))
	r = apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙先生处理一下"}`)
	if w := wakeIDSet(r); len(w) != 1 || !w[longID] || w[3] {
		t.Fatalf("case3 longest-prefix wake=%v longID=%d %+v", w, longID, r)
	}
	r = apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙处理一下"}`)
	if w := wakeIDSet(r); len(w) != 1 || !w[3] || w[longID] {
		t.Fatalf("case3 short-name wake=%v longID=%d %+v", w, longID, r)
	}

	// 用例4：全角＠无空格同样点名（成员复检 must_reply）；引用里的 @字面不自激
	r = apiCall(t, srv, "messages", "wolong-token", `{"body":"＠潘凤请复检"}`)
	if w := wakeIDSet(r); len(w) != 1 || !w[8] {
		t.Fatalf("case4 fullwidth @ wake=%v %+v", w, r)
	}
	r = apiCall(t, srv, "messages", "wolong-token", `{"body":"登记：“@潘凤请复检”只是引用"}`)
	if len(r["mention_ids"].([]any)) != 0 {
		t.Fatalf("case4 quoted @ must not mention %+v", r)
	}
	// 附带：@所有人无空格接正文，老板发应唤醒全体非老板成员
	r = apiCall(t, srv, "messages", "boss-token", `{"body":"@所有人集合处理"}`)
	if w := wakeIDSet(r); !w[2] || !w[3] || !w[8] || !w[longID] || w[1] {
		t.Fatalf("case4 @all no-space wake=%v %+v", w, r)
	}
}

func deltaOf(t *testing.T, ev map[string]any) map[string]any {
	t.Helper()
	if ev["incremental"] != true {
		t.Fatalf("event not incremental: %+v", ev)
	}
	delta, ok := ev["delta"].(map[string]any)
	if !ok {
		t.Fatalf("event delta missing: %+v", ev)
	}
	return delta
}

func deltaIDs(delta map[string]any, key string) map[int64]bool {
	out := map[int64]bool{}
	for _, x := range delta[key].([]any) {
		out[int64(x.(float64))] = true
	}
	return out
}

func TestSSEIncrementalDelta(t *testing.T) {
	srv := setupSSETest(t)
	wolong := connectSSE(t, srv.URL+"/taskgroup/events", "wolong-token", 0)
	hello := waitEvent(t, wolong, "hello")
	if d := deltaOf(t, hello); d["new_message_count"].(float64) != 0 || d["truncated"] != false {
		t.Fatalf("hello delta %+v", d)
	}
	pan := connectSSE(t, srv.URL+"/taskgroup/events", "panfeng-token", 0)
	waitEvent(t, pan, "hello")

	// 老板 @卧龙：卧龙事件 delta 含新消息+本人提及；潘凤只含消息 id、无他人提及
	r1 := apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙 增量一"}`)
	msg1 := int64(r1["message_id"].(float64))
	mention1 := int64(r1["mention_ids"].([]any)[0].(float64))
	ev := waitEvent(t, wolong, "message_created")
	d := deltaOf(t, ev)
	if !deltaIDs(d, "new_message_ids")[msg1] || d["new_mention_count"].(float64) != 1 ||
		int64(d["new_mentions"].([]any)[0].(map[string]any)["mention_id"].(float64)) != mention1 {
		t.Fatalf("wolong delta %+v want msg=%d mention=%d", d, msg1, mention1)
	}
	d = deltaOf(t, waitEvent(t, pan, "message_created"))
	if !deltaIDs(d, "new_message_ids")[msg1] || d["new_mention_count"].(float64) != 0 {
		t.Fatalf("pan delta must not carry wolong mention: %+v", d)
	}

	// 第二条只增量第二条，不重复下发第一条
	r2 := apiCall(t, srv, "messages", "boss-token", `{"body":"@潘凤 增量二"}`)
	msg2 := int64(r2["message_id"].(float64))
	d = deltaOf(t, waitEvent(t, wolong, "message_created"))
	if ids := deltaIDs(d, "new_message_ids"); len(ids) != 1 || !ids[msg2] || ids[msg1] ||
		d["new_mention_count"].(float64) != 0 {
		t.Fatalf("second delta must be incremental only: %+v", d)
	}
	waitEvent(t, pan, "message_created")

	// 离线期间新活：带业务水位重连，hello delta 补齐离线增量（重启/历史淘汰后亦可）
	wolong.resp.Body.Close()
	r3 := apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙 离线增量"}`)
	msg3 := int64(r3["message_id"].(float64))
	mention3 := int64(r3["mention_ids"].([]any)[0].(float64))
	wolong2 := connectSSE(t, fmt.Sprintf(
		"%s/taskgroup/events?since_message_id=%d&since_mention_id=%d", srv.URL, msg2, mention1),
		"wolong-token", 0)
	hello2 := waitEvent(t, wolong2, "hello")
	d = deltaOf(t, hello2)
	if ids := deltaIDs(d, "new_message_ids"); !ids[msg3] || ids[msg2] ||
		d["new_mention_count"].(float64) != 1 ||
		int64(d["new_mentions"].([]any)[0].(map[string]any)["mention_id"].(float64)) != mention3 {
		t.Fatalf("reconnect watermark delta %+v want msg=%d mention=%d", d, msg3, mention3)
	}
	lastEventID := uint64(hello2["event_id"].(float64))
	wolong2.resp.Body.Close()
	pan.resp.Body.Close()

	// Last-Event-ID 重放：resync delta 合并离线期间新消息/本人提及
	r4 := apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙 重放增量"}`)
	msg4 := int64(r4["message_id"].(float64))
	wolong3 := connectSSE(t, srv.URL+"/taskgroup/events", "wolong-token", lastEventID)
	deadline := time.After(5 * time.Second)
	for {
		select {
		case e := <-wolong3.events:
			if e["type"] == "resync" {
				d = deltaOf(t, e)
				if !deltaIDs(d, "new_message_ids")[msg4] || d["new_mention_count"].(float64) < 1 {
					t.Fatalf("replay resync delta %+v want msg=%d", d, msg4)
				}
				wolong3.resp.Body.Close()
				return
			}
			if e["type"] == "hello" {
				t.Fatalf("hello before replay resync: %+v", e)
			}
		case <-deadline:
			t.Fatal("no replay resync")
		}
	}
}
