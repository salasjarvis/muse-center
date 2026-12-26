package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func xzCall(t *testing.T, srv *httptest.Server, action, token, body string) (int, map[string]any) {
	t.Helper()
	req, _ := http.NewRequest("POST", srv.URL+"/xiaozhi/api.php?action="+action, strings.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+token)
	req.Header.Set("Content-Type", "application/json")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var m map[string]any
	json.NewDecoder(resp.Body).Decode(&m)
	return resp.StatusCode, m
}

// v1.5.14：助理/老板成员令牌跨手机 token_hash 消费 ASR 队列；
// 普通成员/普通手机令牌仍只看自己；asr_result 只限手机自己；asr_done 只转 pending。
func TestAsrPrivilegedConsumer(t *testing.T) {
	srv := setupSSETest(t)
	// handleXiaozhi 要求令牌 >=16 字符，换长令牌（成员构成不变：1老板 2助理 3卧龙）
	db.Members[0]["token_hash"] = sha256Hex("boss-token-1234567")
	db.Members[1]["token_hash"] = sha256Hex("jarvis-token-123456")
	db.Members[2]["token_hash"] = sha256Hex("wolong-token-123456")
	phone1 := "phone-token-aaaaaaa1"
	phone2 := "phone-token-bbbbbbb2"
	db.XzAsr = []map[string]any{
		{"id": int64(1), "token_hash": sha256Hex(phone1), "audio_b64": "QUJD", "format": "wav",
			"language": "zh", "status": "pending", "text": nil, "msg": nil,
			"created_at": nowBj(), "updated_at": nowBj()},
		{"id": int64(2), "token_hash": sha256Hex(phone2), "audio_b64": "REVG", "format": "wav",
			"language": "zh", "status": "pending", "text": nil, "msg": nil,
			"created_at": nowBj(), "updated_at": nowBj()},
	}

	// pending 可见性
	if _, m := xzCall(t, srv, "asr_pending", phone1, `{}`); m["count"] != float64(1) || m["privileged"] != false {
		t.Fatalf("phone1 pending %+v", m)
	}
	if _, m := xzCall(t, srv, "asr_pending", "wolong-token-123456", `{}`); m["count"] != float64(0) || m["privileged"] != false {
		t.Fatalf("wolong pending should see none %+v", m)
	}
	if _, m := xzCall(t, srv, "asr_pending", "jarvis-token-123456", `{}`); m["count"] != float64(2) || m["privileged"] != true {
		t.Fatalf("jarvis pending should see all %+v", m)
	}
	if _, m := xzCall(t, srv, "asr_pending", "boss-token-1234567", `{}`); m["count"] != float64(2) || m["privileged"] != true {
		t.Fatalf("boss pending should see all %+v", m)
	}
	// pending 不得泄漏 token_hash
	_, m := xzCall(t, srv, "asr_pending", "jarvis-token-123456", `{}`)
	for _, r := range m["pending"].([]any) {
		if _, ok := r.(map[string]any)["token_hash"]; ok {
			t.Fatalf("pending leaks token_hash %+v", r)
		}
	}

	// audio 越权拒绝、特权可取
	if code, _ := xzCall(t, srv, "asr_audio", phone2, `{"id":1}`); code != 404 {
		t.Fatalf("phone2 audio other code=%d want 404", code)
	}
	if code, _ := xzCall(t, srv, "asr_audio", "wolong-token-123456", `{"id":1}`); code != 404 {
		t.Fatalf("wolong audio code=%d want 404", code)
	}
	if code, m := xzCall(t, srv, "asr_audio", "jarvis-token-123456", `{"id":1}`); code != 200 || m["audio_b64"] != "QUJD" {
		t.Fatalf("jarvis audio code=%d %+v", code, m)
	}

	// done 越权无效、特权回填、重复回填不覆盖
	if _, m := xzCall(t, srv, "asr_done", "wolong-token-123456", `{"id":1,"text":"偷改"}`); m["updated"] != float64(0) {
		t.Fatalf("wolong done %+v", m)
	}
	if _, m := xzCall(t, srv, "asr_done", "jarvis-token-123456", `{"id":1,"text":"你好小智"}`); m["updated"] != float64(1) {
		t.Fatalf("jarvis done %+v", m)
	}
	if _, m := xzCall(t, srv, "asr_done", "jarvis-token-123456", `{"id":1,"text":"覆盖"}`); m["updated"] != float64(0) {
		t.Fatalf("repeat done should not overwrite %+v", m)
	}
	if _, m := xzCall(t, srv, "asr_result", phone1, `{"id":1}`); m["status"] != "done" || m["text"] != "你好小智" {
		t.Fatalf("phone1 result %+v", m)
	}
	// asr_result 不特权：助理查别人的结果 404
	if code, _ := xzCall(t, srv, "asr_result", "jarvis-token-123456", `{"id":2}`); code != 404 {
		t.Fatalf("jarvis result other code=%d want 404", code)
	}

	// failed 回填带 msg
	if _, m := xzCall(t, srv, "asr_done", "boss-token-1234567", `{"id":2,"failed":true,"msg":"识别失败测试"}`); m["updated"] != float64(1) {
		t.Fatalf("boss failed done %+v", m)
	}
	if _, m := xzCall(t, srv, "asr_result", phone2, `{"id":2}`); m["status"] != "failed" || m["msg"] != "识别失败测试" {
		t.Fatalf("phone2 failed result %+v", m)
	}
}
