package main

import (
	"fmt"
	"strings"
	"testing"
)

func tdSessions(t *testing.T, srvURL, token, action string) []map[string]any {
	t.Helper()
	_, payload := apiStatus(t, srvURL, action, token, "")
	var out []map[string]any
	for _, x := range payload["sessions"].([]any) {
		out = append(out, x.(map[string]any))
	}
	return out
}

func TestTotalDivisionSessionCreateSendIsolation(t *testing.T) {
	srv := setupSSETest(t)
	// session_create kind=total_division，默认标题总分工
	s := apiCall(t, srv, "session_create", "boss-token", `{"kind":"total_division"}`)["session"].(map[string]any)
	if s["kind"] != modeTotalDivision || s["mode"] != modeTotalDivision ||
		s["partition"] != modeTotalDivision || s["title"] != "总分工" {
		t.Fatalf("td session row %+v", s)
	}
	tdID := int64(s["id"].(float64))
	// session_create mode=total_division 同样建专属会话，不降级普通
	s2 := apiCall(t, srv, "session_create", "boss-token",
		`{"kind":"chat","mode":"total_division","title":"总分工二"}`)["session"].(map[string]any)
	if s2["kind"] != modeTotalDivision || s2["mode"] != modeTotalDivision ||
		s2["partition"] != modeTotalDivision || s2["title"] != "总分工二" {
		t.Fatalf("td session by mode %+v", s2)
	}
	// 总分工会话发消息（显式普通模式也强制总分工），不 404
	res := apiCall(t, srv, "messages", "boss-token",
		fmt.Sprintf(`{"body":"总分工需求一条","session_id":%d,"mode":"normal"}`, tdID))
	if int64(res["session_id"].(float64)) != tdID || res["mode"] != modeTotalDivision ||
		res["channel"] != modeTotalDivision || res["partition"] != modeTotalDivision {
		t.Fatalf("td send res %+v", res)
	}
	tdMsgID := int64(res["id"].(float64))
	_, tdList := apiStatus(t, srv.URL, "messages&channel=total_division", "boss-token", "")
	if msgIDs(tdList)[tdMsgID] == nil {
		t.Fatalf("td message not in channel=total_division")
	}
	_, chatList := apiStatus(t, srv.URL, "messages&channel=chat", "boss-token", "")
	if msgIDs(chatList)[tdMsgID] != nil {
		t.Fatalf("td message leaked to channel=chat")
	}
	_, bySess := apiStatus(t, srv.URL, fmt.Sprintf("messages&session_id=%d", tdID), "boss-token", "")
	if msgIDs(bySess)[tdMsgID] == nil {
		t.Fatalf("td message not readable by session_id")
	}
	// 普通会话普通消息不进总分工列表
	normal := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"普通项目"}`)["session"].(map[string]any)
	nID := int64(normal["id"].(float64))
	nres := apiCall(t, srv, "messages", "boss-token",
		fmt.Sprintf(`{"body":"普通消息一条","session_id":%d}`, nID))
	nMsgID := int64(nres["id"].(float64))
	_, tdList = apiStatus(t, srv.URL, "messages&channel=total_division", "boss-token", "")
	if msgIDs(tdList)[nMsgID] != nil {
		t.Fatalf("normal message leaked to total_division")
	}
	// sessions：总分工无 id0 假行，真实会话计数/最后消息按 Messages
	rows := tdSessions(t, srv.URL, "boss-token", "sessions&kind=total_division")
	var found map[string]any
	for _, r := range rows {
		if int64(r["id"].(float64)) == 0 {
			t.Fatalf("total_division fake id0 row %+v", r)
		}
		if int64(r["id"].(float64)) == tdID {
			found = r
		}
	}
	if found == nil || found["kind"] != modeTotalDivision || found["mode"] != modeTotalDivision ||
		found["partition"] != modeTotalDivision {
		t.Fatalf("td session not listed %+v", rows)
	}
	if int64(found["item_count"].(float64)) != 1 || int64(found["message_count"].(float64)) != 1 ||
		int64(found["last_message_id"].(float64)) != tdMsgID ||
		!strings.Contains(fmt.Sprint(found["last_message_body"]), "总分工需求一条") {
		t.Fatalf("td session count/last by messages %+v", found)
	}
	// 默认 sessions 列表同样无总分工 id0 假行
	for _, r := range tdSessions(t, srv.URL, "boss-token", "sessions") {
		if r["kind"] == modeTotalDivision && int64(r["id"].(float64)) == 0 {
			t.Fatalf("default sessions td fake row %+v", r)
		}
	}
}

func TestTotalDivisionAdminAutoRouteAndNonAdmin409(t *testing.T) {
	srv := setupSSETest(t)
	normal := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"旧手机普通会话"}`)["session"].(map[string]any)
	nID := int64(normal["id"].(float64))
	// admin 显式总分工发普通会话：自动新建专属会话，绝不落普通
	res := apiCall(t, srv, "messages", "boss-token",
		fmt.Sprintf(`{"body":"老板总分工自动路由","session_id":%d,"mode":"total_division"}`, nID))
	newID := int64(res["session_id"].(float64))
	if newID == 0 || newID == nID || res["mode"] != modeTotalDivision ||
		res["channel"] != modeTotalDivision || res["partition"] != modeTotalDivision {
		t.Fatalf("admin auto route %+v", res)
	}
	msgID := int64(res["id"].(float64))
	_, chatList := apiStatus(t, srv.URL, "messages&channel=chat", "boss-token", "")
	if msgIDs(chatList)[msgID] != nil {
		t.Fatalf("auto-routed td message in chat list")
	}
	_, normalList := apiStatus(t, srv.URL, fmt.Sprintf("messages&session_id=%d", nID), "boss-token", "")
	if msgIDs(normalList)[msgID] != nil {
		t.Fatalf("auto-routed td message in normal session")
	}
	_, tdList := apiStatus(t, srv.URL, "messages&channel=total_division", "boss-token", "")
	if msgIDs(tdList)[msgID] == nil {
		t.Fatalf("auto-routed td message not in td list")
	}
	found := false
	for _, r := range tdSessions(t, srv.URL, "boss-token", "sessions&kind=total_division") {
		if int64(r["id"].(float64)) == newID {
			found = true
		}
	}
	if !found {
		t.Fatalf("auto-created td session not listed")
	}
	// 非 admin 总分工串普通仍 409，消息不落库
	before := len(db.Messages)
	if code, _ := apiStatus(t, srv.URL, "messages", "wolong-token",
		fmt.Sprintf(`{"body":"成员串总分工","session_id":%d,"mode":"total_division"}`, nID)); code != 409 {
		t.Fatalf("non-admin td into normal code=%d want 409", code)
	}
	if code, _ := apiStatus(t, srv.URL, "messages", "wolong-token",
		`{"body":"成员无会话串总分工","mode":"total_division"}`); code != 409 {
		t.Fatalf("non-admin td no session code=%d want 409", code)
	}
	if len(db.Messages) != before {
		t.Fatalf("rejected td message stored")
	}
	// admin 无会话显式总分工也自动建专属会话
	res = apiCall(t, srv, "messages", "boss-token", `{"body":"老板无会话总分工","mode":"total_division"}`)
	if int64(res["session_id"].(float64)) == 0 || res["channel"] != modeTotalDivision {
		t.Fatalf("admin td no session %+v", res)
	}
}

