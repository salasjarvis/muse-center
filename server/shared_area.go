package main

// 共享区（老板2026-12-26需求）：在共用代码目录基础上给手机端看全貌。
// 接口（任务群 action，成员令牌鉴权，与 collab 旧接口并存、旧字段不变）：
//   shared_area_status    一屏总览：项目列表+成员在线+谁最近在改哪个文件+最近活动
//   shared_area_list      文件清单：源码/作品(含apk/exe等中间版)元数据，禁密钥类文件
//   shared_area_activity  写入活动日志（shared_code_write 成功时落盘，最新在前）
//
// 说明：shared_code_write/read 仍禁可执行文件（防误传），但共享区 list 会把
// 已放进目录的 apk/exe/zip 等作品列出元数据（大小/哈希/归属/最近写入人），
// 不提供内容下载；源码文本仍走 shared_code_read（readable 字段标明）。
// 密钥类文件（.env/*secret*/*token*/*password*/*credential*/*.key/*.pem/
// *.keystore 等及隐藏文件、owners.json、activity.jsonl 内部文件）一律不列。

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

const (
	sharedAreaActivityKeep = 1000     // 活动日志保留条数
	sharedAreaHashMaxSize  = 32 << 20 // 超过此大小不算 sha256（避免大包拖慢列表），sha256 为空串
	sharedAreaActiveWindow = 15 * time.Minute
	sharedAreaDefaultLimit = 50
	sharedAreaListDefLimit = 500
	sharedAreaListMaxLimit = 2000
	sharedAreaActivityMax  = 500
)

var (
	sharedAreaMu     sync.Mutex
	sharedAreaLastTS int64 // 活动 ts 单调递增，保证 since_ts 增量拉取不漏同毫秒写入
)

// sharedActivityEntry 一条写入活动。字段名按需求：who/project/path/action/time/size/sha。
type sharedActivityEntry struct {
	Who      string `json:"who"`
	MemberID int64  `json:"member_id"`
	Project  string `json:"project"`
	Path     string `json:"path"`
	Action   string `json:"action"` // create 新建 / update 更新
	Time     string `json:"time"`   // 北京时间 "2006-01-02 15:04:05"
	TS       int64  `json:"ts"`     // Unix 毫秒，供增量拉取 since_ts
	Size     int64  `json:"size"`
	SHA      string `json:"sha"`
	SHA256   string `json:"sha256"` // 与 sha 同值，兼容旧接口命名
	Owner    string `json:"owner"`
}

func sharedActivityPath() string { return filepath.Join(sharedCodeRoot(), "activity.jsonl") }

// recordSharedActivity 在 shared_code_write 成功后追加一条活动日志（失败不影响写入结果）。
func recordSharedActivity(e sharedActivityEntry) {
	sharedAreaMu.Lock()
	defer sharedAreaMu.Unlock()
	if e.TS <= sharedAreaLastTS {
		e.TS = sharedAreaLastTS + 1
	}
	sharedAreaLastTS = e.TS
	if err := os.MkdirAll(sharedCodeRoot(), 0755); err != nil {
		return
	}
	b, err := json.Marshal(e)
	if err != nil {
		return
	}
	f, err := os.OpenFile(sharedActivityPath(), os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0644)
	if err != nil {
		return
	}
	f.Write(append(b, '\n'))
	st, serr := f.Stat()
	f.Close()
	if serr == nil && st.Size() > 1<<20 {
		trimSharedActivityLocked()
	}
}

// trimSharedActivityLocked 日志过大时只保留最近 sharedAreaActivityKeep 条。调用方须持锁。
func trimSharedActivityLocked() {
	entries := loadSharedActivityLocked()
	if len(entries) <= sharedAreaActivityKeep {
		return
	}
	entries = entries[len(entries)-sharedAreaActivityKeep:]
	var sb strings.Builder
	for _, e := range entries {
		b, _ := json.Marshal(e)
		sb.Write(b)
		sb.WriteByte('\n')
	}
	tmp := sharedActivityPath() + ".tmp"
	if os.WriteFile(tmp, []byte(sb.String()), 0644) == nil {
		os.Rename(tmp, sharedActivityPath())
	}
}

