package main

import (
	"encoding/json"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func collabTestCtx(t *testing.T, name string) (*tgCtx, *DB) {
	t.Helper()
	dir := t.TempDir()
	cfg.DataDir = dir
	os.MkdirAll(sharedCodeRoot(), 0755)
	d := &DB{Members: []map[string]any{
		{"id": int64(1), "name": "老板", "role": "admin"},
		{"id": int64(2), "name": "Jarvis", "role": "member", "duty": "助理"},
		{"id": int64(3), "name": "颜良", "role": "member"},
		{"id": int64(4), "name": "文丑", "role": "member"},
		{"id": int64(5), "name": "卧龙", "role": "member"},
	}}
	c := &tgCtx{d: d, save: func() {}, scope: "main"}
	for _, m := range d.Members {
		if strOf(m, "name") == name {
			c.me = m
		}
	}
	_ = filepath.Join(dir, "x")
	return c, d
}

func collabCall(c *tgCtx, action string, input map[string]any) (int, map[string]any) {
	rec := httptest.NewRecorder()
	handleCollab(rec, c, action, input)
	var out map[string]any
	json.Unmarshal(rec.Body.Bytes(), &out)
	return rec.Code, out
}

func TestCollabSharedCodeOwnershipAndConflict(t *testing.T) {
	c, _ := collabTestCtx(t, "颜良")
	code, out := collabCall(c, "shared_code_write", map[string]any{"project": "语音助手", "path": "ui/main.java", "content": "v1"})
	if code != 200 || out["ok"] != true || out["owner"] != "颜良" {
		t.Fatalf("write: %d %+v", code, out)
	}
	sha := out["sha256"].(string)
	// 文丑越界改颜良文件 -> 409（同一ctx换身份，数据目录不变）
	savedMe := c.me
	for _, m := range c.d.Members {
		if strOf(m, "name") == "文丑" {
			c.me = m
		}
	}
	code, _ = collabCall(c, "shared_code_write", map[string]any{"project": "语音助手", "path": "ui/main.java", "content": "hack"})
	if code != 409 {
		t.Fatalf("owner want409 got %d", code)
	}
	c.me = savedMe
	code, out = collabCall(c, "shared_code_write", map[string]any{"project": "语音助手", "path": "ui/main.java", "content": "v2", "expected_sha256": "bad"})
	if code != 409 {
		t.Fatalf("conflict want409 got %d %+v", code, out)
	}
	code, out = collabCall(c, "shared_code_write", map[string]any{"project": "语音助手", "path": "ui/main.java", "content": "v2", "expected_sha256": sha})
	if code != 200 || out["ok"] != true {
		t.Fatalf("write2: %d %+v", code, out)
	}
	code, out = collabCall(c, "shared_code_read", map[string]any{"project": "语音助手", "path": "ui/main.java"})
	if code != 200 || out["content"] != "v2" {
		t.Fatalf("read: %d %+v", code, out)
	}
	code, _ = collabCall(c, "shared_code_write", map[string]any{"project": "../x", "path": "a.java", "content": "x"})
	if code != 400 {
		t.Fatalf("traversal want400 got %d", code)
	}
	code, _ = collabCall(c, "shared_code_write", map[string]any{"project": "p", "path": ".env", "content": "x"})
	if code != 400 {
		t.Fatalf("secret want400 got %d", code)
	}
}

func TestCollabThreeLineAndStatus(t *testing.T) {
	c, d := collabTestCtx(t, "颜良")
	code, _ := collabCall(c, "three_line_report", map[string]any{"done": "界面", "blocker": "", "next": "11点"})
	if code != 400 {
		t.Fatalf("missing want400 got %d", code)
	}
	code, out := collabCall(c, "three_line_report", map[string]any{"done": "界面完成", "blocker": "无", "next": "11:00交卧龙"})
	if code != 200 || out["ok"] != true || len(d.Messages) != 1 ||
		!strings.Contains(out["body"].(string), "做了什么：界面完成") {
		t.Fatalf("report: %d %+v msgs=%d", code, out, len(d.Messages))
	}
	code, out = collabCall(c, "collab_status", map[string]any{})
	if code != 200 || out["ok"] != true || !strings.Contains(out["policy"].(string), "潘凤查验代码") {
		t.Fatalf("status: %d %+v", code, out)
	}
}
