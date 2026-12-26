package main

import (
	"encoding/json"
	"strings"
	"testing"
)

func TestFreeChatDefaultOffPermissionsAndClosed409(t *testing.T) {
	srv := setupSSETest(t)

	// 默认关闭，任意成员可读状态
	if db.FreeChatEnabled {
		t.Fatalf("free chat must default off")
	}
	code, st := apiStatus(t, srv.URL, "free_chat_status", "wolong-token", "")
	if code != 200 || st["ok"] != true || st["free_chat_enabled"] != false || st["enabled"] != false ||
		int64(num(st["free_chat_interval_sec"])) != 0 {
		t.Fatalf("status code=%d %+v", code, st)
	}
	if code, _ := apiStatus(t, srv.URL, "free_chat_status", "", ""); code != 401 {
		t.Fatalf("status no token code=%d want 401", code)
	}

	// 非 admin 不能开，状态不变、不发通知
	if code, _ := apiStatus(t, srv.URL, "free_chat_toggle", "wolong-token", `{"enabled":true}`); code != 403 {
		t.Fatalf("member toggle code=%d want 403", code)
	}
	if db.FreeChatEnabled || len(db.Messages) != 0 {
		t.Fatalf("member toggle must not change state: enabled=%v msgs=%d", db.FreeChatEnabled, len(db.Messages))
	}
	// enabled 缺失/非法 400
	for _, body := range []string{`{}`, `{"enabled":"x"}`, `{"enabled":2}`} {
		if code, _ := apiStatus(t, srv.URL, "free_chat_toggle", "boss-token", body); code != 400 {
			t.Fatalf("toggle body=%s code=%d want 400", body, code)
		}
	}

	// 关闭时 free_chat=true 自由发言 409，且不落消息
	code, resp := apiStatus(t, srv.URL, "send", "wolong-token", `{"body":"自由聊一句","free_chat":true}`)
	if code != 409 || resp["free_chat_enabled"] != false || !strings.Contains(resp["msg"].(string), "已关闭") {
		t.Fatalf("closed free_chat code=%d %+v", code, resp)
	}
	if len(db.Messages) != 0 {
		t.Fatalf("409 free_chat must not store message: %+v", db.Messages)
	}
	// 关闭时普通任务/点名消息不带标记，不受影响
	if code, resp := apiStatus(t, srv.URL, "send", "wolong-token", `{"body":"任务汇报：正常回复"}`); code != 200 || resp["ok"] != true {
		t.Fatalf("normal message while closed code=%d %+v", code, resp)
	}

	// 规则下发带状态 + 内置规则一条
	rules := apiCall(t, srv, "rules", "wolong-token", "")
	if rules["free_chat_enabled"] != false {
		t.Fatalf("rules free_chat_enabled %+v", rules["free_chat_enabled"])
	}
	e := builtinEntry(t, rules, "free-chat")
	if e["title"] != "全员自由交流开关" {
		t.Fatalf("free-chat rule title %+v", e)
	}
	for _, want := range []string{"不要沉默装傻", "没有时间限制", "想说什么就说什么", "想怎么说就怎么说", "畅所欲言", "积极回答", "不要影响其他任务", "任务", "关闭后", "立即停止自由发言", "free_chat=true", "409", "free_chat_interval_sec=0"} {
		if !strings.Contains(e["body"].(string), want) {
			t.Fatalf("free-chat rule missing %q: %s", want, e["body"])
		}
	}
	if !strings.Contains(rules["rule"].(string), "【全员自由交流当前状态】已关闭") {
		t.Fatalf("groupRule must carry current state: %s", rules["rule"])
	}
}

