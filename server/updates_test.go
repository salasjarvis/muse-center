package main

import (
	"encoding/json"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
)

func TestUpdatesPublishAndRead(t *testing.T) {
	dir := t.TempDir()
	oldCfg, oldToken := cfg, ctrlToken
	defer func() { cfg, ctrlToken = oldCfg, oldToken }()
	cfg.DataDir = dir
	ctrlToken = "test-ctrl-token-0123456789"
	sha := strings.Repeat("a", 64)
	entry := map[string]any{"app_id": "muse-center", "app_name": "Muse中心",
		"version_name": "2.9.17", "version_code": 2098,
		"url": "https://example.com/a.apk", "size": 123, "sha256": sha, "notes": "在线更新"}
	b, _ := json.Marshal(entry)

	// 无控制令牌不能发布
	req := httptest.NewRequest("POST", "/api/updates/publish", strings.NewReader(string(b)))
	rec := httptest.NewRecorder()
	if !handleUpdates(rec, req, "/api/updates/publish", b) || rec.Code != 403 {
		t.Fatalf("publish without ctrl token code=%d", rec.Code)
	}
	// 带控制令牌发布成功
	req = httptest.NewRequest("POST", "/api/updates/publish", strings.NewReader(string(b)))
	req.Header.Set("Authorization", "Bearer "+ctrlToken)
	rec = httptest.NewRecorder()
	handleUpdates(rec, req, "/api/updates/publish", b)
	if rec.Code != 200 || !strings.Contains(rec.Body.String(), `"version_code":2098`) {
		t.Fatalf("publish code=%d body=%s", rec.Code, rec.Body.String())
	}
	if _, err := os.Stat(dir + "/updates.json"); err != nil {
		t.Fatal("updates.json not saved", err)
	}
	// 读取单个与全部、未知 app
	for _, q := range []string{"/api/updates?app=muse-center", "/api/updates", "/api/updates?app=nope"} {
		req = httptest.NewRequest("GET", q, nil)
		rec = httptest.NewRecorder()
		if !handleUpdates(rec, req, "/api/updates", nil) || rec.Code != 200 {
			t.Fatalf("read %s code=%d", q, rec.Code)
		}
	}
	// version_code 倒退拒绝、坏 sha 拒绝、http url 拒绝
	entry["version_code"] = 2000
	b, _ = json.Marshal(entry)
	req = httptest.NewRequest("POST", "/api/updates/publish", strings.NewReader(string(b)))
	req.Header.Set("Authorization", "Bearer "+ctrlToken)
	rec = httptest.NewRecorder()
	handleUpdates(rec, req, "/api/updates/publish", b)
	if rec.Code != 409 {
		t.Fatalf("downgrade code=%d", rec.Code)
	}
	for _, bad := range []map[string]any{
		{"app_id": "x", "version_name": "1", "version_code": 1, "url": "https://e/a.apk", "size": 1, "sha256": "zz"},
		{"app_id": "x", "version_name": "1", "version_code": 1, "url": "http://e/a.apk", "size": 1, "sha256": sha},
		{"app_id": "Bad ID", "version_name": "1", "version_code": 1, "url": "https://e/a.apk", "size": 1, "sha256": sha},
	} {
		bb, _ := json.Marshal(bad)
		req = httptest.NewRequest("POST", "/api/updates/publish", strings.NewReader(string(bb)))
		req.Header.Set("Authorization", "Bearer "+ctrlToken)
		rec = httptest.NewRecorder()
		handleUpdates(rec, req, "/api/updates/publish", bb)
		if rec.Code != 400 {
			t.Fatalf("bad entry accepted code=%d body=%s", rec.Code, rec.Body.String())
		}
	}
}