func TestChiefSplitRequestReusesTotalDivisionSession(t *testing.T) {
	srv := setupSSETest(t)
	s := apiCall(t, srv, "session_create", "boss-token", `{"kind":"total_division","title":"总分工专属"}`)["session"].(map[string]any)
	tdID := int64(s["id"].(float64))
	req := apiCall(t, srv, "chief_split_request", "boss-token",
		fmt.Sprintf(`{"body":"全员并行做天线","session_id":%d}`, tdID))
	if int64(req["session_id"].(float64)) != tdID {
		t.Fatalf("chief_split_request must reuse td session %+v", req)
	}
	splitID := int64(req["id"].(float64))
	reqMsgID := int64(req["message_id"].(float64))
	count := 0
	for _, r := range tdSessions(t, srv.URL, "boss-token", "sessions&kind=total_division") {
		if int64(r["id"].(float64)) == tdID {
			count++
		}
	}
	if count != 1 {
		t.Fatalf("td session duplicated count=%d", count)
	}
	_, tdList := apiStatus(t, srv.URL, "messages&channel=total_division", "boss-token", "")
	m := msgIDs(tdList)[reqMsgID]
	if m == nil || int64(m["split_id"].(float64)) != splitID ||
		!strings.Contains(fmt.Sprint(m["task_name"]), "全员并行做天线") ||
		!strings.Contains(fmt.Sprint(m["body"]), "【模式：总分工｜任务：有｜跟踪：是｜任务名：全员并行做天线】") {
		t.Fatalf("chief request message binding %+v", m)
	}
	_, chatList := apiStatus(t, srv.URL, "messages&channel=chat", "boss-token", "")
	if msgIDs(chatList)[reqMsgID] != nil {
		t.Fatalf("chief request leaked to chat")
	}
	// 成员在总分工会话回复自动挂进行中 chief split
	res := apiCall(t, srv, "messages", "wolong-token",
		fmt.Sprintf(`{"body":"收到，开始并行","session_id":%d}`, tdID))
	if int64(res["split_id"].(float64)) != splitID || res["has_task"] != true ||
		res["tracking"] != true || !strings.Contains(fmt.Sprint(res["task_name"]), "全员并行做天线") ||
		!strings.Contains(fmt.Sprint(res["reply_header"]), "模式：总分工｜任务：有｜跟踪：是") {
		t.Fatalf("td auto split binding %+v", res)
	}
}