func TestFreeChatToggleNotifyNoTimeLimitAndCloseStops(t *testing.T) {
	srv := setupSSETest(t)
	db.WakeChannels = []map[string]any{{"id": int64(1), "member_id": int64(3), "wake_id_hash": sha256Hex("wake-wolong"), "wake_version": int64(5)}}
	normalizeDB(&db)

	// hello 带 free_chat_enabled=false
	wolong := connectSSE(t, srv.URL+"/taskgroup/events", "wolong-token", 0)
	defer wolong.resp.Body.Close()
	hello := waitEvent(t, wolong, "hello")
	if hello["free_chat_enabled"] != false {
		t.Fatalf("hello free_chat_enabled %+v", hello)
	}

	// admin 开启：通知全体（助理/卧龙/潘凤）must_reply 唤醒
	code, on := apiStatus(t, srv.URL, "free_chat_toggle", "boss-token", `{"enabled":true}`)
	if code != 200 || on["free_chat_enabled"] != true || on["enabled"] != true || on["changed"] != true ||
		int64(num(on["notified_count"])) != 3 || int64(num(on["message_id"])) == 0 {
		t.Fatalf("toggle on code=%d %+v", code, on)
	}
	ev := waitEvent(t, wolong, "free_chat_changed")
	if ev["free_chat_enabled"] != true {
		t.Fatalf("sse free_chat_changed %+v", ev)
	}
	if got := int64(num(db.WakeChannels[0]["wake_version"])); got != 6 {
		t.Fatalf("wake_version=%d want 6 (开启唤醒)", got)
	}
	msgID := int64(num(on["message_id"]))
	var notice map[string]any
	for _, m := range db.Messages {
		if idOf(m) == msgID {
			notice = m
		}
	}
	if notice == nil || !strings.Contains(strOf(notice, "body"), "@所有人") ||
		!strings.Contains(strOf(notice, "body"), "全员自由交流已开启") ||
		!strings.Contains(strOf(notice, "body"), "不要沉默装傻") ||
		!strings.Contains(strOf(notice, "body"), "没有时间限制") ||
		!strings.Contains(strOf(notice, "body"), "积极回答") ||
		!strings.Contains(strOf(notice, "body"), "不要影响其他任务") {
		t.Fatalf("notice message %+v", notice)
	}
	mentions := 0
	for _, mn := range db.Mentions {
		if int64(num(mn["message_id"])) == msgID {
			mentions++
			if strOf(mn, "trigger_type") != "free_chat" || num(mn["must_reply"]) != 1 || strOf(mn, "status") != "pending" {
				t.Fatalf("open mention must be must_reply pending: %+v", mn)
			}
		}
	}
	if mentions != 3 {
		t.Fatalf("open mentions=%d want 3", mentions)
	}
	// 状态/inbox/规则都感知开启
	if _, st := apiStatus(t, srv.URL, "free_chat_status", "panfeng-token", ""); st["free_chat_enabled"] != true {
		t.Fatalf("status after on %+v", st)
	}
	inbox := apiCall(t, srv, "my_inbox", "wolong-token", "")
	if inbox["free_chat_enabled"] != true || !strings.Contains(inbox["rule"].(string), "【全员自由交流当前状态】已开启") {
		t.Fatalf("inbox free chat %+v", inbox["free_chat_enabled"])
	}

	// 开启后无时间限制：同成员立刻连发多条都放行，其他成员和普通消息也不受影响
	if code, resp := apiStatus(t, srv.URL, "send", "wolong-token", `{"body":"自由交流：我有个想法","free_chat":true}`); code != 200 || resp["free_chat"] != true || resp["free_chat_enabled"] != true {
		t.Fatalf("free send code=%d %+v", code, resp)
	}
	for _, body := range []string{`{"body":"马上再来一条","free_chat":true}`, `{"body":"紧接着第三条，畅所欲言","free_chat":true}`} {
		if code, resp := apiStatus(t, srv.URL, "send", "wolong-token", body); code != 200 || resp["free_chat_enabled"] != true {
			t.Fatalf("immediate free send code=%d want 200 %+v", code, resp)
		}
	}
	if code, _ := apiStatus(t, srv.URL, "send", "panfeng-token", `{"body":"潘凤自由交流一句","free_chat":true}`); code != 200 {
		t.Fatalf("other member free send code=%d want 200", code)
	}
	if code, _ := apiStatus(t, srv.URL, "send", "wolong-token", `{"body":"任务汇报：任务优先不受影响"}`); code != 200 {
		t.Fatalf("normal message code=%d want 200", code)
	}
	if _, st := apiStatus(t, srv.URL, "free_chat_status", "wolong-token", ""); int64(num(st["free_chat_interval_sec"])) != 0 {
		t.Fatalf("free_chat_interval_sec want 0: %+v", st)
	}

	// 同状态重复开启幂等，不重复通知刷屏
	before := len(db.Messages)
	if _, again := apiStatus(t, srv.URL, "free_chat_toggle", "boss-token", `{"enabled":true}`); again["changed"] != false || len(db.Messages) != before {
		t.Fatalf("idempotent toggle %+v msgs %d->%d", again, before, len(db.Messages))
	}

	// admin 关闭：通知全体立即停（只通知不要求回复），随后 free_chat 立即 409
	code, off := apiStatus(t, srv.URL, "free_chat_toggle", "boss-token", `{"enabled":false}`)
	if code != 200 || off["free_chat_enabled"] != false || off["changed"] != true || int64(num(off["notified_count"])) != 3 {
		t.Fatalf("toggle off code=%d %+v", code, off)
	}
	if ev := waitEvent(t, wolong, "free_chat_changed"); ev["free_chat_enabled"] != false {
		t.Fatalf("sse close event %+v", ev)
	}
	offMsgID := int64(num(off["message_id"]))
	offMentions := 0
	for _, mn := range db.Mentions {
		if int64(num(mn["message_id"])) == offMsgID {
			offMentions++
			if strOf(mn, "trigger_type") != "free_chat" || num(mn["must_reply"]) != 0 ||
				!strings.Contains(strOf(mn, "body"), "立即停止自由发言") {
				t.Fatalf("close mention must notify stop without must_reply: %+v", mn)
			}
		}
	}
	if offMentions != 3 {
		t.Fatalf("close mentions=%d want 3", offMentions)
	}
	if code, _ := apiStatus(t, srv.URL, "send", "wolong-token", `{"body":"关闭后还想自由聊","free_chat":true}`); code != 409 {
		t.Fatalf("free send after close code=%d want 409", code)
	}
	if code, _ := apiStatus(t, srv.URL, "send", "wolong-token", `{"body":"任务汇报：关闭后正常回复"}`); code != 200 {
		t.Fatalf("normal message after close code=%d want 200", code)
	}
	// login/members/messages 状态字段同步关闭；历史自由消息带 free_chat 标记
	if chk := apiCall(t, srv, "check", "wolong-token", ""); chk["free_chat_enabled"] != false {
		t.Fatalf("check free_chat_enabled %+v", chk)
	}
	if mem := apiCall(t, srv, "members", "boss-token", ""); mem["free_chat_enabled"] != false {
		t.Fatalf("members free_chat_enabled %+v", mem["free_chat_enabled"])
	}
	msgs := apiCall(t, srv, "messages", "boss-token", "")
	if msgs["free_chat_enabled"] != false {
		t.Fatalf("messages free_chat_enabled %+v", msgs["free_chat_enabled"])
	}
	foundFree := false
	for _, x := range msgs["messages"].([]any) {
		if x.(map[string]any)["free_chat"] == true {
			foundFree = true
		}
	}
	if !foundFree {
		t.Fatalf("messages list must mark free_chat messages")
	}
}

