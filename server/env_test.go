package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func envTestSetup(t *testing.T) {
	t.Helper()
	cfg.DataDir = t.TempDir()
	db.Members = []map[string]any{
		{"id": float64(1), "name": "老板", "role": "admin", "token_hash": sha256Hex("boss-tok")},
		{"id": float64(4), "name": "凤雏", "role": "member", "token_hash": sha256Hex("feng-tok")},
		{"id": float64(8), "name": "潘凤", "role": "member", "token_hash": sha256Hex("pan-tok")},
		{"id": float64(9), "name": "马超", "role": "member", "token_hash": sha256Hex("ma-tok")},
	}
}

func envReq(method, path, token, body string) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, path, strings.NewReader(body))
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
	}
	w := httptest.NewRecorder()
	handleEnv(w, r, path, []byte(body))
	return w
}

func TestEnvIsolationAndEffectVisible(t *testing.T) {
	envTestSetup(t)
	// 凤雏保存自己的配置（含 private 段）
	cfgJSON := `{"effect":{"title":"凤雏台","color":"#07c160","status":"运行中","note":"公开说明"},"private":{"memo":"只给我自己看"}}`
	if w := envReq("POST", "/api/env/fengchu/config", "feng-tok", cfgJSON); w.Code != 200 {
		t.Fatalf("owner save config: %d %s", w.Code, w.Body.String())
	}
	// 潘凤能看凤雏效果，但看不到 private
	w := envReq("GET", "/api/env/fengchu/effect", "pan-tok", "")
	if w.Code != 200 || !strings.Contains(w.Body.String(), "凤雏台") {
		t.Fatalf("other view effect: %d %s", w.Code, w.Body.String())
	}
	if strings.Contains(w.Body.String(), "只给我自己看") {
		t.Fatal("private leaked into effect")
	}
	// 潘凤不能读/改凤雏配置，不能调用凤雏环境
	if w := envReq("GET", "/api/env/fengchu/config", "pan-tok", ""); w.Code != 403 {
		t.Fatalf("other read config should 403, got %d", w.Code)
	}
	if w := envReq("POST", "/api/env/fengchu/config", "pan-tok", cfgJSON); w.Code != 403 {
		t.Fatalf("other write config should 403, got %d", w.Code)
	}
	if w := envReq("POST", "/api/env/fengchu/invoke", "pan-tok", `{"action":"ping"}`); w.Code != 403 {
		t.Fatalf("other invoke should 403, got %d", w.Code)
	}
	// 本人可调用 ping / set_status，效果随之更新且他人可见
	if w := envReq("POST", "/api/env/fengchu/invoke", "feng-tok", `{"action":"ping"}`); w.Code != 200 {
		t.Fatalf("owner ping: %d %s", w.Code, w.Body.String())
	}
	if w := envReq("POST", "/api/env/fengchu/invoke", "feng-tok", `{"action":"set_status","args":{"status":"已更新"}}`); w.Code != 200 {
		t.Fatalf("owner set_status: %d %s", w.Code, w.Body.String())
	}
	w = envReq("GET", "/api/env/list", "pan-tok", "")
	var list struct {
		OK   bool `json:"ok"`
		Envs []struct {
			Slug   string         `json:"slug"`
			Effect map[string]any `json:"effect"`
		} `json:"envs"`
	}
	json.Unmarshal(w.Body.Bytes(), &list)
	if !list.OK || len(list.Envs) != 7 {
		t.Fatalf("list should have 7 envs: %s", w.Body.String())
	}
	found := false
	for _, e := range list.Envs {
		if e.Slug == "fengchu" && e.Effect["status"] == "已更新" {
			found = true
		}
	}
	if !found {
		t.Fatal("updated status not visible to others")
	}
	// 无令牌 401；配置拒绝令牌类字段
	if w := envReq("GET", "/api/env/list", "", ""); w.Code != 401 {
		t.Fatalf("no token should 401, got %d", w.Code)
	}
	if w := envReq("POST", "/api/env/fengchu/config", "feng-tok", `{"effect":{},"private":{"my_token":"x"}}`); w.Code != 400 {
		t.Fatalf("secret key should 400, got %d", w.Code)
	}
	// 老板可看全部配置
	if w := envReq("GET", "/api/env/fengchu/config", "boss-tok", ""); w.Code != 200 {
		t.Fatalf("admin read config: %d", w.Code)
	}
	_ = http.StatusOK
}