func TestReplyHeaderRealBinding(t *testing.T) {
	srv := setupSSETest(t)
	// 伪造头+自报任务被服务器重写：无真实关联明确无
	res := apiCall(t, srv, "messages", "wolong-token",
		`{"body":"【模式：总分工｜任务：有｜跟踪：是｜任务名：假任务】\n我开始了","task_name":"假任务","has_task":true,"tracking":true}`)
	wantHead := "【模式：普通｜任务：无｜跟踪：否｜任务名：无】"
	if res["mode"] != "normal" || res["has_task"] != false || res["tracking"] != false ||
		res["task_name"] != "无" || !strings.Contains(fmt.Sprint(res["reply_header"]), wantHead) ||
		int64(res["task_id"].(float64)) != 0 || int64(res["split_id"].(float64)) != 0 ||
		res["approval_key"] != "" {
		t.Fatalf("forged header not corrected %+v", res)
	}
	_, list := apiStatus(t, srv.URL, "messages&channel=chat", "boss-token", "")
	m := msgIDs(list)[int64(res["id"].(float64))]
	if m == nil || !strings.HasPrefix(fmt.Sprint(m["body"]), "【消息状态】") ||
		strings.Contains(fmt.Sprint(m["body"]), "假任务】") || !strings.Contains(fmt.Sprint(m["reply_header"]), wantHead) {
		t.Fatalf("stored forged header %+v", m)
	}
	// 真 task_id：头与真实任务名一致
	created := apiCall(t, srv, "tasks", "boss-token", `{"title":"真实天线任务","assignees":[3]}`)
	taskID := int64(created["ids"].([]any)[0].(float64))
	res = apiCall(t, srv, "messages", "wolong-token",
		fmt.Sprintf(`{"body":"【模式：讨论｜任务：无｜跟踪：否｜任务名：无】\n天线任务进展","task_id":%d}`, taskID))
	wantHead = "【模式：普通｜任务：有｜跟踪：是｜任务名：真实天线任务】"
	if !strings.Contains(fmt.Sprint(res["reply_header"]), wantHead) || int64(res["task_id"].(float64)) != taskID ||
		res["task_name"] != "真实天线任务" || res["has_task"] != true {
		t.Fatalf("real task binding %+v", res)
	}
	_, list = apiStatus(t, srv.URL, "messages&channel=chat", "boss-token", "")
	m = msgIDs(list)[int64(res["id"].(float64))]
	if m == nil || !strings.HasPrefix(fmt.Sprint(m["body"]), "【消息状态】") ||
		int64(m["task_id"].(float64)) != taskID {
		t.Fatalf("stored real task header %+v", m)
	}
	// 假 task_id 拒绝；无关 task_id 拒绝；假 approval_key 拒绝
	before := len(db.Messages)
	if code, payload := apiStatus(t, srv.URL, "messages", "wolong-token",
		`{"body":"假挂","task_id":9999}`); code != 400 ||
		!strings.Contains(fmt.Sprint(payload), "task_id") {
		t.Fatalf("fake task code=%d payload=%v", code, payload)
	}
	other := apiCall(t, srv, "tasks", "boss-token", `{"title":"潘凤的任务","assignees":[8]}`)
	otherID := int64(other["ids"].([]any)[0].(float64))
	if code, _ := apiStatus(t, srv.URL, "messages", "wolong-token",
		fmt.Sprintf(`{"body":"无关挂","task_id":%d}`, otherID)); code != 409 {
		t.Fatalf("unrelated task code=%d want 409", code)
	}
	if code, _ := apiStatus(t, srv.URL, "messages", "wolong-token",
		`{"body":"假汇报挂","approval_key":"no-such-key"}`); code != 400 {
		t.Fatalf("fake approval code=%d want 400", code)
	}
	if len(db.Messages) != before {
		t.Fatalf("fake binding message stored")
	}
	// 真 approval_key（本人汇报）绑定真实事项名
	apiCall(t, srv, "report_submit", "wolong-token",
		`{"key":"hdr-1","title":"汇报事项甲","body":"结果"}`)
	res = apiCall(t, srv, "messages", "wolong-token",
		`{"body":"汇报事项补充","approval_key":"hdr-1"}`)
	if res["approval_key"] != "hdr-1" || res["task_name"] != "汇报事项甲" ||
		!strings.Contains(fmt.Sprint(res["reply_header"]), "任务名：汇报事项甲") {
		t.Fatalf("approval binding %+v", res)
	}
	// 总分工会话无进行中 split：如实无，不默认假装有任务
	td := apiCall(t, srv, "session_create", "boss-token", `{"kind":"total_division"}`)["session"].(map[string]any)
	tdID := int64(td["id"].(float64))
	res = apiCall(t, srv, "messages", "wolong-token",
		fmt.Sprintf(`{"body":"总分工里先说一句","session_id":%d}`, tdID))
	if !strings.Contains(fmt.Sprint(res["reply_header"]), "【模式：总分工｜任务：无｜跟踪：否｜任务名：无】") ||
		int64(res["split_id"].(float64)) != 0 || res["has_task"] != false {
		t.Fatalf("td no split must be honest none %+v", res)
	}
	// 提及回复自动关联原消息真实任务
	bossMsg := apiCall(t, srv, "messages", "boss-token",
		fmt.Sprintf(`{"body":"@卧龙 请汇报天线任务","task_id":%d}`, taskID))
	var mentionID int64
	for _, mn := range db.Mentions {
		if int64(num(mn["message_id"])) == int64(bossMsg["id"].(float64)) &&
			int64(num(mn["to_member_id"])) == 3 {
			mentionID = idOf(mn)
		}
	}
	if mentionID == 0 {
		t.Fatalf("mention for task message missing")
	}
	rep := apiCall(t, srv, "mention_reply", "wolong-token",
		fmt.Sprintf(`{"mention_id":%d,"body":"【模式：总分工｜任务：有｜跟踪：是｜任务名：假的】\n天线任务已完成一半"}`, mentionID))
	if int64(rep["task_id"].(float64)) != taskID || rep["task_name"] != "真实天线任务" ||
		!strings.Contains(fmt.Sprint(rep["reply_header"]), "【模式：普通｜任务：有｜跟踪：是｜任务名：真实天线任务】") {
		t.Fatalf("mention reply auto binding %+v", rep)
	}
	// 任务会话自动关联本人真实任务（不带 task_id）
	taskSess := apiCall(t, srv, "session_create", "boss-token", `{"kind":"task","title":"任务会话"}`)["session"].(map[string]any)
	tsID := int64(taskSess["id"].(float64))
	created2 := apiCall(t, srv, "tasks", "boss-token",
		fmt.Sprintf(`{"title":"任务会话里的活","assignees":[3],"session_id":%d}`, tsID))
	task2ID := int64(created2["ids"].([]any)[0].(float64))
	res = apiCall(t, srv, "messages", "wolong-token",
		fmt.Sprintf(`{"body":"任务会话汇报","session_id":%d}`, tsID))
	if int64(res["task_id"].(float64)) != task2ID || res["task_name"] != "任务会话里的活" {
		t.Fatalf("task session auto binding %+v", res)
	}
	// 规则说明回复头服务器生成+必须带 task_id
	found := false
	for _, r := range builtinRules {
		if r.Key == "reply-header-receipt" && strings.Contains(r.Body, "回复头由服务器") &&
			strings.Contains(r.Body, "必须带 task_id") {
			found = true
		}
	}
	if !found {
		t.Fatalf("reply header rule not updated")
	}
}