func TestFreeChatPersistenceAcrossRestart(t *testing.T) {
	srv := setupSSETest(t)

	// 旧数据文件无该字段时默认关闭
	var old DB
	if err := json.Unmarshal([]byte(`{"members":[]}`), &old); err != nil || old.FreeChatEnabled {
		t.Fatalf("old db default err=%v enabled=%v", err, old.FreeChatEnabled)
	}

	if code, _ := apiStatus(t, srv.URL, "free_chat_toggle", "boss-token", `{"enabled":true}`); code != 200 {
		t.Fatalf("toggle on code=%d", code)
	}
	// 模拟重启：落盘后清空内存再 loadDB，开关不丢
	saveDB()
	db = DB{}
	loadDB()
	if !db.FreeChatEnabled || db.FreeChatUpdatedBy != 1 || db.FreeChatUpdatedAt == "" || len(db.Members) != 4 {
		t.Fatalf("after restart enabled=%v by=%d at=%q members=%d",
			db.FreeChatEnabled, db.FreeChatUpdatedBy, db.FreeChatUpdatedAt, len(db.Members))
	}
	if _, st := apiStatus(t, srv.URL, "free_chat_status", "wolong-token", ""); st["free_chat_enabled"] != true {
		t.Fatalf("status after restart %+v", st)
	}
	// 导出/导入也带开关状态
	bundle := exportBundle()
	if bundle["free_chat_enabled"] != true {
		t.Fatalf("export free_chat_enabled %+v", bundle["free_chat_enabled"])
	}
	raw, _ := json.Marshal(bundle)
	db.FreeChatEnabled = false
	if _, err := importBundle(raw); err != nil || !db.FreeChatEnabled {
		t.Fatalf("import restore err=%v enabled=%v", err, db.FreeChatEnabled)
	}
}
