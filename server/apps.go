package main

// 多软件数据隔离：每个软件独立数据文件 数据/软件数据/<软件名>.json，互不串数据。
// 接口：GET /api/apps 列表；POST /api/apps?name= 新建；
// GET /api/apps/<名>/status|export；POST /api/apps/<名>/import|backup|send；
// /apps/<名>/taskgroup/api.php?action=... 任务群完整接口，只读写该软件隔离数据。

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode"
)

var appMu sync.Mutex
var appDBs = map[string]*DB{}

// 预置隔离软件（各自独立数据文件）
var seedApps = []string{"Muse中心", "Muse任务群", "卡密管理", "手机语音助手", "在线软件下载管理", "服务器管理"}

func validAppName(n string) bool {
	if n == "" || len([]rune(n)) > 32 || strings.Contains(n, "..") {
		return false
	}
	for _, r := range n {
		if unicode.IsLetter(r) || unicode.IsDigit(r) || r == '-' || r == '_' {
			continue
		}
		return false
	}
	return true
}
func appDir() string { return filepath.Join(cfg.DataDir, "软件数据") }
func appPath(n string) string {
	return filepath.Join(appDir(), n+".json")
}
func loadApp(n string) *DB {
	appMu.Lock()
	defer appMu.Unlock()
	if d, ok := appDBs[n]; ok {
		return d
	}
	d := &DB{}
	if b, err := os.ReadFile(appPath(n)); err == nil {
		json.Unmarshal(b, d)
	}
	normalizeDB(d)
	appDBs[n] = d
	return d
}
func saveApp(n string) {
	d := appDBs[n]
	os.MkdirAll(appDir(), 0755)
	b, _ := json.MarshalIndent(d, "", " ")
	tmp := appPath(n) + ".tmp"
	os.WriteFile(tmp, b, 0644)
	os.Rename(tmp, appPath(n))
}
func ensureSeedApps() {
	os.MkdirAll(appDir(), 0755)
	// Muse中心隔离空间为空而主数据已有（迁移后）时同步一份，互不影响后续
	if d := loadApp("Muse中心"); len(d.Messages) == 0 && len(db.Messages) > 0 {
		appMu.Lock()
		*d = db
		saveApp("Muse中心")
		appMu.Unlock()
	}
	for _, n := range seedApps {
		loadApp(n)
		appMu.Lock()
		if _, err := os.Stat(appPath(n)); err != nil {
			saveApp(n)
		}
		appMu.Unlock()
	}
}
func isSupersededDivisionRule(content string) bool {
	assistant := strings.Contains(content, "助理只负责验收项目") || strings.Contains(content, "助理：只负责验收项目")
	manager := strings.Contains(content, "凤雏是项目经理") || strings.Contains(content, "凤雏（项目经理）")
	tester := strings.Contains(content, "潘凤是测试兼检验员") || strings.Contains(content, "潘凤（测试兼检验员）")
	return assistant && manager && tester
}
func normalizeDB(d *DB) {
	if d.Members == nil {
		d.Members = []map[string]any{}
	}
	if d.Messages == nil {
		d.Messages = []map[string]any{}
	}
	if d.Mentions == nil {
		d.Mentions = []map[string]any{}
	}
	if d.Tasks == nil {
		d.Tasks = []map[string]any{}
	}
	if d.Cards == nil {
		d.Cards = []map[string]any{}
	}
	if d.Voice == nil {
		d.Voice = []map[string]any{}
	}
	if d.Files == nil {
		d.Files = []map[string]any{}
	}
	if d.Memory == nil {
		d.Memory = []map[string]any{}
	}
	if d.Sessions == nil {
		d.Sessions = []map[string]any{}
	}
	if d.CustomRules == nil {
		d.CustomRules = []map[string]any{}
	} else {
		keep := d.CustomRules[:0]
		for _, r := range d.CustomRules {
			if !isSupersededDivisionRule(strOf(r, "content")) {
				keep = append(keep, r)
			}
		}
		d.CustomRules = keep
	}
	if d.RuleOverrides == nil {
		d.RuleOverrides = []map[string]any{}
	} else {
		d.RuleOverrides = mergeRuleOverrides(nil, d.RuleOverrides)
	}
	if d.SplitRequests == nil {
		d.SplitRequests = []map[string]any{}
	}
	if d.SplitEvents == nil {
		d.SplitEvents = []map[string]any{}
	}
	if d.Templates == nil {
		d.Templates = []map[string]any{}
	}
	if d.WakeChannels == nil {
		d.WakeChannels = []map[string]any{}
	}
	if d.CkSettings == nil {
		d.CkSettings = []map[string]any{}
	}
	if d.CkTokens == nil {
		d.CkTokens = []map[string]any{}
	}
	if d.CkAudit == nil {
		d.CkAudit = []map[string]any{}
	}
	if d.CkNonces == nil {
		d.CkNonces = []map[string]any{}
	}
	if d.XzDevices == nil {
		d.XzDevices = []map[string]any{}
	}
	if d.XzCmds == nil {
		d.XzCmds = []map[string]any{}
	}
	if d.XzAsr == nil {
		d.XzAsr = []map[string]any{}
	}
	if d.Discussions == nil {
		d.Discussions = []map[string]any{}
	}
	if d.PresenceCommands == nil {
		d.PresenceCommands = []map[string]any{}
	}
	archiveStaleBroadcastMentions(d)
	normalizeApprovals(d)
	backfillApprovalsFromMessages(d)
	// 历史数据回填：旧讨论消息标 discussion，旧提及补 session_id/discussion，防串话
	msgSession := map[int64]int64{}
	msgDisc := map[int64]bool{}
	for _, m := range d.Messages {
		if isDiscussText(strOf(m, "body")) && m["discussion"] == nil {
			m["discussion"] = true
		}
		if strOf(m, "channel") == "" {
			m["channel"] = messageChannel(d, m)
		}
		msgSession[idOf(m)] = int64(num(m["session_id"]))
		msgDisc[idOf(m)] = messageIsDiscussion(d, m)
	}
	for _, mn := range d.Mentions {
		if _, ok := mn["session_id"]; !ok {
			mn["session_id"] = msgSession[int64(num(mn["message_id"]))]
		}
		if strOf(mn, "channel") == "" {
			if msgDisc[int64(num(mn["message_id"]))] {
				mn["channel"] = "discussion"
			} else {
				mn["channel"] = classifyChannel(strOf(mn, "body"), false, "")
			}
		}
		if _, ok := mn["discussion"]; !ok {
			mn["discussion"] = msgDisc[int64(num(mn["message_id"]))] || strOf(mn, "trigger_type") == "discussion"
		}
	}
}
func countsOf(d *DB) map[string]int {
	return map[string]int{"members": len(d.Members), "messages": len(d.Messages), "mentions": len(d.Mentions), "tasks": len(d.Tasks), "ck_cards": len(d.Cards), "xz_voice": len(d.Voice), "files": len(d.Files), "group_memory": len(d.Memory), "sessions": len(d.Sessions), "custom_rules": len(d.CustomRules), "rule_overrides": len(d.RuleOverrides), "wake_channels": len(d.WakeChannels), "ck_settings": len(d.CkSettings), "ck_tokens": len(d.CkTokens), "ck_audit": len(d.CkAudit), "xz_devices": len(d.XzDevices), "xz_cmds": len(d.XzCmds), "xz_asr": len(d.XzAsr), "discussions": len(d.Discussions), "presence_commands": len(d.PresenceCommands), "approvals": len(d.Approvals)}
}
func exportOf(d *DB) map[string]any {
	b, _ := json.Marshal(d)
	h := sha256.Sum256(b)
	return map[string]any{"ok": true, "version": Version, "sha256": hex.EncodeToString(h[:]), "counts": countsOf(d), "free_chat_enabled": d.FreeChatEnabled, "free_chat_updated_at": d.FreeChatUpdatedAt, "free_chat_updated_by": d.FreeChatUpdatedBy,
		"tables": map[string]any{"members": d.Members, "messages": d.Messages, "mentions": d.Mentions, "tasks": d.Tasks, "ck_cards": d.Cards, "xz_voice": d.Voice, "files": d.Files, "group_memory": d.Memory, "sessions": d.Sessions, "custom_rules": d.CustomRules, "rule_overrides": d.RuleOverrides, "split_requests": d.SplitRequests, "split_events": d.SplitEvents, "templates": d.Templates, "wake_channels": d.WakeChannels, "ck_settings": d.CkSettings, "ck_tokens": d.CkTokens, "ck_audit": d.CkAudit, "ck_nonces": d.CkNonces, "xz_devices": d.XzDevices, "xz_cmds": d.XzCmds, "xz_asr": d.XzAsr, "discussions": d.Discussions, "presence_commands": d.PresenceCommands, "approvals": d.Approvals}}
}
func importInto(d *DB, body []byte) error {
	var in struct {
		Tables            map[string][]map[string]any `json:"tables"`
		FreeChatEnabled   *bool                       `json:"free_chat_enabled"`
		FreeChatUpdatedAt string                      `json:"free_chat_updated_at"`
		FreeChatUpdatedBy int64                       `json:"free_chat_updated_by"`
	}
	if err := json.Unmarshal(body, &in); err != nil {
		return err
	}
	if in.Tables == nil {
		var nd DB
		if err := json.Unmarshal(body, &nd); err != nil {
			return err
		}
		d.Members = append(d.Members, nd.Members...)
		d.Messages = append(d.Messages, nd.Messages...)
		d.Mentions = append(d.Mentions, nd.Mentions...)
		d.Tasks = append(d.Tasks, nd.Tasks...)
		d.Cards = append(d.Cards, nd.Cards...)
		d.Voice = append(d.Voice, nd.Voice...)
		d.Files = append(d.Files, nd.Files...)
		d.Memory = append(d.Memory, nd.Memory...)
		d.Sessions = append(d.Sessions, nd.Sessions...)
		d.CustomRules = append(d.CustomRules, nd.CustomRules...)
		d.RuleOverrides = mergeRuleOverrides(d.RuleOverrides, nd.RuleOverrides)
		d.SplitRequests = append(d.SplitRequests, nd.SplitRequests...)
		d.SplitEvents = append(d.SplitEvents, nd.SplitEvents...)
		d.Templates = append(d.Templates, nd.Templates...)
		d.WakeChannels = append(d.WakeChannels, nd.WakeChannels...)
		d.CkSettings = append(d.CkSettings, nd.CkSettings...)
		d.CkTokens = append(d.CkTokens, nd.CkTokens...)
		d.CkAudit = append(d.CkAudit, nd.CkAudit...)
		d.CkNonces = append(d.CkNonces, nd.CkNonces...)
		d.XzDevices = append(d.XzDevices, nd.XzDevices...)
		d.XzCmds = append(d.XzCmds, nd.XzCmds...)
		d.XzAsr = append(d.XzAsr, nd.XzAsr...)
		d.Discussions = append(d.Discussions, nd.Discussions...)
		d.PresenceCommands = append(d.PresenceCommands, nd.PresenceCommands...)
		d.Approvals = append(d.Approvals, nd.Approvals...)
		d.FreeChatEnabled, d.FreeChatUpdatedAt, d.FreeChatUpdatedBy = nd.FreeChatEnabled, nd.FreeChatUpdatedAt, nd.FreeChatUpdatedBy
		return nil
	}
	d.Members = append(d.Members, in.Tables["members"]...)
	d.Messages = append(d.Messages, in.Tables["messages"]...)
	d.Mentions = append(d.Mentions, in.Tables["mentions"]...)
	d.Tasks = append(d.Tasks, in.Tables["tasks"]...)
	d.Cards = append(d.Cards, in.Tables["ck_cards"]...)
	d.Voice = append(d.Voice, in.Tables["xz_voice"]...)
	d.Files = append(d.Files, in.Tables["files"]...)
	d.Memory = append(d.Memory, in.Tables["group_memory"]...)
	d.Sessions = append(d.Sessions, in.Tables["sessions"]...)
	d.CustomRules = append(d.CustomRules, in.Tables["custom_rules"]...)
	d.RuleOverrides = mergeRuleOverrides(d.RuleOverrides, in.Tables["rule_overrides"])
	d.SplitRequests = append(d.SplitRequests, in.Tables["split_requests"]...)
	d.SplitEvents = append(d.SplitEvents, in.Tables["split_events"]...)
	d.Templates = append(d.Templates, in.Tables["templates"]...)
	d.WakeChannels = append(d.WakeChannels, in.Tables["wake_channels"]...)
	d.CkSettings = append(d.CkSettings, in.Tables["ck_settings"]...)
	d.CkTokens = append(d.CkTokens, in.Tables["ck_tokens"]...)
	d.CkAudit = append(d.CkAudit, in.Tables["ck_audit"]...)
	d.CkNonces = append(d.CkNonces, in.Tables["ck_nonces"]...)
	d.XzDevices = append(d.XzDevices, in.Tables["xz_devices"]...)
	d.XzCmds = append(d.XzCmds, in.Tables["xz_cmds"]...)
	d.XzAsr = append(d.XzAsr, in.Tables["xz_asr"]...)
	d.Discussions = append(d.Discussions, in.Tables["discussions"]...)
	d.PresenceCommands = append(d.PresenceCommands, in.Tables["presence_commands"]...)
	d.Approvals = append(d.Approvals, in.Tables["approvals"]...)
	if in.FreeChatEnabled != nil {
		d.FreeChatEnabled, d.FreeChatUpdatedAt, d.FreeChatUpdatedBy = *in.FreeChatEnabled, in.FreeChatUpdatedAt, in.FreeChatUpdatedBy
	}
	return nil
}
func appLog(n, msg string) {
	logf("[%s] %s", n, msg)
	os.MkdirAll(filepath.Join(cfg.DataDir, "日志"), 0755)
	f, err := os.OpenFile(filepath.Join(cfg.DataDir, "日志", "软件-"+n+".log"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0644)
	if err == nil {
		f.WriteString(time.Now().Format("2006-01-02 15:04:05") + " " + msg + "\n")
		f.Close()
	}
}
func appInfo(n string) map[string]any {
	d := loadApp(n)
	var size int64
	if fi, err := os.Stat(appPath(n)); err == nil {
		size = fi.Size()
	}
	return map[string]any{"name": n, "counts": countsOf(d), "sizeBytes": size, "sizeMB": float64(size) / 1048576,
		"dataFile": appPath(n), "api": "/apps/" + n + "/taskgroup/api.php", "isolated": true}
}
func listApps() []map[string]any {
	ensureSeedApps()
	names := map[string]bool{}
	for _, n := range seedApps {
		names[n] = true
	}
	if ents, err := os.ReadDir(appDir()); err == nil {
		for _, e := range ents {
			if strings.HasSuffix(e.Name(), ".json") {
				names[strings.TrimSuffix(e.Name(), ".json")] = true
			}
		}
	}
	var out []map[string]any
	for n := range names {
		out = append(out, appInfo(n))
	}
	sort.Slice(out, func(i, j int) bool { return out[i]["name"].(string) < out[j]["name"].(string) })
	return out
}

// handleApps 处理 /api/apps 与 /apps/<名>/...，返回 true 表示已处理
func handleApps(w http.ResponseWriter, r *http.Request, p, action string, body []byte) bool {
	if p == "/api/apps" {
		if r.Method == "POST" {
			n := r.URL.Query().Get("name")
			if !validAppName(n) {
				writeJSON(w, map[string]any{"ok": false, "msg": "软件名只能用中文/字母/数字/-/_，最长32字"})
				return true
			}
			loadApp(n)
			appMu.Lock()
			saveApp(n)
			appMu.Unlock()
			appLog(n, "新建隔离数据空间")
			writeJSON(w, map[string]any{"ok": true, "app": appInfo(n)})
			return true
		}
		writeJSON(w, map[string]any{"ok": true, "apps": listApps(), "note": "每个软件独立数据文件，互不串数据；总存储上限见 diskLimitGB"})
		return true
	}
	var name, rest string
	if strings.HasPrefix(p, "/api/apps/") {
		parts := strings.SplitN(strings.TrimPrefix(p, "/api/apps/"), "/", 2)
		name = parts[0]
		if len(parts) > 1 {
			rest = parts[1]
		}
	} else if strings.HasPrefix(p, "/apps/") {
		parts := strings.SplitN(strings.TrimPrefix(p, "/apps/"), "/", 2)
		name = parts[0]
		if len(parts) > 1 {
			rest = parts[1]
		}
	} else {
		return false
	}
	if !validAppName(name) {
		writeJSON(w, map[string]any{"ok": false, "msg": "软件名不合法"})
		return true
	}
	d := loadApp(name)
	switch {
	case rest == "" || rest == "status":
		writeJSON(w, map[string]any{"ok": true, "app": appInfo(name)})
	case rest == "export":
		writeJSON(w, exportOf(d))
	case rest == "import" && r.Method == "POST":
		appMu.Lock()
		err := importInto(d, body)
		if err == nil {
			saveApp(name)
		}
		appMu.Unlock()
		if err != nil {
			writeJSON(w, map[string]any{"ok": false, "msg": err.Error()})
		} else {
			appLog(name, fmt.Sprintf("数据导入完成 %v", countsOf(d)))
			writeJSON(w, map[string]any{"ok": true, "app": name, "counts": countsOf(d)})
		}
	case rest == "backup":
		os.MkdirAll(filepath.Join(cfg.DataDir, "备份"), 0755)
		fn := "备份_" + name + "_" + time.Now().Format("20060102_150405") + ".json"
		b, _ := json.MarshalIndent(exportOf(d), "", " ")
		os.WriteFile(filepath.Join(cfg.DataDir, "备份", fn), b, 0644)
		appLog(name, "备份 "+fn)
		writeJSON(w, map[string]any{"ok": true, "app": name, "file": fn})
	case strings.Contains(rest, "cardkey"):
		handleCardkey(w, r, action, body, d, func() { saveApp(name) })
	case strings.Contains(rest, "xiaozhi"):
		handleXiaozhi(w, r, action, body, d, func() { saveApp(name) })
	case rest == "taskgroup/events":
		handleSSE(w, r, "app:"+name, d, func() { saveApp(name) })
	case strings.Contains(rest, "taskgroup/api.php"):
		// 该软件隔离的任务群完整接口（只读写该软件数据，不串成员/数据）
		handleTaskgroup(w, r, action, body, d, func() { saveApp(name) }, "app:"+name)
	case strings.Contains(rest, "api.php"):
		writeJSON(w, map[string]any{"ok": true, "app": name, "action": action, "counts": countsOf(d)})
	default:
		writeJSON(w, map[string]any{"ok": false, "msg": "未知软件接口 " + rest})
	}
	return true
}
