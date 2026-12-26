package main

import (
	"bytes"
	"fmt"
	"mime/multipart"
	"net/http"
	"testing"
)

func TestGroupChatsEnsureAndPermissions(t *testing.T) {
	srv := setupSSETest(t)
	list := apiCall(t, srv, "sessions&kind=chat", "boss-token", "")["sessions"].([]any)
	var techID, testID int64
	for _, x := range list {
		s := x.(map[string]any)
		if s["group_scope"] == "tech" {
			techID = int64(num(s["id"]))
			if s["title"] != "技术组" || s["leader"] != "卧龙" {
				t.Fatalf("tech %+v", s)
			}
		}
		if s["group_scope"] == "test" {
			testID = int64(num(s["id"]))
		}
	}
	if techID == 0 || testID == 0 {
		t.Fatalf("group sessions missing tech=%d test=%d", techID, testID)
	}
	// 幂等：再列不重复建
	list2 := apiCall(t, srv, "sessions&kind=chat", "boss-token", "")["sessions"].([]any)
	n := 0
	for _, x := range list2 {
		if x.(map[string]any)["group_scope"] != nil {
			n++
		}
	}
	if n != 2 {
		t.Fatalf("group count=%d want 2", n)
	}
	// 卧龙可发技术组，潘凤不可发技术组（403），老板可发
	if code, _ := apiStatus(t, srv.URL, "send", "wolong-token", fmt.Sprintf(`{"body":"技术组讨论","session_id":%d}`, techID)); code != 200 {
		t.Fatalf("wolong tech code=%d", code)
	}
	if code, _ := apiStatus(t, srv.URL, "send", "panfeng-token", fmt.Sprintf(`{"body":"串组","session_id":%d}`, techID)); code != 403 {
		t.Fatalf("panfeng tech code=%d want 403", code)
	}
	if code, _ := apiStatus(t, srv.URL, "send", "boss-token", fmt.Sprintf(`{"body":"老板派任务","session_id":%d}`, testID)); code != 200 {
		t.Fatalf("boss test code=%d", code)
	}
	rules := apiCall(t, srv, "rules", "wolong-token", "")
	if builtinEntry(t, rules, "group-chats")["title"] != "分组群聊" {
		t.Fatalf("rule missing")
	}
}

