package main

import (
	"fmt"
	"strings"
	"testing"
)

func msgIDs(payload map[string]any) map[int64]map[string]any {
	out := map[int64]map[string]any{}
	for _, x := range payload["messages"].([]any) {
		m := x.(map[string]any)
		out[int64(m["id"].(float64))] = m
	}
	return out
}

func TestSessionMentionsReplyNoCrossTalk(t *testing.T) {
	srv := setupSSETest(t)
	db.Members = append(db.Members, member(4, "凤雏", "member", "fengchu-token"))
	normalizeDB(&db)

	s1 := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"会话一"}`)["session"].(map[string]any)
	s2 := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"会话二"}`)["session"].(map[string]any)
	sid1, sid2 := int64(s1["id"].(float64)), int64(s2["id"].(float64))

	// 新建会话 @卧龙：只唤醒卧龙，mention 带 session_id
	res := apiCall(t, srv, "messages", "boss-token",
		fmt.Sprintf(`{"body":"@卧龙 会话一的问题","session_id":%d}`, sid1))
	if got := res["mentioned_member_ids"].([]any); len(got) != 1 || int64(got[0].(float64)) != 3 {
		t.Fatalf("@ in session must wake only wolong: %v", got)
	}
	if int64(res["session_id"].(float64)) != sid1 {
		t.Fatalf("send session_id %v want %d", res["session_id"], sid1)
	}
	var mnID int64
	for _, mn := range db.Mentions {
		if int64(num(mn["message_id"])) == int64(num(res["id"])) {
			mnID = idOf(mn)
			if int64(num(mn["session_id"])) != sid1 || mn["discussion"] == true {
				t.Fatalf("mention session wrong %+v", mn)
			}
		}
	}
	// 卧龙 inbox 看到 session_id + 该会话上下文，不含主群/会话二
	apiCall(t, srv, "messages", "boss-token", `{"body":"主群消息不应串入"}`)
	apiCall(t, srv, "messages", "boss-token",
		fmt.Sprintf(`{"body":"@凤雏 会话二的问题","session_id":%d}`, sid2))
	inbox := apiCall(t, srv, "my_inbox", "wolong-token", "")
	found := false
	for _, x := range inbox["mentions"].([]any) {
		m := x.(map[string]any)
		if int64(m["id"].(float64)) == mnID && int64(m["session_id"].(float64)) == sid1 {
			found = true
		}
	}
	if !found {
		t.Fatalf("inbox mention session missing %+v", inbox["mentions"])
	}
	ctxs := inbox["session_contexts"].([]any)
	if len(ctxs) != 1 || int64(ctxs[0].(map[string]any)["session_id"].(float64)) != sid1 {
		t.Fatalf("session_contexts %+v", ctxs)
	}
	ctxBody := fmt.Sprint(ctxs[0].(map[string]any)["messages"])
	if !strings.Contains(ctxBody, "会话一的问题") || strings.Contains(ctxBody, "主群消息") || strings.Contains(ctxBody, "会话二") {
		t.Fatalf("context cross-talk %s", ctxBody)
	}
	// mention_reply 回同一 session，主群/会话二不串
	rep := apiCall(t, srv, "mention_reply", "wolong-token",
		fmt.Sprintf(`{"mention_id":%d,"body":"会话一的回复"}`, mnID))
	if int64(rep["session_id"].(float64)) != sid1 {
		t.Fatalf("reply session %v want %d", rep["session_id"], sid1)
	}
	repID := int64(rep["id"].(float64))
	main := msgIDs(apiCall(t, srv, "messages&session_id=0", "boss-token", ""))
	if main[repID] != nil {
		t.Fatalf("session reply leaked to main")
	}
	// apiCall action 拼接不支持 &，用 apiStatus 查分区
	_, p1 := apiStatus(t, srv.URL, "messages&session_id="+fmt.Sprint(sid1), "boss-token", "")
	if msgIDs(p1)[repID] == nil {
		t.Fatalf("reply not in session1")
	}
	_, p2 := apiStatus(t, srv.URL, "messages&session_id="+fmt.Sprint(sid2), "boss-token", "")
	if msgIDs(p2)[repID] != nil {
		t.Fatalf("reply leaked to session2")
	}
	// 无@老板会话消息默认全员（助理+外部，与主群一致）；@所有人全员
	res3 := apiCall(t, srv, "messages", "boss-token",
		fmt.Sprintf(`{"body":"会话一无点名通知","session_id":%d}`, sid1))
	if len(res3["mentioned_member_ids"].([]any)) != 4 { // 助理卧龙凤雏潘凤
		t.Fatalf("boss no-@ default %v", res3["mentioned_member_ids"])
	}
	res4 := apiCall(t, srv, "messages", "boss-token",
		fmt.Sprintf(`{"body":"@所有人 会话一集合","session_id":%d}`, sid1))
	if len(res4["mentioned_member_ids"].([]any)) != 4 {
		t.Fatalf("@all %v", res4["mentioned_member_ids"])
	}
	// 无效会话不落主群
	if code, _ := apiStatus(t, srv.URL, "messages", "boss-token", `{"body":"x","session_id":9999}`); code != 404 {
		t.Fatalf("invalid session send code=%d want 404", code)
	}
	if code, _ := apiStatus(t, srv.URL, "messages&session_id=9999", "boss-token", ""); code != 404 {
		t.Fatalf("invalid session get code=%d want 404", code)
	}
}

