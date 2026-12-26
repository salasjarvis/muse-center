package main

import (
	"crypto/sha256"
	"encoding/hex"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func saRows(out map[string]any, key string) []map[string]any {
	raw, _ := out[key].([]any)
	rows := []map[string]any{}
	for _, r := range raw {
		if m, ok := r.(map[string]any); ok {
			rows = append(rows, m)
		}
	}
	return rows
}

func saFind(rows []map[string]any, key, val string) map[string]any {
	for _, r := range rows {
		if r[key] == val {
			return r
		}
	}
	return nil
}

func TestSharedAreaActivityRecordedOnWrite(t *testing.T) {
	c, _ := collabTestCtx(t, "颜良")
	code, out := collabCall(c, "shared_code_write", map[string]any{"project": "语音助手", "path": "ui/main.java", "content": "v1"})
	if code != 200 || out["ok"] != true {
		t.Fatalf("write1: %d %+v", code, out)
	}
	sha1 := out["sha256"].(string)
	code, out = collabCall(c, "shared_code_write", map[string]any{"project": "语音助手", "path": "ui/main.java", "content": "v22", "expected_sha256": sha1})
	if code != 200 {
		t.Fatalf("write2: %d %+v", code, out)
	}
	sha2 := out["sha256"].(string)
	// 越界/冲突失败不应记活动
	for _, m := range c.d.Members {
		if strOf(m, "name") == "文丑" {
			c.me = m
		}
	}
	if code, _ = collabCall(c, "shared_code_write", map[string]any{"project": "语音助手", "path": "ui/main.java", "content": "hack"}); code != 409 {
		t.Fatalf("owner want409 got %d", code)
	}
	for _, m := range c.d.Members {
		if strOf(m, "name") == "颜良" {
			c.me = m
		}
	}

	code, out = collabCall(c, "shared_area_activity", map[string]any{})
	rows := saRows(out, "activity")
	if code != 200 || out["ok"] != true || len(rows) != 2 || out["total_count"] != float64(2) {
		t.Fatalf("activity: %d %+v", code, out)
	}
	// 最新在前：update 在前，create 在后
	upd, cre := rows[0], rows[1]
	if upd["action"] != "update" || cre["action"] != "create" {
		t.Fatalf("actions: %+v %+v", upd, cre)
	}
	for _, e := range rows {
		if e["who"] != "颜良" || e["project"] != "语音助手" || e["path"] != "ui/main.java" ||
			e["owner"] != "颜良" || e["time"] == "" || e["ts"] == float64(0) || e["sha"] != e["sha256"] {
			t.Fatalf("entry fields: %+v", e)
		}
	}
	if upd["size"] != float64(3) || upd["sha"] != sha2 || cre["size"] != float64(2) || cre["sha"] != sha1 {
		t.Fatalf("size/sha: %+v %+v", upd, cre)
	}
	// 过滤：who / project / limit / since_ts
	if _, out = collabCall(c, "shared_area_activity", map[string]any{"who": "文丑"}); out["total_count"] != float64(0) {
		t.Fatalf("who filter: %+v", out)
	}
	if _, out = collabCall(c, "shared_area_activity", map[string]any{"project": "别的项目"}); out["total_count"] != float64(0) {
		t.Fatalf("project filter: %+v", out)
	}
	_, out = collabCall(c, "shared_area_activity", map[string]any{"limit": float64(1)})
	if out["count"] != float64(1) || out["total_count"] != float64(2) || out["truncated"] != true {
		t.Fatalf("limit: %+v", out)
	}
	_, out = collabCall(c, "shared_area_activity", map[string]any{"since_ts": cre["ts"]})
	if out["total_count"] != float64(1) {
		t.Fatalf("since_ts: %+v", out)
	}
	if code, _ = collabCall(c, "shared_area_activity", map[string]any{"project": "../x"}); code != 400 {
		t.Fatalf("traversal want400 got %d", code)
	}
}

func TestSharedAreaListArtifactsAndSecretFilter(t *testing.T) {
	c, _ := collabTestCtx(t, "颜良")
	if code, out := collabCall(c, "shared_code_write", map[string]any{"project": "语音助手", "path": "ui/main.java", "content": "class A{}"}); code != 200 {
		t.Fatalf("write: %d %+v", code, out)
	}
	proj := filepath.Join(sharedCodeRoot(), "语音助手")
	apk := []byte("fake-apk-bytes")
	os.MkdirAll(filepath.Join(proj, "out"), 0755)
	os.WriteFile(filepath.Join(proj, "out", "语音助手_v1.apk"), apk, 0644)
	os.WriteFile(filepath.Join(proj, "out", "tool.exe"), []byte("MZ"), 0644)
	os.WriteFile(filepath.Join(proj, "说明.md"), []byte("# 说明"), 0644)
	// 密钥/内部文件永不列出
	os.WriteFile(filepath.Join(proj, ".env"), []byte("K=V"), 0644)
	os.WriteFile(filepath.Join(proj, "auth_token.txt"), []byte("x"), 0644)
	os.WriteFile(filepath.Join(proj, "sign.keystore"), []byte("x"), 0644)
	os.WriteFile(filepath.Join(proj, ".hidden.java"), []byte("x"), 0644)
	os.MkdirAll(filepath.Join(proj, "secret_dir"), 0755)
	os.WriteFile(filepath.Join(proj, "secret_dir", "a.java"), []byte("x"), 0644)

	code, out := collabCall(c, "shared_area_list", map[string]any{"project": "语音助手"})
	rows := saRows(out, "files")
	if code != 200 || out["ok"] != true || out["total_count"] != float64(4) || len(rows) != 4 {
		t.Fatalf("list: %d total=%v rows=%+v", code, out["total_count"], rows)
	}
	for _, r := range rows {
		p := r["path"].(string)
		if strings.Contains(p, ".env") || strings.Contains(p, "token") || strings.Contains(p, "keystore") ||
			strings.Contains(p, ".hidden") || strings.Contains(p, "secret") ||
			p == "owners.json" || p == "activity.jsonl" {
			t.Fatalf("secret/internal leaked: %+v", r)
		}
	}
	apkRow := saFind(rows, "path", "out/语音助手_v1.apk")
	sum := sha256.Sum256(apk)
	if apkRow == nil || apkRow["kind"] != "artifact" || apkRow["ext"] != ".apk" ||
		apkRow["size"] != float64(len(apk)) || apkRow["sha256"] != hex.EncodeToString(sum[:]) ||
		apkRow["readable"] != false || apkRow["project"] != "语音助手" {
		t.Fatalf("apk row: %+v", apkRow)
	}
	srcRow := saFind(rows, "path", "ui/main.java")
	if srcRow == nil || srcRow["kind"] != "source" || srcRow["owner"] != "颜良" ||
		srcRow["last_writer"] != "颜良" || srcRow["last_action"] != "create" ||
		srcRow["last_activity_at"] == "" || srcRow["readable"] != true || srcRow["sha256"] == "" {
		t.Fatalf("src row: %+v", srcRow)
	}
	if doc := saFind(rows, "path", "说明.md"); doc == nil || doc["kind"] != "doc" {
		t.Fatalf("doc row: %+v", doc)
	}
	// kind 过滤 + 分页
	_, out = collabCall(c, "shared_area_list", map[string]any{"project": "语音助手", "kind": "artifact"})
	if out["total_count"] != float64(2) {
		t.Fatalf("kind artifact: %+v", out)
	}
	_, out = collabCall(c, "shared_area_list", map[string]any{"project": "语音助手", "limit": float64(2), "offset": float64(2)})
	if out["count"] != float64(2) || out["truncated"] != false {
		t.Fatalf("page2: %+v", out)
	}
	_, out = collabCall(c, "shared_area_list", map[string]any{"limit": float64(1)})
	if out["truncated"] != true || out["total_count"] != float64(4) {
		t.Fatalf("all+limit: %+v", out)
	}
	if code, _ = collabCall(c, "shared_area_list", map[string]any{"kind": "bogus"}); code != 400 {
		t.Fatalf("kind want400 got %d", code)
	}
	if code, _ = collabCall(c, "shared_area_list", map[string]any{"project": "../etc"}); code != 400 {
		t.Fatalf("traversal want400 got %d", code)
	}
	// 项目汇总随 list 返回
	prows := saRows(out, "projects")
	if p := saFind(prows, "name", "语音助手"); p == nil || p["file_count"] != float64(4) ||
		p["artifact_count"] != float64(2) || p["source_count"] != float64(1) {
		t.Fatalf("project row: %+v", p)
	}
}

func TestSharedAreaStatusMembersAndCompat(t *testing.T) {
	c, d := collabTestCtx(t, "颜良")
	for _, m := range d.Members {
		switch strOf(m, "name") {
		case "颜良":
			m["last_seen"] = nowBj() // 在线
		case "文丑":
			m["last_seen"] = time.Now().Add(-time.Hour).Format("2006-01-02 15:04:05") // 离线
		}
	}
	if code, out := collabCall(c, "shared_code_write", map[string]any{"project": "语音助手", "path": "api.go", "content": "package x"}); code != 200 {
		t.Fatalf("write: %d %+v", code, out)
	}
	os.MkdirAll(filepath.Join(sharedCodeRoot(), "空项目"), 0755)

	code, out := collabCall(c, "shared_area_status", map[string]any{})
	if code != 200 || out["ok"] != true || out["version"] != Version || out["server_time"] == "" {
		t.Fatalf("status: %d %+v", code, out)
	}
	totals, _ := out["totals"].(map[string]any)
	if totals["project_count"] != float64(2) || totals["file_count"] != float64(1) ||
		totals["source_count"] != float64(1) || totals["member_count"] != float64(len(d.Members)) ||
		totals["online_count"] != float64(1) {
		t.Fatalf("totals: %+v", totals)
	}
	prows := saRows(out, "projects")
	p := saFind(prows, "name", "语音助手")
	if p == nil || p["file_count"] != float64(1) || p["updated_at"] == "" {
		t.Fatalf("project: %+v", p)
	}
	if la, _ := p["last_activity"].(map[string]any); la == nil || la["who"] != "颜良" || la["path"] != "api.go" {
		t.Fatalf("project last_activity: %+v", p["last_activity"])
	}
	if owners, _ := p["owners"].([]any); len(owners) != 1 || owners[0] != "颜良" {
		t.Fatalf("project owners: %+v", p["owners"])
	}
	if empty := saFind(prows, "name", "空项目"); empty == nil || empty["file_count"] != float64(0) {
		t.Fatalf("empty project: %+v", empty)
	}
	mrows := saRows(out, "members")
	yan := saFind(mrows, "name", "颜良")
	if yan == nil || yan["online"] != true || yan["active_recent"] != true ||
		yan["activity_count_24h"] != float64(1) {
		t.Fatalf("member 颜良: %+v", yan)
	}
	if la, _ := yan["last_activity"].(map[string]any); la == nil || la["project"] != "语音助手" || la["action"] != "create" {
		t.Fatalf("member last_activity: %+v", yan["last_activity"])
	}
	if wen := saFind(mrows, "name", "文丑"); wen == nil || wen["online"] != false || wen["last_activity"] != nil {
		t.Fatalf("member 文丑: %+v", wen)
	}
	if recent := saRows(out, "recent_activity"); len(recent) != 1 || recent[0]["who"] != "颜良" {
		t.Fatalf("recent: %+v", recent)
	}
	// 旧接口兼容：collab_status 旧字段 + 新 actions；shared_code_list 仍可用
	code, out = collabCall(c, "collab_status", map[string]any{})
	actions, _ := out["actions"].([]any)
	joined := ""
	for _, a := range actions {
		joined += a.(string) + ","
	}
	if code != 200 || out["policy"] == "" || out["patrol"] == nil ||
		!strings.Contains(joined, "shared_code_write") || !strings.Contains(joined, "shared_area_status") {
		t.Fatalf("collab_status compat: %d %+v", code, out)
	}
	code, out = collabCall(c, "shared_code_list", map[string]any{"project": "语音助手"})
	if code != 200 || out["count"] != float64(1) {
		t.Fatalf("shared_code_list compat: %d %+v", code, out)
	}
}