func TestGroupChatsIsolationPinnedRules(t *testing.T) {
	srv := setupSSETest(t)
	db.Members = append(db.Members,
		member(4, "凤雏", "member", "fengchu-token"),
		member(9, "马超", "member", "machao-token"))
	list := apiCall(t, srv, "sessions&kind=chat", "boss-token", "")["sessions"].([]any)
	// 置顶顺序：总聊天、技术组、测试组
	if len(list) < 3 || list[0].(map[string]any)["title"] != "总聊天" ||
		list[1].(map[string]any)["group_scope"] != "tech" ||
		list[2].(map[string]any)["group_scope"] != "test" {
		t.Fatalf("pinned order %+v", list)
	}
	tech := list[1].(map[string]any)
	techID := int64(num(tech["id"]))
	testID := int64(num(list[2].(map[string]any)["id"]))
	if tech["pinned"] != true || num(tech["pin_order"]) != 1 || tech["protected"] != true {
		t.Fatalf("tech pin/protect %+v", tech)
	}
	names := fmt.Sprint(tech["member_names"])
	if !containsAll(names, "老板", "助理", "卧龙", "凤雏") {
		t.Fatalf("member_names incomplete %s", names)
	}
	// 卧龙发技术组带 @所有人：只唤醒本组（凤雏），不唤醒潘凤/马超
	resp := apiCall(t, srv, "send", "wolong-token",
		fmt.Sprintf(`{"body":"@所有人 技术组内部讨论","session_id":%d}`, techID))
	wake := fmt.Sprint(resp["wake_names"])
	if containsAll(wake, "潘凤") || containsAll(wake, "马超") {
		t.Fatalf("cross-group wake %s", wake)
	}
	// 跨组读：潘凤读技术组 403；无过滤列表不混入技术组消息
	if code, _ := apiStatus(t, srv.URL, fmt.Sprintf("messages&session_id=%d", techID), "panfeng-token", ""); code != 403 {
		t.Fatalf("panfeng read tech code=%d want 403", code)
	}
	msgs := apiCall(t, srv, "messages", "panfeng-token", "")["messages"].([]any)
	for _, x := range msgs {
		if int64(num(x.(map[string]any)["session_id"])) == techID {
			t.Fatalf("cross-group message leaked %+v", x)
		}
	}
	// 跨组会话列表不可见；凤雏两组都可见
	plist := apiCall(t, srv, "sessions&kind=chat", "panfeng-token", "")["sessions"].([]any)
	for _, x := range plist {
		if x.(map[string]any)["group_scope"] == "tech" {
			t.Fatalf("tech session leaked to panfeng")
		}
	}
	flist := apiCall(t, srv, "sessions&kind=chat", "fengchu-token", "")["sessions"].([]any)
	seen := map[string]bool{}
	for _, x := range flist {
		if g, ok := x.(map[string]any)["group_scope"].(string); ok {
			seen[g] = true
		}
	}
	if !seen["tech"] || !seen["test"] {
		t.Fatalf("fengchu should see both groups %v", seen)
	}
	// 老板在测试组无点名：只唤醒测试组（潘凤/马超/凤雏），不唤醒卧龙
	resp = apiCall(t, srv, "send", "boss-token",
		fmt.Sprintf(`{"body":"测试组开始验证","session_id":%d}`, testID))
	if containsAll(fmt.Sprint(resp["wake_names"]), "卧龙") {
		t.Fatalf("boss group wake leaked %v", resp["wake_names"])
	}
	// 跨组上传：潘凤向技术组上传 403，本组卧龙可上传
	upload := func(token string, sid int64) int {
		var buf bytes.Buffer
		mw := multipart.NewWriter(&buf)
		fw, _ := mw.CreateFormFile("file", "组内.txt")
		fw.Write([]byte("group-file"))
		mw.WriteField("session_id", fmt.Sprint(sid))
		mw.Close()
		req, _ := http.NewRequest("POST", srv.URL+"/taskgroup/api.php?action=upload_file", &buf)
		req.Header.Set("Authorization", "Bearer "+token)
		req.Header.Set("Content-Type", mw.FormDataContentType())
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		return resp.StatusCode
	}
	if code := upload("panfeng-token", techID); code != 403 {
		t.Fatalf("cross-group upload code=%d want 403", code)
	}
	if code := upload("wolong-token", techID); code != 200 {
		t.Fatalf("in-group upload code=%d want 200", code)
	}
	// 固定分组不可删；停止文本不关闭分组
	if code, _ := apiStatus(t, srv.URL, "session_delete", "boss-token",
		fmt.Sprintf(`{"id":%d}`, techID)); code != 400 {
		t.Fatalf("delete group code=%d want 400", code)
	}
	apiCall(t, srv, "send", "wolong-token",
		fmt.Sprintf(`{"body":"停止全部对话","session_id":%d}`, techID))
	after := apiCall(t, srv, "sessions&kind=chat", "boss-token", "")["sessions"].([]any)
	for _, x := range after {
		s := x.(map[string]any)
		if s["group_scope"] == "tech" && s["status"] != "active" {
			t.Fatalf("group closed by stop text %+v", s)
		}
	}
	// 规则清理：无总群闲聊冲突表述，批准链含子龙马超
	rules := apiCall(t, srv, "rules", "wolong-token", "")
	free := builtinEntry(t, rules, "free-chat")["body"].(string)
	if containsAll(free, "在总聊天互相") || !containsAll(free, "自己归属群") {
		t.Fatalf("free chat rule conflict %s", free)
	}
	div := builtinEntry(t, rules, "division-reporting")["body"].(string)
	if !containsAll(div, "子龙", "马超", "潘凤组长") {
		t.Fatalf("division rule outdated")
	}
	// ensure 幂等不重复标记 changed（不每次写盘）
	ctx := &tgCtx{d: &db, me: db.Members[0]}
	if ctx.ensureGroupSessions() {
		t.Fatalf("ensure should be no-op when unchanged")
	}
}

func containsAll(s string, subs ...string) bool {
	for _, sub := range subs {
		found := false
		for i := 0; i+len(sub) <= len(s); i++ {
			if s[i:i+len(sub)] == sub {
				found = true
				break
			}
		}
		if !found {
			return false
		}
	}
	return true
}