// loadSharedActivityLocked 按落盘顺序（旧→新）读全部活动。调用方须持锁。
func loadSharedActivityLocked() []sharedActivityEntry {
	b, err := os.ReadFile(sharedActivityPath())
	if err != nil {
		return nil
	}
	var out []sharedActivityEntry
	for _, line := range strings.Split(string(b), "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		var e sharedActivityEntry
		if json.Unmarshal([]byte(line), &e) == nil && e.Project != "" {
			if e.SHA256 == "" {
				e.SHA256 = e.SHA
			}
			if e.SHA == "" {
				e.SHA = e.SHA256
			}
			out = append(out, e)
		}
	}
	return out
}

func loadSharedActivity() []sharedActivityEntry {
	sharedAreaMu.Lock()
	defer sharedAreaMu.Unlock()
	return loadSharedActivityLocked()
}

// sharedAreaSecretRel 判断相对路径是否密钥/内部文件（共享区永不列出）。
func sharedAreaSecretRel(rel string) bool {
	rel = filepath.ToSlash(rel)
	if rel == "owners.json" || rel == "activity.jsonl" {
		return true
	}
	for _, seg := range strings.Split(rel, "/") {
		low := strings.ToLower(seg)
		if seg == "" || strings.HasPrefix(seg, ".") ||
			strings.Contains(low, "secret") || strings.Contains(low, "token") ||
			strings.Contains(low, "password") || strings.Contains(low, "credential") ||
			strings.Contains(low, "private_key") || strings.Contains(low, "api_key") ||
			strings.Contains(low, "apikey") || low == "id_rsa" || low == "id_ed25519" ||
			strings.HasSuffix(low, ".key") || strings.HasSuffix(low, ".pem") ||
			strings.HasSuffix(low, ".keystore") || strings.HasSuffix(low, ".jks") ||
			strings.HasSuffix(low, ".p12") || strings.HasSuffix(low, ".pfx") ||
			strings.HasSuffix(low, ".ppk") || strings.HasSuffix(low, ".tmp") {
			return true
		}
	}
	return false
}

var sharedAreaKindByExt = map[string]string{
	// 作品/中间版产物
	".apk": "artifact", ".aab": "artifact", ".exe": "artifact", ".msi": "artifact",
	".zip": "artifact", ".7z": "artifact", ".rar": "artifact", ".tar": "artifact",
	".gz": "artifact", ".dmg": "artifact", ".ipa": "artifact", ".deb": "artifact",
	".jar": "artifact", ".war": "artifact",
	// 源码
	".go": "source", ".java": "source", ".kt": "source", ".kts": "source",
	".dart": "source", ".js": "source", ".ts": "source", ".tsx": "source",
	".jsx": "source", ".vue": "source", ".py": "source", ".c": "source",
	".h": "source", ".cpp": "source", ".cs": "source", ".php": "source",
	".rb": "source", ".rs": "source", ".swift": "source", ".html": "source",
	".htm": "source", ".css": "source", ".scss": "source", ".xml": "source",
	".json": "source", ".yaml": "source", ".yml": "source", ".toml": "source",
	".gradle": "source", ".sql": "source", ".sh": "source", ".bat": "source",
	".ps1": "source",
	// 文档
	".md": "doc", ".txt": "doc", ".pdf": "doc", ".doc": "doc", ".docx": "doc",
	".xls": "doc", ".xlsx": "doc", ".ppt": "doc", ".pptx": "doc", ".csv": "doc",
	// 媒体
	".png": "media", ".jpg": "media", ".jpeg": "media", ".gif": "media",
	".webp": "media", ".svg": "media", ".ico": "media", ".mp3": "media",
	".wav": "media", ".mp4": "media", ".mov": "media", ".webm": "media",
}

func sharedAreaKind(name string) string {
	if k, ok := sharedAreaKindByExt[strings.ToLower(filepath.Ext(name))]; ok {
		return k
	}
	return "other"
}

// sharedAreaCleanProject 校验 list/activity 的 project 过滤参数（允许作品目录名，仍禁穿越/密钥段）。
func sharedAreaCleanProject(s string) (string, bool) {
	s = strings.TrimSpace(strings.ReplaceAll(s, "\\", "/"))
	if s == "" {
		return "", true // 空 = 全部项目
	}
	if strings.HasPrefix(s, "/") || strings.Contains(s, ":") {
		return "", false
	}
	clean := filepath.ToSlash(filepath.Clean(s))
	if clean == "." || clean == ".." || strings.HasPrefix(clean, "../") || strings.Contains(clean, "/../") {
		return "", false
	}
	if sharedAreaSecretRel(clean) {
		return "", false
	}
	return clean, true
}

