package main

// 卡密迁电脑服务器验收：生成/首次绑定/同设备重复用/换设备拒绝/过期/禁用/
// 前台只验证框/管理需老板令牌。规则与 Cloudflare 旧系统一致，已去限流。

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

func ckCall(t *testing.T, srv *httptest.Server, action, token, body string) (int, map[string]any) {
	t.Helper()
	req, _ := http.NewRequest("POST", srv.URL+"/cardkey/api.php?action="+action, strings.NewReader(body))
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

func ckVerify(t *testing.T, srv *httptest.Server, key, device string) map[string]any {
	t.Helper()
	body := fmt.Sprintf(`{"key":%q,"device":%q,"ts":%d,"nonce":%q}`,
		key, device, time.Now().Unix(), randHexTG(8))
	_, out := ckCall(t, srv, "verify", "", body)
	return out
}

func TestCardkeyMigrateRules(t *testing.T) {
	srv := setupSSETest(t)

	// 前台只验证框：无后台信息
	resp, err := http.Get(srv.URL + "/cardkey/api.php")
	if err != nil {
		t.Fatal(err)
	}
	page, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if !strings.Contains(string(page), "卡密验证") ||
		strings.Contains(string(page), "generate") || strings.Contains(string(page), "stats") {
		t.Fatalf("front page leaks admin: %s", page)
	}

	// 管理动作无老板令牌拒绝，普通成员令牌也拒绝
	if code, _ := ckCall(t, srv, "generate", "", `{"count":1,"days":30}`); code != 401 {
		t.Fatalf("generate no token code=%d", code)
	}
	if code, _ := ckCall(t, srv, "stats", "jarvis-token", `{}`); code != 401 {
		t.Fatalf("stats member token code=%d", code)
	}

	// 老板生成 2 张
	_, gen := ckCall(t, srv, "generate", "boss-token", `{"count":2,"days":30,"note":"迁移验收"}`)
	keys, _ := gen["keys"].([]any)
	if gen["ok"] != true || len(keys) != 2 {
		t.Fatalf("generate %+v", gen)
	}
	key := keys[0].(string)

	// 首次绑定设备 A 通过并下发令牌
	v1 := ckVerify(t, srv, key, "device-A")
	if v1["ok"] != true || v1["token"] == "" || v1["token"] == nil {
		t.Fatalf("first bind %+v", v1)
	}
	// 同设备有效期内重复用通过（不是一次失效）；连验多次不限流
	for i := 0; i < 5; i++ {
		if v := ckVerify(t, srv, key, "device-A"); v["ok"] != true {
			t.Fatalf("reuse %d %+v", i, v)
		}
	}
	// 换设备拒绝
	if v := ckVerify(t, srv, key, "device-B"); v["ok"] != false ||
		!strings.Contains(fmt.Sprint(v["msg"]), "其他设备") {
		t.Fatalf("other device %+v", v)
	}
	// token_verify 同设备通过、换设备拒绝
	tok := v1["token"].(string)
	_, tv := ckCall(t, srv, "token_verify", "",
		fmt.Sprintf(`{"token":%q,"device":"device-A"}`, tok))
	if tv["ok"] != true {
		t.Fatalf("token_verify %+v", tv)
	}
	_, tv2 := ckCall(t, srv, "token_verify", "",
		fmt.Sprintf(`{"token":%q,"device":"device-B"}`, tok))
	if tv2["ok"] != false {
		t.Fatalf("token_verify other device %+v", tv2)
	}

	// 过期拒绝：把第二张到期改到过去
	_, lst := ckCall(t, srv, "list", "boss-token", `{"page":1,"size":10}`)
	cards, _ := lst["cards"].([]any)
	if len(cards) != 2 {
		t.Fatalf("list %+v", lst)
	}
	var id2 float64
	for _, c := range cards {
		m := c.(map[string]any)
		if m["status"] == "unused" {
			id2 = m["id"].(float64)
		}
	}
	ckCall(t, srv, "set_expiry", "boss-token",
		fmt.Sprintf(`{"id":%v,"date":"2020-01-01"}`, id2))
	if v := ckVerify(t, srv, keys[1].(string), "device-C"); v["ok"] != false ||
		!strings.Contains(fmt.Sprint(v["msg"]), "过期") {
		t.Fatalf("expired %+v", v)
	}

	// 禁用拒绝 + 统计对账
	var id1 float64
	for _, c := range cards {
		m := c.(map[string]any)
		if m["status"] == "used" {
			id1 = m["id"].(float64)
		}
	}
	ckCall(t, srv, "disable", "boss-token", fmt.Sprintf(`{"id":%v}`, id1))
	if v := ckVerify(t, srv, key, "device-A"); v["ok"] != false ||
		!strings.Contains(fmt.Sprint(v["msg"]), "禁用") {
		t.Fatalf("disabled %+v", v)
	}
	_, st := ckCall(t, srv, "stats", "boss-token", `{}`)
	stats, _ := st["stats"].(map[string]any)
	if stats["total"] != float64(2) || stats["disabled"] != float64(1) {
		t.Fatalf("stats %+v", st)
	}
	// 列表不回卡密原文/哈希
	raw, _ := json.Marshal(lst)
	if strings.Contains(string(raw), key) || strings.Contains(string(raw), "key_hash") ||
		strings.Contains(string(raw), "key_enc") {
		t.Fatalf("list leaks secret")
	}
}
