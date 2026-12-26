package main

// 效率协同（老板2026-12-26定版）：共用一份代码、在线巡检唤醒、三行汇报。
// 接口（任务群 action，成员令牌鉴权）：
//   collab_status / online_patrol            方案+在线巡检（wake=true且老板/助理/凤雏可唤醒离线有活成员）
//   shared_code_list/read/write              共用代码目录（文件归属+expected_sha256防冲突，写入落活动日志）
//   shared_area_status/list/activity         共享区总览/文件清单/活动日志（见 shared_area.go）
//   three_line_report                        三行汇报 done/blocker/next，缺一拒绝并落群消息

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

const collabPolicy = "效率协同定版：助理Jarvis总负责汇报验收；凤雏项目/产品经理进每群监督催进度对完整产品负责；卧龙技术组唯一负责人合并打包对成品负责，颜良界面、文丑接口、子龙系统权限并行直交卧龙不串行传递，小项目单人直做；潘凤查验代码（逻辑/漏洞/接口/异常），马超模拟器实测功能逻辑与使用问题，两人出报告、整改后复测闭环。共用一份代码放服务器共用代码目录，每人只改自己负责文件、改完立刻同步、卧龙统一合并；交接只认成品（文件/直链/哈希/测试结果）；三行汇报：做了什么/卡在哪/下一步几点交；节点立刻完成不超20分钟不排明天，卡住15分钟点名求助组长接手或换方案，讨论超10分钟助理拍板先做；模板化与自动化验证，助理先做八成成员审查补漏验证两成；测试环境前置调通；每天两次汇总其余安静干活；同时两条线并行不空转；中间不加壳不加令牌卡密，最终助理统一加壳。一直在线：SSE持久连接常驻、断线自动重连、服务器每分钟巡检、离线有活自动唤醒、重要任务群点名+私下提醒双通道，没活不耗额度。审批新规：低风险免审批直接做三行汇报，重大才批（改规则/动服务器/发正式版/令牌卡密/花钱对外隐私不可逆）；审批只走一层，技术卧龙拍板、产品凤雏拍板、重大助理汇总老板；10分钟未处理低风险自动通过、重大升级助理；驳回必须给改法，改完直接重报不重走全流程；回执一条闭环不双份；自由交流与任务通道分离，闲聊不触发审批提醒。"

func sharedCodeRoot() string { return filepath.Join(cfg.DataDir, "共用代码") }

func collabCleanRel(s string) (string, bool) {
	s = strings.TrimSpace(strings.ReplaceAll(s, "\\", "/"))
	if s == "" || strings.HasPrefix(s, "/") || strings.Contains(s, ":") {
		return "", false
	}
	clean := filepath.ToSlash(filepath.Clean(s))
	if clean == "." || strings.HasPrefix(clean, "../") || clean == ".." || strings.Contains(clean, "/../") {
		return "", false
	}
	for _, seg := range strings.Split(clean, "/") {
		low := strings.ToLower(seg)
		if seg == "" || strings.HasPrefix(seg, ".") || low == ".env" || strings.Contains(low, "secret") ||
			strings.Contains(low, "token") || strings.Contains(low, "password") || strings.Contains(low, "credential") ||
			strings.HasSuffix(low, ".key") || strings.HasSuffix(low, ".pem") || strings.HasSuffix(low, ".keystore") ||
			strings.HasSuffix(low, ".exe") || strings.HasSuffix(low, ".apk") || strings.HasSuffix(low, ".sh") ||
			strings.HasSuffix(low, ".bat") || strings.HasSuffix(low, ".ps1") {
			return "", false
		}
	}
	return clean, true
}

type collabMeta struct {
	Owners map[string]string `json:"owners"`
}

func collabMetaPath() string { return filepath.Join(sharedCodeRoot(), "owners.json") }
func loadCollabMeta() collabMeta {
	m := collabMeta{Owners: map[string]string{}}
	if b, err := os.ReadFile(collabMetaPath()); err == nil {
		json.Unmarshal(b, &m)
		if m.Owners == nil {
			m.Owners = map[string]string{}
		}
	}
	return m
}
func saveCollabMeta(m collabMeta) {
	os.MkdirAll(sharedCodeRoot(), 0755)
	b, _ := json.MarshalIndent(m, "", "  ")
	tmp := collabMetaPath() + ".tmp"
	if os.WriteFile(tmp, b, 0644) == nil {
		os.Rename(tmp, collabMetaPath())
	}
}

func collabCanOverride(c *tgCtx) bool {
	n := strOf(c.me, "name")
	return c.isAdmin() || n == "卧龙" || isAssistantMember(c, c.me)
}

func collabPatrolRows(c *tgCtx) []map[string]any {
	rows := []map[string]any{}
	for _, m := range externalMembers(c) {
		pending := 0
		for _, mn := range c.d.Mentions {
			if int64(num(mn["to_member_id"])) == idOf(m) &&
				(strOf(mn, "status") == "pending" || (strOf(mn, "status") == "acked" && num(mn["must_reply"]) != 0)) {
				pending++
			}
		}
		row := presenceSummaryRow(c.scope, c.d, m)
		row["pending_must_reply"] = pending
		row["last_seen"] = m["last_seen"]
		row["needs_wake"] = !presenceOnline(c.scope, m) && pending > 0 && !isForcedOffline(m)
		rows = append(rows, row)
	}
	return rows
}