type sharedAreaFile struct {
	Project    string
	Path       string // 项目内相对路径；根目录散文件 project="" 时为文件名
	Abs        string
	Size       int64
	ModifiedAt time.Time
}

// scanSharedArea 扫描共享区全部文件（跳过密钥/内部/符号链接），project 非空时只扫该项目。
func scanSharedArea(project string) []sharedAreaFile {
	root := sharedCodeRoot()
	var out []sharedAreaFile
	scanDir := func(proj, dir string) {
		filepath.Walk(dir, func(p string, fi os.FileInfo, err error) error {
			if err != nil {
				return nil
			}
			rel, rerr := filepath.Rel(dir, p)
			if rerr != nil || rel == "." {
				return nil
			}
			rel = filepath.ToSlash(rel)
			full := rel
			if proj != "" {
				full = proj + "/" + rel
			}
			if fi.IsDir() {
				if sharedAreaSecretRel(full) {
					return filepath.SkipDir
				}
				return nil
			}
			if fi.Mode()&os.ModeSymlink != 0 || sharedAreaSecretRel(full) {
				return nil
			}
			out = append(out, sharedAreaFile{Project: proj, Path: rel, Abs: p,
				Size: fi.Size(), ModifiedAt: fi.ModTime()})
			return nil
		})
	}
	if project != "" {
		scanDir(project, filepath.Join(root, filepath.FromSlash(project)))
		return out
	}
	ents, err := os.ReadDir(root)
	if err != nil {
		return out
	}
	for _, e := range ents {
		if e.Type()&os.ModeSymlink != 0 || sharedAreaSecretRel(e.Name()) {
			continue
		}
		if e.IsDir() {
			scanDir(e.Name(), filepath.Join(root, e.Name()))
		} else if fi, ferr := e.Info(); ferr == nil {
			out = append(out, sharedAreaFile{Project: "", Path: e.Name(),
				Abs: filepath.Join(root, e.Name()), Size: fi.Size(), ModifiedAt: fi.ModTime()})
		}
	}
	return out
}

func sharedAreaFileSHA(abs string, size int64) string {
	if size > sharedAreaHashMaxSize {
		return ""
	}
	f, err := os.Open(abs)
	if err != nil {
		return ""
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return ""
	}
	return hex.EncodeToString(h.Sum(nil))
}

// sharedAreaLastByKey 每文件最近一条活动，key=project+"/"+path。
func sharedAreaLastByKey(entries []sharedActivityEntry) map[string]sharedActivityEntry {
	m := map[string]sharedActivityEntry{}
	for _, e := range entries { // 旧→新，后写覆盖
		m[e.Project+"/"+e.Path] = e
	}
	return m
}

func sharedAreaFileRow(f sharedAreaFile, meta collabMeta, last map[string]sharedActivityEntry, withSHA bool) map[string]any {
	key := f.Path
	if f.Project != "" {
		key = f.Project + "/" + f.Path
	}
	kind := sharedAreaKind(f.Path)
	_, cleanOK := collabCleanRel(key)
	readable := cleanOK && f.Size <= 2<<20 && (kind == "source" || kind == "doc")
	row := map[string]any{
		"project": f.Project, "path": f.Path, "name": filepath.Base(f.Path),
		"ext": strings.ToLower(filepath.Ext(f.Path)), "kind": kind,
		"size": f.Size, "owner": meta.Owners[key],
		"modified_at": f.ModifiedAt.Format("2006-01-02 15:04:05"),
		"readable":    readable, // true 时可 shared_code_read 读内容；作品文件只有元数据
		"last_writer": "", "last_action": "", "last_activity_at": "",
	}
	if withSHA {
		row["sha256"] = sharedAreaFileSHA(f.Abs, f.Size)
	}
	if e, ok := last[key]; ok {
		row["last_writer"] = e.Who
		row["last_action"] = e.Action
		row["last_activity_at"] = e.Time
		if row["owner"] == "" {
			row["owner"] = e.Owner
		}
	}
	return row
}

