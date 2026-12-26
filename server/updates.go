package main

// 在线更新版本清单 v1.5.15：所有手机软件共用。
// GET  /api/updates?app=<appId>   成员/老板令牌可读，返回该软件最新版清单
// GET  /api/updates               返回全部软件清单
// POST /api/updates/publish       仅 Jarvis 控制令牌，发布/更新一条清单
// 清单存 数据目录/updates.json，重启不丢；APK 本体放软件目录走 /download/ 或直链 URL。

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"
)

type UpdateEntry struct {
	AppID       string `json:"app_id"`
	AppName     string `json:"app_name"`
	VersionName string `json:"version_name"`
	VersionCode int64  `json:"version_code"`
	URL         string `json:"url"`      // https 直链或 /download/<文件>
	Size        int64  `json:"size"`     // 字节
	SHA256      string `json:"sha256"`   // 小写 hex
	Notes       string `json:"notes"`    // 更新内容（多行）
	Force       bool   `json:"force"`    // 强制更新（不给稍后）
	MinCode     int64  `json:"min_code"` // 低于此 versionCode 强制
	PublishedAt string `json:"published_at"`
}

var updatesMu sync.Mutex
var appIDRe = regexp.MustCompile(`^[a-z0-9][a-z0-9._-]{1,63}$`)
var shaRe = regexp.MustCompile(`^[0-9a-f]{64}$`)

func updatesPath() string { return filepath.Join(cfg.DataDir, "updates.json") }

func loadUpdates() map[string]UpdateEntry {
	out := map[string]UpdateEntry{}
	b, err := os.ReadFile(updatesPath())
	if err != nil {
		return out
	}
	json.Unmarshal(b, &out)
	if out == nil {
		out = map[string]UpdateEntry{}
	}
	return out
}

func saveUpdates(m map[string]UpdateEntry) error {
	if err := os.MkdirAll(cfg.DataDir, 0755); err != nil {
		return err
	}
	b, err := json.MarshalIndent(m, "", " ")
	if err != nil {
		return err
	}
	tmp := updatesPath() + ".tmp"
	if err := os.WriteFile(tmp, b, 0644); err != nil {
		return err
	}
	return os.Rename(tmp, updatesPath())
}

func validUpdate(e *UpdateEntry) string {
	e.AppID = strings.ToLower(strings.TrimSpace(e.AppID))
	e.SHA256 = strings.ToLower(strings.TrimSpace(e.SHA256))
	e.URL = strings.TrimSpace(e.URL)
	if !appIDRe.MatchString(e.AppID) {
		return "app_id 不合法（小写字母/数字/._-）"
	}
	if e.VersionName == "" || e.VersionCode <= 0 {
		return "version_name/version_code 必填且 version_code>0"
	}
	if !(strings.HasPrefix(e.URL, "https://") || strings.HasPrefix(e.URL, "/download/")) {
		return "url 必须是 https 直链或 /download/ 路径"
	}
	if strings.Contains(e.URL, "..") {
		return "url 不合法"
	}
	if e.Size <= 0 {
		return "size 必须 >0"
	}
	if !shaRe.MatchString(e.SHA256) {
		return "sha256 必须是 64 位小写 hex"
	}
	return ""
}

// handleUpdates 返回 true 表示已处理。鉴权：publicGuard 已要求成员/控制令牌；
// 发布再单独要求控制令牌，成员令牌不能改清单。
func handleUpdates(w http.ResponseWriter, r *http.Request, p string, body []byte) bool {
	if p != "/api/updates" && p != "/api/updates/publish" {
		return false
	}
	updatesMu.Lock()
	defer updatesMu.Unlock()
	if p == "/api/updates/publish" {
		if r.Method != "POST" {
			w.WriteHeader(405)
			writeJSON(w, map[string]any{"ok": false, "msg": "只支持 POST"})
			return true
		}
		if !tokenOK(r) {
			w.WriteHeader(403)
			writeJSON(w, map[string]any{"ok": false, "msg": "发布更新需 Jarvis 控制令牌"})
			return true
		}
		var e UpdateEntry
		if err := json.Unmarshal(body, &e); err != nil {
			w.WriteHeader(400)
			writeJSON(w, map[string]any{"ok": false, "msg": "JSON 不合法"})
			return true
		}
		if msg := validUpdate(&e); msg != "" {
			w.WriteHeader(400)
			writeJSON(w, map[string]any{"ok": false, "msg": msg})
			return true
		}
		m := loadUpdates()
		if old, ok := m[e.AppID]; ok && e.VersionCode < old.VersionCode {
			w.WriteHeader(409)
			writeJSON(w, map[string]any{"ok": false, "msg": "version_code 不能倒退"})
			return true
		}
		e.PublishedAt = time.Now().Format("2006-01-02 15:04:05")
		m[e.AppID] = e
		if err := saveUpdates(m); err != nil {
			w.WriteHeader(500)
			writeJSON(w, map[string]any{"ok": false, "msg": err.Error()})
			return true
		}
		writeJSON(w, map[string]any{"ok": true, "update": e})
		return true
	}
	m := loadUpdates()
	app := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("app")))
	if app == "" {
		writeJSON(w, map[string]any{"ok": true, "updates": m})
		return true
	}
	e, ok := m[app]
	if !ok {
		writeJSON(w, map[string]any{"ok": true, "app_id": app, "update": nil})
		return true
	}
	writeJSON(w, map[string]any{"ok": true, "app_id": app, "update": e})
	return true
}
