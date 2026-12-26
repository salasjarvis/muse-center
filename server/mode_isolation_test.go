package main

import (
	"strings"
	"testing"
	"time"
)

func TestModeIsolationReplyHeaderPure(t *testing.T) {
	if normalizeMode("chief") != modeTotalDivision || normalizeMode("总分工") != modeTotalDivision {
		t.Fatal("chief alias must map total_division")
	}
	if partitionForMode(modeTotalDivision) == partitionForMode("normal") ||
		partitionForMode(modeTotalDivision) == partitionForMode("discuss") {
		t.Fatal("total division partition must be isolated")
	}
	head := replyHeaderText(modeTotalDivision, "语音控制", true, true)
	if head != "【模式：总分工｜任务：有｜跟踪：是｜任务名：语音控制】" {
		t.Fatalf("head=%s", head)
	}
	body := ensureReplyHeader("开始执行", "normal", "", false, false)
	if !hasReplyHeader(body) || !strings.Contains(body, "任务：无") ||
		!strings.Contains(body, "跟踪：否") || !strings.Contains(body, "任务名：无") {
		t.Fatalf("auto header %s", body)
	}
	// 模式写错校正且不叠头
	body = ensureReplyHeader("【模式：普通｜任务：有｜跟踪：是｜任务名：x】\n内容",
		modeTotalDivision, "总分工任务", true, true)
	if strings.Count(body, "【模式：") != 1 || !strings.Contains(body, "模式：总分工") {
		t.Fatalf("correct header %s", body)
	}
	// 总分工显式发普通会话拒绝；总分工会话强制总分工
	if _, err := resolveMessageMode(map[string]any{"mode": "total_division"},
		map[string]any{"kind": "chat"}, false); err == "" {
		t.Fatal("total division into normal session must reject")
	}
	m, err := resolveMessageMode(map[string]any{"mode": "normal"},
		map[string]any{"kind": modeTotalDivision}, false)
	if err != "" || m != modeTotalDivision {
		t.Fatalf("force total %s %s", m, err)
	}
}

func TestApprovalReceiptClosedLoop(t *testing.T) {
	srv := setupSSETest(t)
	db.Members = append(db.Members,
		member(4, "凤雏", "member", "fengchu-token"),
		member(5, "颜良", "member", "yanliang-token"))
	normalizeDB(&db)
	apiCall(t, srv, "report_submit", "yanliang-token",
		`{"key":"rcpt-1","title":"回执事项","body":"结果","mode":"total_division","task_name":"回执事项"}`)
	a := approvalOf(t, apiCall(t, srv, "approval_decide", "wolong-token",
		`{"key":"rcpt-1","decision":"approve","reason":"证据齐"}`))
	if a["receipt_status"] != "pending_ack" || a["receipt_required"] != true ||
		a["receipt_by_name"] != "颜良" || a["mode"] != modeTotalDivision {
		t.Fatalf("receipt start %+v", a)
	}
	// 被批准人队列有它，别人不能回馈
	q := apiCall(t, srv, "my_receipt_queue", "yanliang-token", "")
	if q["count"].(float64) != 1 {
		t.Fatalf("receipt queue %+v", q)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_receipt", "fengchu-token",
		`{"key":"rcpt-1","stage":"acknowledged"}`); code != 403 {
		t.Fatalf("others receipt code=%d want 403", code)
	}
	// 已收到→已执行→已完成，倒退拒绝
	a = approvalOf(t, apiCall(t, srv, "approval_receipt", "yanliang-token",
		`{"key":"rcpt-1","stage":"acknowledged"}`))
	if a["receipt_status"] != "acknowledged" || a["receipt_ack_at"] == nil {
		t.Fatalf("ack %+v", a)
	}
	a = approvalOf(t, apiCall(t, srv, "approval_receipt", "yanliang-token",
		`{"key":"rcpt-1","stage":"executing"}`))
	if a["receipt_status"] != "executing" || a["execution_status"] != "executing" {
		t.Fatalf("executing %+v", a)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_receipt", "yanliang-token",
		`{"key":"rcpt-1","stage":"acknowledged"}`); code != 409 {
		t.Fatalf("backwards code=%d want 409", code)
	}
	a = approvalOf(t, apiCall(t, srv, "approval_receipt", "yanliang-token",
		`{"key":"rcpt-1","stage":"completed"}`))
	if a["receipt_status"] != "completed" || a["receipt_completed_at"] == nil {
		t.Fatalf("completed %+v", a)
	}
	q = apiCall(t, srv, "my_receipt_queue", "yanliang-token", "")
	if q["count"].(float64) != 0 {
		t.Fatalf("receipt queue after done %+v", q)
	}
}

func TestReceiptOverdueReminderAndMessageHeader(t *testing.T) {
	srv := setupSSETest(t)
	db.Members = append(db.Members, member(5, "颜良", "member", "yanliang-token"))
	normalizeDB(&db)
	// 普通消息自动补回复头
	msg := apiCall(t, srv, "messages", "yanliang-token", `{"body":"我开始了"}`)
	if msg["mode"] != "normal" || msg["reply_header"] == nil {
		t.Fatalf("msg header fields %+v", msg)
	}
	list := apiCall(t, srv, "messages", "boss-token", "")
	msgs := list["messages"].([]any)
	last := msgs[len(msgs)-1].(map[string]any)
	if !hasReplyHeader(last["body"].(string)) {
		t.Fatalf("stored body missing header: %v", last["body"])
	}
	// 总分工消息不混普通列表（无 session 时拒绝串发已在纯逻辑测；这里测 channel 过滤）
	apiCall(t, srv, "report_submit", "yanliang-token",
		`{"key":"rcpt-2","title":"超时回执","body":"结果"}`)
	apiCall(t, srv, "approval_decide", "wolong-token",
		`{"key":"rcpt-2","decision":"reject","reason":"证据不足"}`)
	// 人为拨到超时，队列读取触发提醒且不重复刷
	for _, r := range db.Approvals {
		if strOf(r, "key") == "rcpt-2" {
			r["receipt_deadline_at"] = time.Now().Add(-time.Minute).Format("2006-01-02 15:04:05")
			if !receiptOverdue(r) {
				t.Fatal("should overdue")
			}
		}
	}
	before := len(db.Messages)
	apiCall(t, srv, "my_approval_queue", "yanliang-token", "")
	if len(db.Messages) <= before {
		t.Fatal("overdue reminder message not posted")
	}
	mid := len(db.Messages)
	apiCall(t, srv, "my_approval_queue", "yanliang-token", "")
	if len(db.Messages) != mid {
		t.Fatal("overdue reminder must dedupe 30min")
	}
	// 规则含总分工隔离+回复头回执
	found := map[string]bool{}
	for _, r := range builtinRules {
		found[r.Key] = true
		if r.Key == "reply-header-receipt" &&
			(!strings.Contains(r.Body, "approval_receipt") || !strings.Contains(r.Body, "任务名")) {
			t.Fatal("receipt rule incomplete")
		}
		if r.Key == "total-division-isolation" && !strings.Contains(r.Body, "不混用") {
			t.Fatal("isolation rule incomplete")
		}
	}
	if !found["total-division-isolation"] || !found["reply-header-receipt"] {
		t.Fatal("builtin rules missing")
	}
}