// sharedAreaProjectRows 项目汇总：文件数/分类数/总大小/归属人/最近活动。
func sharedAreaProjectRows(files []sharedAreaFile, meta collabMeta, entries []sharedActivityEntry) []map[string]any {
	type agg struct {
		row     map[string]any
		owners  map[string]bool
		updated time.Time
	}
	byProj := map[string]*agg{}
	var names []string
	get := func(name string) *agg {
		if a, ok := byProj[name]; ok {
			return a
		}
		a := &agg{owners: map[string]bool{}, row: map[string]any{
			"name": name, "file_count": 0, "source_count": 0, "artifact_count": 0,
			"total_size": int64(0), "updated_at": "", "last_activity": nil}}
		byProj[name] = a
		names = append(names, name)
		return a
	}
	// 空项目目录也列出
	if ents, err := os.ReadDir(sharedCodeRoot()); err == nil {
		for _, e := range ents {
			if e.IsDir() && e.Type()&os.ModeSymlink == 0 && !sharedAreaSecretRel(e.Name()) {
				get(e.Name())
			}
		}
	}
	for _, f := range files {
		if f.Project == "" {
			continue
		}
		a := get(f.Project)
		a.row["file_count"] = a.row["file_count"].(int) + 1
		switch sharedAreaKind(f.Path) {
		case "source":
			a.row["source_count"] = a.row["source_count"].(int) + 1
		case "artifact":
			a.row["artifact_count"] = a.row["artifact_count"].(int) + 1
		}
		a.row["total_size"] = a.row["total_size"].(int64) + f.Size
		if f.ModifiedAt.After(a.updated) {
			a.updated = f.ModifiedAt
		}
		if o := meta.Owners[f.Project+"/"+f.Path]; o != "" {
			a.owners[o] = true
		}
	}
	for _, e := range entries { // 旧→新，最终留下最近一条
		if a, ok := byProj[e.Project]; ok {
			a.row["last_activity"] = e
			if e.Who != "" {
				a.owners[e.Who] = true
			}
		}
	}
	sort.Strings(names)
	rows := []map[string]any{}
	for _, n := range names {
		a := byProj[n]
		if !a.updated.IsZero() {
			a.row["updated_at"] = a.updated.Format("2006-01-02 15:04:05")
		}
		owners := []string{}
		for o := range a.owners {
			owners = append(owners, o)
		}
		sort.Strings(owners)
		a.row["owners"] = owners
		rows = append(rows, a.row)
	}
	return rows
}

// sharedAreaMemberRows 全员在线状态 + 每人最近在改哪个文件（owners/活动推断，非实时编辑锁）。
func sharedAreaMemberRows(c *tgCtx, entries []sharedActivityEntry) []map[string]any {
	lastByWho := map[string]sharedActivityEntry{}
	recentCount := map[string]int{}
	cutoff := time.Now().Add(-24 * time.Hour).UnixMilli()
	for _, e := range entries {
		lastByWho[e.Who] = e
		if e.TS >= cutoff {
			recentCount[e.Who]++
		}
	}
	members := append([]map[string]any{}, c.d.Members...)
	sortByID(members)
	rows := []map[string]any{}
	for _, m := range members {
		name := strOf(m, "name")
		pending := 0
		for _, mn := range c.d.Mentions {
			if int64(num(mn["to_member_id"])) == idOf(m) &&
				(strOf(mn, "status") == "pending" || (strOf(mn, "status") == "acked" && num(mn["must_reply"]) != 0)) {
				pending++
			}
		}
		row := presenceSummaryRow(c.scope, c.d, m)
		row["role"] = m["role"]
		row["duty"] = m["duty"]
		row["last_seen"] = m["last_seen"]
		row["pending_must_reply"] = pending
		row["activity_count_24h"] = recentCount[name]
		row["active_recent"] = false
		row["last_activity"] = nil
		if e, ok := lastByWho[name]; ok {
			row["last_activity"] = e
			row["active_recent"] = e.TS >= time.Now().Add(-sharedAreaActiveWindow).UnixMilli()
		}
		rows = append(rows, row)
	}
	return rows
}

func sharedAreaLimit(input map[string]any, def, max int) int {
	n := int(num(input["limit"]))
	if n <= 0 {
		return def
	}
	if n > max {
		return max
	}
	return n
}

