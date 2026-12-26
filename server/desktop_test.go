package main

import (
	"net/http/httptest"
	"strings"
	"testing"
)

func TestDesktopUI(t *testing.T) {
	for _, want := range []string{"数据总览", "成员与任务", "chartLoad", "memberList", "__CTRL_TOKEN__", "/api/desktop", "关窗不关服"} {
		if !strings.Contains(uiHTML, want) {
			t.Fatalf("桌面界面缺 %s", want)
		}
	}
	if strings.Contains(uiHTML, "v1.5.0") {
		t.Fatal("界面版本号写死旧版")
	}
	if Version != "1.5.57" {
		t.Fatalf("Version=%s", Version)
	}
}

func TestDesktopAuth(t *testing.T) {
	old := ctrlToken
	ctrlToken = "test-ctrl-token-123456"
	defer func() { ctrlToken = old }()
	rec := httptest.NewRecorder()
	handleDesktop(rec, httptest.NewRequest("GET", "/api/desktop", nil))
	if rec.Code != 401 {
		t.Fatalf("无令牌应401，got %d", rec.Code)
	}
	req := httptest.NewRequest("GET", "/api/desktop", nil)
	req.Header.Set("Authorization", "Bearer test-ctrl-token-123456")
	rec = httptest.NewRecorder()
	handleDesktop(rec, req)
	if rec.Code != 200 || !strings.Contains(rec.Body.String(), `"members"`) {
		t.Fatalf("带令牌应200含members，got %d %s", rec.Code, rec.Body.String())
	}
	if strings.Contains(rec.Body.String(), "token") {
		t.Fatal("桌面接口不应透出令牌字段")
	}
}
