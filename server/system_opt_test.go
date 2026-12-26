package main

import (
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func sysCall(c *tgCtx, action string, input map[string]any) (int, map[string]any) {
	rec := httptest.NewRecorder()
	handleSystemOpt(rec, c, action, input)
	var out map[string]any
	json.Unmarshal(rec.Body.Bytes(), &out)
	return rec.Code, out
}

func TestSystemOptReminderAutomationStages(t *testing.T) {
	c, d := collabTestCtx(t, "Jarvis")
	d.Members = append(d.Members, map[string]any{"id": int64(6), "name": "凤雏", "role": "member"})
	now := time.Now()
	d.Mentions = []map[string]any{{"id": int64(1), "message_id": int64(10), "to_member_id": int64(3),
		"must_reply": int64(1), "status": "acked", "created_at": now.Add(-3 * time.Minute).Format("2006-01-02 15:04:05")}}
	fired := reminderAutomationScan(c, now)
	if len(fired) != 1 || fired[0]["stage"] != int64(1) || fired[0]["reminded"] != "颜良" {
		t.Fatalf("stage1 %+v", fired)
	}
	if fired = reminderAutomationScan(c, now); len(fired) != 0 {
		t.Fatalf("dedup %+v", fired)
	}
	d.Mentions[0]["created_at"] = now.Add(-6 * time.Minute).Format("2006-01-02 15:04:05")
	fired = reminderAutomationScan(c, now)
	if len(fired) != 1 || fired[0]["stage"] != int64(2) || fired[0]["reminded"] != "卧龙" {
		t.Fatalf("stage2 %+v", fired)
	}
	d.Mentions[0]["created_at"] = now.Add(-11 * time.Minute).Format("2006-01-02 15:04:05")
	fired = reminderAutomationScan(c, now)
	if len(fired) != 1 || fired[0]["stage"] != int64(3) || fired[0]["reminded"] != "Jarvis" {
		t.Fatalf("stage3 %+v", fired)
	}
}

func TestSystemOptAcceptanceAndDashboardTemplates(t *testing.T) {
	c, _ := collabTestCtx(t, "卧龙")
	code, out := sysCall(c, "acceptance_submit", map[string]any{"project": "语音助手", "file_name": "a.apk",
		"sha256": strings.Repeat("a", 64), "size": int64(123), "package": "com.musecenter.phonecontrol",
		"version": "1.4.10", "version_code": int64(2117), "min_sdk": int64(28), "signature": "wolong-internal"})
	if code != 200 || out["ok"] != true {
		t.Fatalf("accept %d %+v", code, out)
	}
	run := out["run"].(map[string]any)
	if run["status"] != "static_passed_waiting_dynamic" {
		t.Fatalf("status %+v", run)
	}
	code, out = sysCall(c, "acceptance_submit", map[string]any{"project": "x", "file_name": "a.apk", "sha256": "bad"})
	if code != 400 || out["ok"] != false {
		t.Fatalf("bad accept %d %+v", code, out)
	}
	code, out = sysCall(c, "dashboard_status", map[string]any{})
	if code != 200 || out["ok"] != true || len(out["members"].([]any)) == 0 {
		t.Fatalf("dashboard %d %+v", code, out)
	}
	code, out = sysCall(c, "template_list", map[string]any{})
	if code != 200 || len(out["templates"].([]any)) != 5 {
		t.Fatalf("templates %d %+v", code, out)
	}
	code, out = sysCall(c, "shared_checklist_set", map[string]any{"project": "语音助手", "items": []any{map[string]any{"name": "动态实测", "done": false}}})
	if code != 200 || out["ok"] != true {
		t.Fatalf("checklist %d %+v", code, out)
	}
	code, out = sysCall(c, "system_opt_status", map[string]any{})
	if code != 200 || !strings.Contains(out["policy"].(string), "提醒自动化") {
		t.Fatalf("status %d %+v", code, out)
	}
}