func handleSharedArea(w http.ResponseWriter, c *tgCtx, action string, input map[string]any) bool {
	switch action {
	case "shared_area_status":
		files := scanSharedArea("")
		meta := loadCollabMeta()
		entries := loadSharedActivity()
		projects := sharedAreaProjectRows(files, meta, entries)
		members := sharedAreaMemberRows(c, entries)
		online := 0
		for _, m := range members {
			if m["online"] == true {
				online++
			}
		}
		var totalSize int64
		src, art := 0, 0
		for _, f := range files {
			totalSize += f.Size
			switch sharedAreaKind(f.Path) {
			case "source":
				src++
			case "artifact":
				art++
			}
		}
		recent := []sharedActivityEntry{}
		for i := len(entries) - 1; i >= 0 && len(recent) < 20; i-- {
			recent = append(recent, entries[i])
		}
		writeJSON(w, map[string]any{"ok": true, "version": Version, "server_time": nowBj(),
			"shared_root": "数据/共用代码", "projects": projects, "members": members,
			"recent_activity": recent,
			"totals": map[string]any{"project_count": len(projects), "file_count": len(files),
				"source_count": src, "artifact_count": art, "total_size": totalSize,
				"member_count": len(members), "online_count": online},
			"actions": []string{"shared_area_status", "shared_area_list", "shared_area_activity",
				"shared_code_list", "shared_code_read", "shared_code_write"}})
		return true
	case "shared_area_list":
		project, ok := sharedAreaCleanProject(inStr(input, "project", ""))
		if !ok {
			tgFail(w, "project 不合法", 400)
			return true
		}
		kind := strings.TrimSpace(inStr(input, "kind", ""))
		if kind != "" && kind != "source" && kind != "artifact" && kind != "doc" && kind != "media" && kind != "other" {
			tgFail(w, "kind 只能是 source/artifact/doc/media/other", 400)
			return true
		}
		files := scanSharedArea(project)
		meta := loadCollabMeta()
		entries := loadSharedActivity()
		last := sharedAreaLastByKey(entries)
		// 最近修改在前，同刻按 project/path 稳定排序
		sort.Slice(files, func(i, j int) bool {
			if !files[i].ModifiedAt.Equal(files[j].ModifiedAt) {
				return files[i].ModifiedAt.After(files[j].ModifiedAt)
			}
			if files[i].Project != files[j].Project {
				return files[i].Project < files[j].Project
			}
			return files[i].Path < files[j].Path
		})
		rows := []map[string]any{}
		total := 0
		for _, f := range files {
			if kind != "" && sharedAreaKind(f.Path) != kind {
				continue
			}
			total++
		}
		limit := sharedAreaLimit(input, sharedAreaListDefLimit, sharedAreaListMaxLimit)
		offset := int(num(input["offset"]))
		if offset < 0 {
			offset = 0
		}
		skipped := 0
		for _, f := range files {
			if kind != "" && sharedAreaKind(f.Path) != kind {
				continue
			}
			if skipped < offset {
				skipped++
				continue
			}
			if len(rows) >= limit {
				break
			}
			rows = append(rows, sharedAreaFileRow(f, meta, last, true))
		}
		writeJSON(w, map[string]any{"ok": true, "version": Version, "server_time": nowBj(),
			"project": project, "kind": kind,
			"projects": sharedAreaProjectRows(scanSharedArea(""), meta, entries),
			"files":    rows, "count": len(rows), "total_count": total,
			"offset": offset, "limit": limit, "truncated": offset+len(rows) < total})
		return true
	case "shared_area_activity":
		project, ok := sharedAreaCleanProject(inStr(input, "project", ""))
		if !ok {
			tgFail(w, "project 不合法", 400)
			return true
		}
		who := strings.TrimSpace(inStr(input, "who", ""))
		sinceTS := int64(num(input["since_ts"]))
		entries := loadSharedActivity()
		rows := []sharedActivityEntry{}
		total := 0
		limit := sharedAreaLimit(input, sharedAreaDefaultLimit, sharedAreaActivityMax)
		for i := len(entries) - 1; i >= 0; i-- { // 最新在前
			e := entries[i]
			if project != "" && e.Project != project {
				continue
			}
			if who != "" && e.Who != who {
				continue
			}
			if sinceTS > 0 && e.TS <= sinceTS {
				continue
			}
			total++
			if len(rows) < limit {
				rows = append(rows, e)
			}
		}
		writeJSON(w, map[string]any{"ok": true, "version": Version, "server_time": nowBj(),
			"project": project, "who": who, "activity": rows,
			"count": len(rows), "total_count": total, "limit": limit,
			"truncated": len(rows) < total})
		return true
	}
	return false
}
