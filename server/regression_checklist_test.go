package main

// 服务器侧全功能回归清单（跑 go vet + go test ./... 两遍）：
//   隔离     TestTotalDivision* / TestSessionMentionsReplyNoCrossTalk /
//            TestDiscussionPartitionAndLifecycle / TestProjectParallelDiscussionIsolation /
//            TestChannelPartitionAndOverview / TestChiefSplitModeFlow
//   发送     TestSessionMentionsReplyNoCrossTalk / TestMentionAutoCloseOnSubstantiveReply /
//            TestSSEAuthPresencePushDisconnectReplayIsolation（推送/重放/鉴权）
//   回复头   TestReplyHeaderRealBinding / TestModeIsolationReplyHeaderPure /
//            TestReceiptOverdueReminderAndMessageHeader
//   批准回执 TestApprovalReceiptClosedLoop / TestReceiptOverdueReminderAndMessageHeader
//   待拍板   TestBossDecisionRecordMainChatSync / TestLevelGateAssistantOrdinaryAndMajor /
//            TestStructuredApprovalChainCompletedAndPermissions / 本文件 overview 冒烟
//   汇报     TestReportSubmitChainQueueAndReject / TestApprovalTextCompatAndDeviationJudgment /
//            TestAwaitingReasonSupplement / TestEscalationAfterTenMinutes
//   项目     TestProjectParallelDiscussionIsolation / TestSessionDeleteAndGeneralStats /
//            TestProjectTaskModeRule / 本文件项目冒烟
//   成员     TestPresenceControlWakeOfflineAck / TestSSE* / 本文件增删改冒烟
//   文件     本文件 upload_file/files/download_file（含总分工会话隔离）
//   在线更新 TestUpdatesPublishAndRead（发布鉴权/读取/降级与坏包拒绝）
//   语音     TestAsrPrivilegedConsumer / 本文件 xiaozhi status/cmd 冒烟
// 未测（需真机/外部环境，服务器单测测不了）：手机真机安装覆盖与在线更新下载安装、
// 真实语音录音识别质量与手机端播放、SSE 在真机后台保活、Windows 窗口/托盘、
// 真实网络下多线路切换。以上不得以本清单冒充真机验证。

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"mime/multipart"
	"net/http"
	"strings"
	"testing"
)