func TestDiscussionPartitionAndLifecycle(t *testing.T) {
	srv := setupSSETest(t)
	wenchou := member(6, "文丑", "member", "wenchou-token")
	wenchou["duty"] = "官方连接·Jarvis转发"
	db.Members = append(db.Members,
		member(4, "凤雏", "member", "fengchu-token"),
		member(5, "颜良", "member", "yanliang-token"), wenchou)
	normalizeDB(&db)

	apiCall(t, srv, "messages", "boss-token", `{"body":"普通聊天一条"}`)
	res := apiCall(t, srv, "messages", "boss-token", `{"body":"/discuss 模拟安卓测试"}`)
	if res["discussion"] != true || res["discussion_status"] != "active" {
		t.Fatalf("discuss res %+v", res)
	}
	discSID := int64(res["session_id"].(float64))
	if discSID == 0 || len(res["mentioned_member_ids"].([]any)) != 6 {
		t.Fatalf("discuss session/targets %+v", res)
	}
	for _, mn := range db.Mentions {
		if int64(num(mn["message_id"])) == int64(num(res["id"])) &&
			(int64(num(mn["session_id"])) != discSID || mn["discussion"] != true) {
			t.Fatalf("discuss mention partition %+v", mn)
		}
	}
	discMsgID := int64(num(res["id"]))
	// 分区：默认/普通不混讨论，discussion=1 只讨论，session 精确
	_, def := apiStatus(t, srv.URL, "messages", "boss-token", "")
	if msgIDs(def)[discMsgID] != nil {
		t.Fatalf("discussion leaked to ordinary")
	}
	_, onlyDisc := apiStatus(t, srv.URL, "messages&discussion=1", "boss-token", "")
	if msgIDs(onlyDisc)[discMsgID] == nil {
		t.Fatalf("discussion filter missing")
	}
	for _, m := range msgIDs(onlyDisc) {
		if m["discussion"] != true {
			t.Fatalf("ordinary leaked to discussion %+v", m)
		}
	}
	if onlyDisc["active_discussion"] == nil {
		t.Fatalf("active_discussion missing")
	}
	// 成员讨论回复回讨论分区，普通不混
	var mnID int64
	for _, mn := range db.Mentions {
		if int64(num(mn["to_member_id"])) == 3 && strOf(mn, "trigger_type") == "discussion" {
			mnID = idOf(mn)
		}
	}
	rep := apiCall(t, srv, "mention_reply", "wolong-token",
		fmt.Sprintf(`{"mention_id":%d,"body":"卧龙讨论回复，提到凤雏颜良也不自动唤醒"}`, mnID))
	if rep["discussion"] != true || int64(rep["session_id"].(float64)) != discSID {
		t.Fatalf("discuss reply partition %+v", rep)
	}
	if len(rep["mentioned_member_ids"].([]any)) != 0 {
		t.Fatalf("discussion reply name-mentions must not wake: %v", rep["mentioned_member_ids"])
	}
	_, def2 := apiStatus(t, srv.URL, "messages", "boss-token", "")
	if msgIDs(def2)[int64(num(rep["id"]))] != nil {
		t.Fatalf("discussion reply leaked to ordinary")
	}
	// 批准结束讨论：状态清楚、不唤醒、批准消息在讨论分区
	appr := apiCall(t, srv, "messages", "boss-token", `{"body":"【批准通过】按结论执行"}`)
	if appr["discussion"] != true || appr["discussion_status"] != "approved" ||
		int64(appr["session_id"].(float64)) != discSID {
		t.Fatalf("approve partition %+v", appr)
	}
	sess := apiCall(t, srv, "sessions&kind=discussion", "boss-token", "")
	found := false
	for _, x := range sess["sessions"].([]any) {
		s := x.(map[string]any)
		if int64(s["id"].(float64)) == discSID && s["status"] == "approved" {
			found = true
		}
	}
	if !found {
		t.Fatalf("discussion session status %+v", sess["sessions"])
	}
	_, after := apiStatus(t, srv.URL, "messages&discussion=1", "boss-token", "")
	if after["active_discussion"] != nil {
		t.Fatalf("active discussion must end after approve: %v", after["active_discussion"])
	}
	if msgIDs(after)[int64(num(appr["id"]))] == nil {
		t.Fatalf("approve msg not in discussion partition")
	}
}

