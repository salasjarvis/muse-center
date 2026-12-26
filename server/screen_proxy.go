package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// 电脑投屏代理：手机只输令牌，经公网地址 /screen/api/* 转到本机电脑控制18766。
// 鉴权由电脑控制端自己校验令牌/卡密/权限，服务器只转发不放行无令牌请求到其他接口。
var screenUpstream = "http://127.0.0.1:18766"

func handleScreenProxy(w http.ResponseWriter, r *http.Request, p string, body []byte) bool {
	if !strings.HasPrefix(p, "/screen/api/") {
		return false
	}
	target := strings.TrimPrefix(p, "/screen")
	if target != "/api/stream" && target != "/api/audio" && target != "/api/control" {
		w.WriteHeader(404)
		writeJSON(w, map[string]any{"ok": false, "msg": "投屏接口不存在"})
		return true
	}
	_ = http.NewResponseController(w).SetWriteDeadline(time.Time{})
	url := screenUpstream + target
	if r.URL.RawQuery != "" {
		url += "?" + r.URL.RawQuery
	}
	req, err := http.NewRequest(r.Method, url, bytes.NewReader(body))
	if err != nil {
		w.WriteHeader(502)
		writeJSON(w, map[string]any{"ok": false, "msg": "投屏代理失败"})
		return true
	}
	if a := r.Header.Get("Authorization"); a != "" {
		req.Header.Set("Authorization", a)
	}
	// 群主令牌直通：验为 admin 后换成本机电脑控制令牌转发，老板只记一个令牌
	if me := authMember(r, &db); me != nil && strOf(me, "role") == "admin" {
		if tok := pcControlToken(); tok != "" {
			req.Header.Set("Authorization", "Bearer "+tok)
		}
	}
	if ct := r.Header.Get("Content-Type"); ct != "" {
		req.Header.Set("Content-Type", ct)
	}
	client := &http.Client{Timeout: 0, Transport: &http.Transport{ResponseHeaderTimeout: 10 * time.Second}}
	resp, err := client.Do(req)
	if err != nil {
		w.WriteHeader(502)
		writeJSON(w, map[string]any{"ok": false, "msg": "电脑投屏端未打开，请先打开电脑控制"})
		return true
	}
	defer resp.Body.Close()
	for k, vs := range resp.Header {
		if strings.EqualFold(k, "Content-Length") {
			continue
		}
		for _, v := range vs {
			w.Header().Add(k, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	fl, _ := w.(http.Flusher)
	buf := make([]byte, 32<<10)
	for {
		n, er := resp.Body.Read(buf)
		if n > 0 {
			if _, ew := w.Write(buf[:n]); ew != nil {
				return true
			}
			if fl != nil {
				fl.Flush()
			}
		}
		if er != nil {
			break
		}
	}
	return true
}

// pcControlToken 读本机电脑控制配置里的令牌（%AppData%\PcControl）
func pcControlToken() string {
	dir, err := os.UserConfigDir()
	if err != nil || dir == "" {
		return ""
	}
	b, err := os.ReadFile(filepath.Join(dir, "PcControl", "pc-control-config.json"))
	if err != nil {
		return ""
	}
	var c struct {
		Token string `json:"token"`
	}
	if json.Unmarshal(b, &c) != nil {
		return ""
	}
	return c.Token
}