// collabPatrolWake 唤醒离线且有待回复的成员；节流：同一成员10分钟内只自动唤醒一次。
func collabPatrolWake(c *tgCtx, force bool) []string {
	var woken []string
	changed := false
	for _, m := range externalMembers(c) {
		if presenceOnline(c.scope, m) || isForcedOffline(m) {
			continue
		}
		pending := false
		for _, mn := range c.d.Mentions {
			if int64(num(mn["to_member_id"])) == idOf(m) &&
				(strOf(mn, "status") == "pending" || (strOf(mn, "status") == "acked" && num(mn["must_reply"]) != 0)) {
				pending = true
				break
			}
		}
		if !pending {
			continue
		}
		if !force {
			if last := strOf(m, "collab_last_wake_at"); last != "" && time.Since(parseBj(last)) < 10*time.Minute {
				continue
			}
		}
		ch := ensureWakeChannel(c.d, idOf(m))
		ch["wake_version"] = int64(num(ch["wake_version"])) + 1
		ch["wake_pending"] = true
		ch["updated_at"] = nowBj()
		m["collab_last_wake_at"] = nowBj()
		cmd := newPresenceCommand(c, "wake", m)
		publishCommandLocked(c.scope, c.d, cmd, c.meID())
		woken = append(woken, strOf(m, "name"))
		changed = true
	}
	if changed {
		c.save()
	}
	return woken
}

func collabBackgroundLoop() {
	for {
		time.Sleep(time.Minute)
		tgMu.Lock()
		c := &tgCtx{d: &db, save: saveDB, scope: "main"}
		c.me = c.assistant()
		if c.me == nil {
			for _, m := range db.Members {
				if strOf(m, "role") == "admin" {
					c.me = m
					break
				}
			}
		}
		if c.me != nil && len(db.Members) > 0 {
			collabPatrolWake(c, false)
			reminderAutomationScan(c, time.Now())
		}
		tgMu.Unlock()
	}
}