func TestChannelPartitionAndOverview(t *testing.T) {
	srv := setupSSETest(t)
	chat := apiCall(t, srv, "messages", "boss-token", `{"body":"老板要求：做个测试"}`)
	if chat["channel"] != "chat" {
		t.Fatalf("chat channel %+v", chat)
	}
	rep := apiCall(t, srv, "messages", "wolong-token", `{"body":"【验收汇总】最终结果已出"}`)
	if rep["channel"] != "report" {
		t.Fatalf("report channel %+v", rep)
	}
	rep2 := apiCall(t, srv, "messages", "wolong-token", `{"body":"显式汇报一条","channel":"report"}`)
	disc := apiCall(t, srv, "messages", "boss-token", `{"body":"/discuss 内部讨论话题"}`)
	if disc["channel"] != "discussion" {
		t.Fatalf("disc channel %+v", disc)
	}
	// 讨论过程带汇报字样也不进汇报
	var mnID int64
	for _, mn := range db.Mentions {
		if int64(num(mn["to_member_id"])) == 3 && strOf(mn, "trigger_type") == "discussion" {
			mnID = idOf(mn)
		}
	}
	drep := apiCall(t, srv, "mention_reply", "wolong-token",
		fmt.Sprintf(`{"mention_id":%d,"body":"讨论中提到验收汇总也不算汇报","channel":"report"}`, mnID))
	if drep["channel"] != "discussion" {
		t.Fatalf("discussion process must not be report %+v", drep)
	}
	_, reports := apiStatus(t, srv.URL, "messages&channel=report", "boss-token", "")
	rids := msgIDs(reports)
	if rids[int64(num(rep["id"]))] == nil || rids[int64(num(rep2["id"]))] == nil ||
		rids[int64(num(drep["id"]))] != nil || rids[int64(num(chat["id"]))] != nil {
		t.Fatalf("report partition wrong %v", rids)
	}
	_, chats := apiStatus(t, srv.URL, "messages&channel=chat", "boss-token", "")
	if msgIDs(chats)[int64(num(chat["id"]))] == nil || msgIDs(chats)[int64(num(rep["id"]))] != nil {
		t.Fatalf("chat partition wrong")
	}
	ov := apiCall(t, srv, "overview", "boss-token", "")
	if ov["active_discussion"] == nil {
		t.Fatalf("overview discussion missing")
	}
	cc := ov["channel_counts"].(map[string]any)
	if cc["report"].(float64) < 2 || cc["discussion"].(float64) < 2 || cc["chat"].(float64) < 1 {
		t.Fatalf("channel counts %v", cc)
	}
	if len(ov["latest_reports"].([]any)) == 0 || len(ov["members"].([]any)) == 0 {
		t.Fatalf("overview reports/members %+v", ov)
	}
	// pending mentions 可见谁还没回讨论
	foundPending := false
	for _, x := range ov["members"].([]any) {
		m := x.(map[string]any)
		if m["pending_mentions"].(float64) > 0 {
			foundPending = true
		}
	}
	if !foundPending {
		t.Fatalf("overview pending missing %+v", ov["members"])
	}
}

func TestSessionDeleteAndGeneralStats(t *testing.T) {
	srv := setupSSETest(t)
	apiCall(t, srv, "messages", "boss-token", `{"body":"总聊天一条"}`)
	s := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"待删项目"}`)["session"].(map[string]any)
	sid := int64(s["id"].(float64))
	apiCall(t, srv, "messages", "boss-token", fmt.Sprintf(`{"body":"项目一条","session_id":%d}`, sid))
	list := apiCall(t, srv, "sessions", "boss-token", "")["sessions"].([]any)
	foundGeneral := false
	for _, x := range list {
		m := x.(map[string]any)
		if int64(m["id"].(float64)) == 0 && m["kind"] == "chat" {
			foundGeneral = true
			if m["is_general"] != true || int64(m["item_count"].(float64)) < 1 || m["updated_at"] == nil {
				t.Fatalf("general stats %+v", m)
			}
		}
	}
	if !foundGeneral {
		t.Fatal("general missing")
	}
	if code, _ := apiStatus(t, srv.URL, "session_delete", "boss-token", `{"id":0}`); code != 400 {
		t.Fatalf("delete general code %d", code)
	}
	if code, _ := apiStatus(t, srv.URL, "session_delete", "wolong-token", fmt.Sprintf(`{"id":%d}`, sid)); code != 403 {
		t.Fatalf("member delete code %d", code)
	}
	apiCall(t, srv, "session_delete", "boss-token", fmt.Sprintf(`{"id":%d}`, sid))
	for _, x := range db.Sessions {
		if idOf(x) == sid {
			t.Fatal("session resurrect")
		}
	}
	for _, x := range db.Messages {
		if int64(num(x["session_id"])) == sid {
			t.Fatal("message remains")
		}
	}
}