func TestRegressionChecklistMembersFileProjectVoice(t *testing.T) {
	srv := setupSSETest(t)

	t.Run("成员增删改与权限", func(t *testing.T) {
		m := apiCall(t, srv, "members", "boss-token", "")
		if len(m["members"].([]any)) != 4 {
			t.Fatalf("members %+v", m["members"])
		}
		if code, _ := apiStatus(t, srv.URL, "admin_add_member", "wolong-token", `{"name":"新人"}`); code != 403 {
			t.Fatalf("non-admin add member code=%d want 403", code)
		}
		added := apiCall(t, srv, "admin_add_member", "boss-token", `{"name":"新人","duty":"测试"}`)
		newID := int64(added["member"].(map[string]any)["id"].(float64))
		apiCall(t, srv, "rename_member", "boss-token",
			fmt.Sprintf(`{"id":%d,"name":"新人改名"}`, newID))
		if code, _ := apiStatus(t, srv.URL, "admin_remove_member", "boss-token", `{"id":1}`); code != 403 {
			t.Fatalf("remove boss code=%d want 403", code)
		}
		apiCall(t, srv, "admin_remove_member", "boss-token", fmt.Sprintf(`{"id":%d}`, newID))
		m = apiCall(t, srv, "members", "boss-token", "")
		if len(m["members"].([]any)) != 4 {
			t.Fatalf("members after remove %+v", m["members"])
		}
	})

	t.Run("项目会话与汇报待拍板冒烟", func(t *testing.T) {
		p := apiCall(t, srv, "session_create", "boss-token", `{"kind":"chat","title":"回归项目"}`)["session"].(map[string]any)
		pid := int64(p["id"].(float64))
		apiCall(t, srv, "messages", "boss-token",
			fmt.Sprintf(`{"body":"项目消息","session_id":%d}`, pid))
		found := false
		for _, r := range tdSessions(t, srv.URL, "boss-token", "sessions&kind=chat") {
			if int64(r["id"].(float64)) == pid {
				found = true
			}
		}
		if !found {
			t.Fatalf("project session not listed")
		}
		apiCall(t, srv, "report_submit", "wolong-token",
			fmt.Sprintf(`{"key":"reg-1","title":"回归汇报","body":"结果","session_id":%d}`, pid))
		ov := apiCall(t, srv, "overview", "boss-token", "")
		if ov["approval_counts"] == nil || ov["boss_pending"] == nil {
			t.Fatalf("overview pending fields %+v", ov)
		}
		apps := apiCall(t, srv, "approvals", "boss-token", "")
		if !strings.Contains(fmt.Sprint(apps), "reg-1") {
			t.Fatalf("approvals missing reg-1 %+v", apps)
		}
	})

	t.Run("文件上传列表下载与总分工隔离", func(t *testing.T) {
		td := apiCall(t, srv, "session_create", "boss-token", `{"kind":"total_division"}`)["session"].(map[string]any)
		tdID := int64(td["id"].(float64))
		var buf bytes.Buffer
		mw := multipart.NewWriter(&buf)
		fw, _ := mw.CreateFormFile("file", "回归.txt")
		fw.Write([]byte("hello-regression"))
		mw.WriteField("session_id", fmt.Sprint(tdID))
		mw.WriteField("note", "总分工文件")
		mw.Close()
		req, _ := http.NewRequest("POST", srv.URL+"/taskgroup/api.php?action=upload_file", &buf)
		req.Header.Set("Authorization", "Bearer wolong-token")
		req.Header.Set("Content-Type", mw.FormDataContentType())
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		var up map[string]any
		json.NewDecoder(resp.Body).Decode(&up)
		if resp.StatusCode != 200 || up["channel"] != modeTotalDivision ||
			up["mode"] != modeTotalDivision || int64(up["session_id"].(float64)) != tdID {
			t.Fatalf("upload td file code=%d %+v", resp.StatusCode, up)
		}
		fileID := int64(up["file"].(map[string]any)["id"].(float64))
		files := apiCall(t, srv, "files", "boss-token", "")
		if !strings.Contains(fmt.Sprint(files), "回归.txt") {
			t.Fatalf("files list %+v", files)
		}
		// 文件消息只在总分工 channel，不串普通
		msgID := int64(up["message_id"].(float64))
		_, tdList := apiStatus(t, srv.URL, "messages&channel=total_division", "boss-token", "")
		if msgIDs(tdList)[msgID] == nil {
			t.Fatalf("file message not in td channel")
		}
		_, chatList := apiStatus(t, srv.URL, "messages&channel=chat", "boss-token", "")
		if msgIDs(chatList)[msgID] != nil {
			t.Fatalf("file message leaked to chat")
		}
		// 带成员令牌下载内容一致；无令牌无 key 不能下载
		req, _ = http.NewRequest("GET",
			fmt.Sprintf("%s/taskgroup/api.php?action=download_file&id=%d", srv.URL, fileID), nil)
		req.Header.Set("Authorization", "Bearer boss-token")
		resp2, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		body, _ := io.ReadAll(resp2.Body)
		resp2.Body.Close()
		if resp2.StatusCode != 200 || string(body) != "hello-regression" {
			t.Fatalf("download code=%d body=%s", resp2.StatusCode, body)
		}
		resp3, err := http.Get(fmt.Sprintf("%s/taskgroup/api.php?action=download_file&id=%d", srv.URL, fileID))
		if err != nil {
			t.Fatal(err)
		}
		resp3.Body.Close()
		if resp3.StatusCode == 200 {
			t.Fatalf("download without auth must fail")
		}
	})

	t.Run("语音接口冒烟", func(t *testing.T) {
		code, m := xzCall(t, srv, "status", "phone-token-aaaaaaa1", `{}`)
		if code != 200 || m["ok"] != true {
			t.Fatalf("xz status code=%d %+v", code, m)
		}
		code, m = xzCall(t, srv, "cmd", "phone-token-aaaaaaa1", `{"name":"ping","wait":0}`)
		if code != 200 || m["status"] != "pending" {
			t.Fatalf("xz cmd code=%d %+v", code, m)
		}
	})
}