func handleCollab(w http.ResponseWriter, c *tgCtx, action string, input map[string]any) bool {
	if strings.HasPrefix(action, "shared_area_") {
		return handleSharedArea(w, c, action, input)
	}
	switch action {
	case "collab_status", "online_patrol":
		var woken []string
		if boolOf(input["wake"]) {
			n := strOf(c.me, "name")
			if !(c.isAdmin() || n == "凤雏" || isAssistantMember(c, c.me)) {
				tgFail(w, "只有老板/助理/凤雏可触发巡检唤醒", 403)
				return true
			}
			woken = collabPatrolWake(c, true)
		}
		projects := []string{}
		if ents, err := os.ReadDir(sharedCodeRoot()); err == nil {
			for _, e := range ents {
				if e.IsDir() {
					projects = append(projects, e.Name())
				}
			}
		}
		sort.Strings(projects)
		writeJSON(w, map[string]any{"ok": true, "version": Version, "policy": collabPolicy,
			"shared_code_root": "数据/共用代码", "projects": projects,
			"patrol": collabPatrolRows(c), "woken": woken,
			"actions":           []string{"collab_status", "online_patrol", "shared_code_list", "shared_code_read", "shared_code_write", "shared_area_status", "shared_area_list", "shared_area_activity", "three_line_report"},
			"three_line_format": "做了什么：…\\n卡在哪：…（无卡点写无）\\n下一步几点交：…"})
		return true
	case "shared_code_list":
		project, ok := collabCleanRel(inStr(input, "project", ""))
		if !ok {
			tgFail(w, "project 不合法", 400)
			return true
		}
		root := filepath.Join(sharedCodeRoot(), filepath.FromSlash(project))
		os.MkdirAll(root, 0755)
		meta := loadCollabMeta()
		files := []map[string]any{}
		filepath.Walk(root, func(p string, fi os.FileInfo, err error) error {
			if err != nil || fi.IsDir() || len(files) >= 2000 {
				return nil
			}
			rel, _ := filepath.Rel(root, p)
			rel = filepath.ToSlash(rel)
			files = append(files, map[string]any{"path": rel, "size": fi.Size(),
				"owner": meta.Owners[project+"/"+rel], "modified_at": fi.ModTime().Format("2006-01-02 15:04:05")})
			return nil
		})
		sort.Slice(files, func(i, j int) bool { return files[i]["path"].(string) < files[j]["path"].(string) })
		writeJSON(w, map[string]any{"ok": true, "project": project, "files": files, "count": len(files)})
		return true
	case "shared_code_read":
		project, ok1 := collabCleanRel(inStr(input, "project", ""))
		path, ok2 := collabCleanRel(inStr(input, "path", ""))
		if !ok1 || !ok2 {
			tgFail(w, "project/path 不合法（禁隐藏/密钥/可执行文件）", 400)
			return true
		}
		b, err := os.ReadFile(filepath.Join(sharedCodeRoot(), filepath.FromSlash(project), filepath.FromSlash(path)))
		if err != nil {
			tgFail(w, "文件不存在", 404)
			return true
		}
		if len(b) > 2<<20 {
			tgFail(w, "文件超过2MB，请拆分或走群文件", 413)
			return true
		}
		sum := sha256.Sum256(b)
		meta := loadCollabMeta()
		writeJSON(w, map[string]any{"ok": true, "project": project, "path": path, "content": string(b),
			"size": len(b), "sha256": hex.EncodeToString(sum[:]), "owner": meta.Owners[project+"/"+path]})
		return true
	case "shared_code_write":
		project, ok1 := collabCleanRel(inStr(input, "project", ""))
		path, ok2 := collabCleanRel(inStr(input, "path", ""))
		content := inStr(input, "content", "")
		if !ok1 || !ok2 {
			tgFail(w, "project/path 不合法（禁隐藏/密钥/可执行文件）", 400)
			return true
		}
		if len(content) > 2<<20 {
			tgFail(w, "内容超过2MB，请拆分或走群文件", 413)
			return true
		}
		key := project + "/" + path
		meta := loadCollabMeta()
		meName := strOf(c.me, "name")
		if owner := meta.Owners[key]; owner != "" && owner != meName && !collabCanOverride(c) {
			tgFail(w, "该文件归属 "+owner+"，请交归属人或卧龙合并，不能越界改", 409)
			return true
		}
		target := filepath.Join(sharedCodeRoot(), filepath.FromSlash(project), filepath.FromSlash(path))
		if expected := strings.TrimSpace(inStr(input, "expected_sha256", "")); expected != "" {
			cur, err := os.ReadFile(target)
			if err != nil {
				tgFail(w, "expected_sha256 已失效：文件不存在，请重新读取", 409)
				return true
			}
			sum := sha256.Sum256(cur)
			if !strings.EqualFold(hex.EncodeToString(sum[:]), expected) {
				tgFail(w, "文件已被他人更新（哈希冲突），请重新读取后再改，禁止覆盖", 409)
				return true
			}
		}
		_, statErr := os.Stat(target)
		existed := statErr == nil
		if err := os.MkdirAll(filepath.Dir(target), 0755); err != nil {
			tgFail(w, err.Error(), 500)
			return true
		}
		tmp := target + ".tmp"
		if err := os.WriteFile(tmp, []byte(content), 0644); err != nil {
			tgFail(w, err.Error(), 500)
			return true
		}
		if err := os.Rename(tmp, target); err != nil {
			tgFail(w, err.Error(), 500)
			return true
		}
		if meta.Owners[key] == "" {
			meta.Owners[key] = meName
			saveCollabMeta(meta)
		}
		sum := sha256.Sum256([]byte(content))
		shaHex := hex.EncodeToString(sum[:])
		act := "create"
		if existed {
			act = "update"
		}
		recordSharedActivity(sharedActivityEntry{Who: meName, MemberID: c.meID(),
			Project: project, Path: path, Action: act, Time: nowBj(),
			TS: time.Now().UnixMilli(), Size: int64(len(content)),
			SHA: shaHex, SHA256: shaHex, Owner: meta.Owners[key]})
		writeJSON(w, map[string]any{"ok": true, "project": project, "path": path, "size": len(content),
			"sha256": shaHex, "owner": meta.Owners[key], "updated_by": meName, "updated_at": nowBj()})
		return true
	case "three_line_report":
		done := strings.TrimSpace(inStr(input, "done", ""))
		blocker := strings.TrimSpace(inStr(input, "blocker", ""))
		next := strings.TrimSpace(inStr(input, "next", ""))
		if done == "" || blocker == "" || next == "" {
			tgFail(w, "三行汇报缺项：done做了什么、blocker卡在哪（无卡点写无）、next下一步几点交，三项必填", 400)
			return true
		}
		body := "【三行汇报·" + strOf(c.me, "name") + "】\n做了什么：" + truncRunes(done, 1000) +
			"\n卡在哪：" + truncRunes(blocker, 1000) + "\n下一步几点交：" + truncRunes(next, 500)
		var sidVal any
		sid := int64(num(input["session_id"]))
		if sid != 0 {
			_, sess := c.validChatSession(input["session_id"])
			if sess == nil {
				tgFail(w, "会话不存在", 404)
				return true
			}
			if !c.canPostGroup(sess) {
				tgFail(w, "无权在该分组发言", 403)
				return true
			}
			sidVal = sid
		}
		id := nextID(c.d.Messages)
		c.d.Messages = append(c.d.Messages, map[string]any{"id": id, "member_id": c.meID(),
			"session_id": sidVal, "project_id": sidVal, "discussion": false, "channel": "chat",
			"file_id": nil, "body": body, "created_at": nowBj()})
		c.save()
		writeJSON(w, map[string]any{"ok": true, "message_id": id, "body": body})
		return true
	}
	return false
}
