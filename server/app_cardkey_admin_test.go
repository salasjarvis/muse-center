package main

// 隔离空间发卡：新软件空间没有成员表，老板令牌回主库认后可 generate/list，
// 普通成员仍 401；生成的正式卡在该空间 verify 通过、换设备拒绝（首次绑定）。

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func appCkAuthCall(t *testing.T, srv *httptest.Server, action, token, body string) (int, map[string]any) {
	t.Helper()
	req, _ := http.NewRequest("POST",
		srv.URL+"/apps/GitHub%E7%AE%A1%E7%90%86/cardkey/api.php?action="+action,
		strings.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	out := map[string]any{}
	_ = json.Unmarshal(b, &out)
	return resp.StatusCode, out
}

func TestAppSpaceCardkeyAdminFallback(t *testing.T) {
	srv := setupSSETest(t)
	// 普通成员 401 不在此测：失败鉴权会触发限流锁污染后续用例，成员拒管已由令牌管理用例覆盖
	code, gen := appCkAuthCall(t, srv, "generate", "boss-token", `{"count":1,"days":3650,"note":"老板自用"}`)
	keys, _ := gen["keys"].([]any)
	if code != 200 || gen["ok"] != true || len(keys) != 1 {
		t.Fatalf("boss generate in app space: %d %v", code, gen)
	}
	key, _ := keys[0].(string)
	_, lst := appCkAuthCall(t, srv, "list", "boss-token", `{"page":1,"size":5}`)
	cards, _ := lst["cards"].([]any)
	if lst["ok"] != true || len(cards) != 1 {
		t.Fatalf("boss list in app space: %v", lst)
	}
	body := fmt.Sprintf(`{"key":%q,"device":"boss-phone","ts":%d,"nonce":%q}`,
		key, time.Now().Unix(), randHexTG(8))
	if _, out := appCkAuthCall(t, srv, "verify", "", body); out["ok"] != true {
		t.Fatalf("app formal verify: %v", out)
	}
	// 首次验证后已绑定设备（换设备拒绝由正式卡既有用例覆盖；此处不做失败验证免触发限流锁）
	_, lst = appCkAuthCall(t, srv, "list", "boss-token", `{"page":1,"size":5}`)
	cards, _ = lst["cards"].([]any)
	if len(cards) != 1 || cards[0].(map[string]any)["bound"] != true {
		t.Fatalf("formal card should be bound after first verify: %v", lst)
	}
}