func TestGroupCrossApprovalRerouteAndCleanup(t *testing.T) {
	srv := setupSSETest(t)
	db.Members = append(db.Members, member(5, "颜良", "member", "yanliang-token"))
	list := apiCall(t, srv, "sessions&kind=chat", "boss-token", "")["sessions"].([]any)
	var techID, testID int64
	for _, x := range list {
		s := x.(map[string]any)
		if s["group_scope"] == "tech" {
			techID = int64(num(s["id"]))
		}
		if s["group_scope"] == "test" {
			testID = int64(num(s["id"]))
		}
	}
	// 跨组 report_submit 直接 403（颜良技术组员上报到测试组）
	if code, _ := apiStatus(t, srv.URL, "report_submit", "yanliang-token",
		fmt.Sprintf(`{"key":"cross-1","title":"串组上报","session_id":%d}`, testID)); code != 403 {
		t.Fatalf("cross report_submit code=%d want 403", code)
	}
	// 历史跨组消息+提及：ensure 时迁回总聊天
	db.Messages = append(db.Messages, map[string]any{"id": int64(9001), "member_id": int64(5),
		"session_id": testID, "project_id": testID, "channel": "chat", "body": "历史串组", "created_at": nowBj()})
	db.Mentions = append(db.Mentions, map[string]any{"id": int64(9002), "message_id": int64(9001),
		"to_member_id": int64(5), "session_id": testID, "status": "pending", "must_reply": int64(1), "created_at": nowBj()})
	ctx := &tgCtx{d: &db, me: db.Members[0]}
	if !ctx.ensureGroupSessions() {
		t.Fatalf("cleanup should mark changed")
	}
	for _, m := range db.Messages {
		if idOf(m) == 9001 && int64(num(m["session_id"])) != 0 {
			t.Fatalf("cross message not moved %+v", m)
		}
	}
	for _, mn := range db.Mentions {
		if idOf(mn) == 9002 && int64(num(mn["session_id"])) != 0 {
			t.Fatalf("cross mention not moved %+v", mn)
		}
	}
	// 回执/批准结构化消息：跨组发送人改落总聊天，本组发送人留在本组
	yanliang := ctx.memberByID(5)
	if got := ctx.approvalSessionFor(yanliang, testID); got != 0 {
		t.Fatalf("approvalSessionFor cross=%d want 0", got)
	}
	if got := ctx.approvalSessionFor(yanliang, techID); got != techID {
		t.Fatalf("approvalSessionFor in-group=%d want %d", got, techID)
	}
	mid := ctx.postApprovalMessage(yanliang, "回执", testID)
	for _, m := range db.Messages {
		if idOf(m) == mid && int64(num(m["session_id"])) != 0 {
			t.Fatalf("postApprovalMessage leaked to test group %+v", m)
		}
	}
	// 同消息同人双 trigger 只建一条提及
	before := len(db.Mentions)
	ctx.addApprovalMention(db.Members[1], yanliang, "回馈", 0, mid, "approval_receipt_feedback")
	ctx.addApprovalMention(db.Members[1], yanliang, "回馈", 0, mid, "approval_receipt_feedback_cc")
	if len(db.Mentions) != before+1 {
		t.Fatalf("duplicate approval mention created")
	}
}

func TestMessageStatusGroupLabelAndNoCrossGroupMerge(t *testing.T) {
	srv := setupSSETest(t)
	list := apiCall(t, srv, "sessions&kind=chat", "boss-token", "")["sessions"].([]any)
	var techID, testID int64
	for _, x := range list {
		s := x.(map[string]any)
		if s["group_scope"] == "tech" {
			techID = int64(num(s["id"]))
		}
		if s["group_scope"] == "test" {
			testID = int64(num(s["id"]))
		}
	}
	r1 := apiCall(t, srv, "send", "boss-token", `{"body":"总群通知"}`)
	if r1["group_label"] != "总群" || !containsAll(fmt.Sprint(r1["reply_header"]), "所在群：总群") {
		t.Fatalf("total label %+v", r1)
	}
	r2 := apiCall(t, srv, "send", "wolong-token", fmt.Sprintf(`{"body":"技术组进度","session_id":%d}`, techID))
	if r2["group_label"] != "技术组" || !containsAll(fmt.Sprint(r2["reply_header"]), "所在群：技术组") {
		t.Fatalf("tech label %+v", r2)
	}
	r3 := apiCall(t, srv, "send", "panfeng-token", fmt.Sprintf(`{"body":"测试组进度","session_id":%d}`, testID))
	if r3["group_label"] != "测试组" || !containsAll(fmt.Sprint(r3["reply_header"]), "所在群：测试组") {
		t.Fatalf("test label %+v", r3)
	}
	rules := apiCall(t, srv, "rules", "wolong-token", "")
	body := builtinEntry(t, rules, "reply-format-status")["body"].(string)
	if !containsAll(body, "所在群", "严格对应群回复", "跨群") {
		t.Fatalf("rule missing group strict")
	}
}
