package main

import (
	"compress/gzip"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"runtime/debug"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const Version = "1.5.57"

var Port = 18766

type Config struct {
	DataDir         string `json:"dataDir"` // 固定盘数据目录
	SoftDir         string `json:"softDir"` // 固定盘软件目录
	MemLimitMB      int    `json:"memLimitMB"`
	DiskLimitGB     int    `json:"diskLimitGB"`
	Threads         int    `json:"threads"`
	PerfMax         bool   `json:"perfMax"`
	CloudURL        string `json:"cloudUrl"`
	TunnelURL       string `json:"tunnelUrl"`
	AutoStart       bool   `json:"autoStart"`
	KeepAwake       bool   `json:"keepAwake"`
	AutoBackupHours int    `json:"autoBackupHours"`
	BackupKeep      int    `json:"backupKeep"`
	AutoClean       bool   `json:"autoClean"`          // 定时清理缓存/日志
	CleanIntervalH  int    `json:"cleanIntervalHours"` // 每多少小时清理一次
	LogKeepDays     int    `json:"logKeepDays"`        // 日志保留天数
	CacheKeepDays   int    `json:"cacheKeepDays"`      // 缓存/临时保留天数
	AutoRestart     bool   `json:"autoRestart"`        // 自动重启（每日定时+内存超限）
	RestartHour     int    `json:"restartHour"`        // 每日自动重启时刻，-1关闭
	DailyBackupHour int    `json:"dailyBackupHour"`    // 每日备份时刻，-1关闭
	AlertWebhook    string `json:"alertWebhook"`       // 异常报警推送地址（可选）
	AllocV14        bool   `json:"allocV14"`           // v1.4分配已应用标记
}

var cfg Config
var cfgPath string
var mu sync.Mutex
var startAt = time.Now()
var reqCount int64
var logs []string
var ctrlToken string
var lastClean time.Time
var lastCleanResult map[string]any

type DB struct {
	Members          []map[string]any `json:"members"`
	Messages         []map[string]any `json:"messages"`
	Mentions         []map[string]any `json:"mentions"`
	Tasks            []map[string]any `json:"tasks"`
	Cards            []map[string]any `json:"ck_cards"`
	Voice            []map[string]any `json:"xz_voice"`
	Files            []map[string]any `json:"files"`
	Memory           []map[string]any `json:"group_memory"`
	Sessions         []map[string]any `json:"sessions"`
	CustomRules      []map[string]any `json:"custom_rules"`
	RuleOverrides    []map[string]any `json:"rule_overrides"`
	SplitRequests    []map[string]any `json:"split_requests"`
	SplitEvents      []map[string]any `json:"split_events"`
	Templates        []map[string]any `json:"templates"`
	WakeChannels     []map[string]any `json:"wake_channels"`
	CkSettings       []map[string]any `json:"ck_settings"`
	CkTokens         []map[string]any `json:"ck_tokens"`
	CkAudit          []map[string]any `json:"ck_audit"`
	CkNonces         []map[string]any `json:"ck_nonces"`
	XzDevices        []map[string]any `json:"xz_devices"`
	XzCmds           []map[string]any `json:"xz_cmds"`
	XzAsr            []map[string]any `json:"xz_asr"`
	Discussions      []map[string]any `json:"discussions"`
	PresenceCommands []map[string]any `json:"presence_commands"`
	Approvals        []map[string]any `json:"approvals"`
	AcceptanceRuns   []map[string]any `json:"acceptance_runs"`
	SharedChecklists []map[string]any `json:"shared_checklists"`
	// 全员自由交流开关：老板一键开启/关闭，默认关闭（false），随数据文件持久化、重启不丢。
	FreeChatEnabled     bool   `json:"free_chat_enabled"`
	FreeChatUpdatedAt   string `json:"free_chat_updated_at,omitempty"`
	FreeChatUpdatedBy   int64  `json:"free_chat_updated_by,omitempty"`
	ApprovalsBackfilled bool   `json:"-"`
}

var db DB

func logf(f string, a ...any) {
	s := time.Now().Format("15:04:05") + " " + fmt.Sprintf(f, a...)
	mu.Lock()
	logs = append(logs, s)
	if len(logs) > 500 {
		logs = logs[len(logs)-500:]
	}
	mu.Unlock()
	fmt.Println(s)
	if cfg.DataDir != "" {
		os.MkdirAll(filepath.Join(cfg.DataDir, "日志"), 0755)
		f, err := os.OpenFile(filepath.Join(cfg.DataDir, "日志", time.Now().Format("2006-01-02")+".log"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0644)
		if err == nil {
			f.WriteString(s + "\n")
			f.Close()
		}
	}
}
func defaultCfg() Config {
	base := "F:\\MUSE\\服务器"
	if runtime.GOOS != "windows" {
		h, _ := os.UserHomeDir()
		base = filepath.Join(h, "MUSE服务器")
	}
	return Config{DataDir: filepath.Join(base, "数据"), SoftDir: filepath.Join(base, "软件"), MemLimitMB: 16384, DiskLimitGB: 20, Threads: 128, PerfMax: true, AutoStart: true, KeepAwake: true, AutoBackupHours: 24, BackupKeep: 14, AutoClean: true, CleanIntervalH: 24, LogKeepDays: 14, CacheKeepDays: 7, AutoRestart: true, RestartHour: 4, DailyBackupHour: 3, AllocV14: true, CloudURL: "https://你的云端备用地址.example.com"}
}
func loadCfg() {
	exe, _ := os.Executable()
	cfgPath = filepath.Join(filepath.Dir(exe), "服务器配置.json")
	if runtime.GOOS != "windows" {
		cfgPath = "服务器配置.json"
	}
	cfg = defaultCfg()
	if b, err := os.ReadFile(cfgPath); err == nil {
		json.Unmarshal(b, &cfg)
		if !cfg.AllocV14 { // 升级到v1.4：内存16GB/存储20GB/线程128/自动重启/每日备份
			cfg.MemLimitMB = 16384
			cfg.DiskLimitGB = 20
			if cfg.Threads < 128 {
				cfg.Threads = 128
			}
			cfg.AutoRestart = true
			cfg.RestartHour = 4
			cfg.DailyBackupHour = 3
			cfg.AllocV14 = true
		}
	}
	applyMem()
}
func saveCfg() { b, _ := json.MarshalIndent(cfg, "", "  "); os.WriteFile(cfgPath, b, 0644) }
func normalizeClean() {
	if cfg.CleanIntervalH < 1 {
		cfg.CleanIntervalH = 24
	}
	if cfg.CleanIntervalH > 24*30 {
		cfg.CleanIntervalH = 24 * 30
	}
	if cfg.LogKeepDays < 1 {
		cfg.LogKeepDays = 14
	}
	if cfg.CacheKeepDays < 0 {
		cfg.CacheKeepDays = 7
	}
	if cfg.BackupKeep < 1 {
		cfg.BackupKeep = 14
	}
}
func applyMem() {
	normalizeClean()
	if cfg.MemLimitMB < 64 {
		cfg.MemLimitMB = 64
	}
	if cfg.MemLimitMB > 65536 {
		cfg.MemLimitMB = 65536
	}
	if cfg.DiskLimitGB < 1 {
		cfg.DiskLimitGB = 20
	}
	if cfg.Threads < 128 {
		cfg.Threads = 128
	}
	debug.SetMemoryLimit(int64(cfg.MemLimitMB) << 20)
	debug.SetGCPercent(200) // 16GB大内存：减少GC频率，性能拉高
	if cfg.PerfMax {
		runtime.GOMAXPROCS(runtime.NumCPU())
	}
}
func dirs() []string {
	return []string{cfg.DataDir, cfg.SoftDir, filepath.Join(cfg.DataDir, "备份"), filepath.Join(cfg.DataDir, "日志"), filepath.Join(cfg.DataDir, "缓存"), filepath.Join(cfg.DataDir, "临时"), filepath.Join(cfg.DataDir, "软件数据"), filepath.Join(cfg.DataDir, "共用代码"), filepath.Join(cfg.SoftDir, "安卓App"), filepath.Join(cfg.SoftDir, "Windows软件")}
}
func deploy() error {
	for _, d := range dirs() {
		if err := os.MkdirAll(d, 0755); err != nil {
			return err
		}
	}
	loadDB()
	ensureSeedApps()
	saveCfg()
	loadToken()
	logf("一键部署完成 数据=%s 软件=%s 内存上限=%dMB", cfg.DataDir, cfg.SoftDir, cfg.MemLimitMB)
	return nil
}
func loadToken() {
	f := filepath.Join(cfg.DataDir, "Jarvis控制令牌.txt")
	if b, err := os.ReadFile(f); err == nil && len(b) > 10 {
		ctrlToken = strings.TrimSpace(string(b))
		return
	}
	buf := make([]byte, 24)
	rand.Read(buf)
	ctrlToken = hex.EncodeToString(buf)
	os.MkdirAll(cfg.DataDir, 0755)
	os.WriteFile(f, []byte(ctrlToken), 0600)
}
func jarvisInfo() map[string]any {
	return map[string]any{"说明": "Jarvis控制电脑服务器", "地址": fmt.Sprintf("http://%s:%d", lanIP(), Port), "令牌文件": filepath.Join(cfg.DataDir, "Jarvis控制令牌.txt"), "控制接口": "POST /api/control?action=deploy|backup|cleanup|status|logs|config，请求头 Authorization: Bearer <令牌>", "数据目录": cfg.DataDir, "软件目录": cfg.SoftDir}
}
func dbPath() string { return filepath.Join(cfg.DataDir, "muse中心数据.json") }
func loadDB() {
	if b, err := os.ReadFile(dbPath()); err == nil {
		json.Unmarshal(b, &db)
	}
	normalizeDB(&db)
	migrateSidecar()
}
func saveDB() {
	os.MkdirAll(cfg.DataDir, 0755)
	b, _ := json.MarshalIndent(db, "", " ")
	tmp := dbPath() + ".tmp"
	os.WriteFile(tmp, b, 0644)
	os.Rename(tmp, dbPath())
}

var dirCacheMu sync.Mutex
var dirCache = map[string]struct {
	at   time.Time
	size int64
}{}

func dirSize(p string) int64 {
	dirCacheMu.Lock()
	if c, ok := dirCache[p]; ok && time.Since(c.at) < 5*time.Second {
		dirCacheMu.Unlock()
		return c.size
	}
	dirCacheMu.Unlock()
	var s int64
	filepath.Walk(p, func(_ string, fi os.FileInfo, err error) error {
		if err == nil && !fi.IsDir() {
			s += fi.Size()
		}
		return nil
	})
	dirCacheMu.Lock()
	dirCache[p] = struct {
		at   time.Time
		size int64
	}{time.Now(), s}
	dirCacheMu.Unlock()
	return s
}
func pickLANIP(ips []string) string {
	// 优先私网局域网地址，跳过链路本地169.254与Tailscale 100.64/10，避免手机拿到不可直连地址
	best, fallback := "", ""
	for _, s := range ips {
		ip := net.ParseIP(s)
		if ip == nil || ip.To4() == nil || ip.IsLoopback() || ip.IsLinkLocalUnicast() {
			continue
		}
		if ip.IsPrivate() {
			if best == "" {
				best = s
			}
			continue
		}
		if fallback == "" {
			fallback = s
		}
	}
	if best != "" {
		return best
	}
	if fallback != "" {
		return fallback
	}
	return "127.0.0.1"
}
func lanIP() string {
	addrs, _ := net.InterfaceAddrs()
	ips := []string{}
	for _, a := range addrs {
		if ipn, ok := a.(*net.IPNet); ok {
			ips = append(ips, ipn.IP.String())
		}
	}
	return pickLANIP(ips)
}
func writeJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json;charset=utf-8")
	json.NewEncoder(w).Encode(v)
}
func counts() map[string]int {
	return countsOf(&db)
}
func memMB() float64 {
	var m runtime.MemStats
	runtime.ReadMemStats(&m)
	return float64(m.Alloc) / 1048576
}

func status() map[string]any {
	return map[string]any{"ok": true, "name": "电脑服务器", "version": Version, "port": Port, "ip": lanIP(), "url": fmt.Sprintf("http://%s:%d", lanIP(), Port),
		"dataDir": cfg.DataDir, "softDir": cfg.SoftDir, "memLimitMB": cfg.MemLimitMB, "memUsedMB": memMB(), "diskLimitGB": cfg.DiskLimitGB, "memLimitGB": float64(cfg.MemLimitMB) / 1024, "diskUsedGB": float64(dirSize(cfg.DataDir)+dirSize(cfg.SoftDir)) / 1073741824,
		"dataUsedMB": float64(dirSize(cfg.DataDir)) / 1048576, "softUsedMB": float64(dirSize(cfg.SoftDir)) / 1048576,
		"free_chat_enabled": db.FreeChatEnabled, "free_chat_updated_at": db.FreeChatUpdatedAt,
		"threads": cfg.Threads, "autoClean": cfg.AutoClean, "cleanIntervalHours": cfg.CleanIntervalH, "logKeepDays": cfg.LogKeepDays, "cacheKeepDays": cfg.CacheKeepDays, "logUsedMB": float64(dirSize(filepath.Join(cfg.DataDir, "日志"))) / 1048576, "cacheUsedMB": float64(dirSize(filepath.Join(cfg.DataDir, "缓存"))+dirSize(filepath.Join(cfg.DataDir, "临时"))) / 1048576, "lastClean": lastClean.Format("2006-01-02 15:04:05"), "lastCleanResult": lastCleanResult, "autoStart": autostartEnabled(), "keepAwake": cfg.KeepAwake, "goroutines": runtime.NumGoroutine(), "cpuCores": runtime.NumCPU(), "perfMax": cfg.PerfMax, "uptimeSec": int(time.Since(startAt).Seconds()), "requests": atomic.LoadInt64(&reqCount), "counts": counts(), "apps": len(listApps()), "autoRestart": cfg.AutoRestart, "restartHour": cfg.RestartHour, "dailyBackupHour": cfg.DailyBackupHour, "lastDailyBackup": lastDailyBackup, "alertsUnacked": unackedAlerts(), "cloudUrl": cfg.CloudURL, "tunnelUrl": cfg.TunnelURL}
}
func health() map[string]any {
	checks := []map[string]any{}
	add := func(n string, ok bool, msg string) {
		checks = append(checks, map[string]any{"name": n, "ok": ok, "msg": msg})
	}
	add("服务运行", true, fmt.Sprintf("端口%d", Port))
	_, e1 := os.Stat(cfg.DataDir)
	add("数据目录", e1 == nil, cfg.DataDir)
	_, e2 := os.Stat(cfg.SoftDir)
	add("软件目录", e2 == nil, cfg.SoftDir)
	add("内存上限", memMB() < float64(cfg.MemLimitMB), fmt.Sprintf("已用%.1fMB / 上限%dMB", memMB(), cfg.MemLimitMB))
	add("磁盘上限", float64(dirSize(cfg.DataDir)+dirSize(cfg.SoftDir))/1073741824 < float64(cfg.DiskLimitGB), fmt.Sprintf("上限%dGB", cfg.DiskLimitGB))
	add("开机启动", autostartEnabled(), "Windows启动文件夹+注册表Run")
	add("保活防睡眠", cfg.KeepAwake, "SetThreadExecutionState")
	add("自动备份", cfg.AutoBackupHours > 0, fmt.Sprintf("每%d小时保留%d份", cfg.AutoBackupHours, cfg.BackupKeep))
	add("定时清理", cfg.AutoClean, fmt.Sprintf("每%d小时清缓存/日志，日志保留%d天，缓存保留%d天", cfg.CleanIntervalH, cfg.LogKeepDays, cfg.CacheKeepDays))
	add("Muse中心数据", true, fmt.Sprintf("%v", counts()))
	score := 0
	for _, c := range checks {
		if c["ok"].(bool) {
			score++
		}
	}
	return map[string]any{"ok": score == len(checks), "score": score * 100 / len(checks), "checks": checks, "status": status()}
}
func exportBundle() map[string]any {
	b, _ := json.Marshal(db)
	h := sha256.Sum256(b)
	return map[string]any{"ok": true, "version": Version, "sha256": hex.EncodeToString(h[:]), "counts": counts(), "free_chat_enabled": db.FreeChatEnabled, "free_chat_updated_at": db.FreeChatUpdatedAt, "free_chat_updated_by": db.FreeChatUpdatedBy,
		"tables": map[string]any{"members": db.Members, "messages": db.Messages, "mentions": db.Mentions, "tasks": db.Tasks, "ck_cards": db.Cards, "xz_voice": db.Voice, "files": db.Files, "group_memory": db.Memory, "sessions": db.Sessions, "custom_rules": db.CustomRules, "rule_overrides": db.RuleOverrides, "split_requests": db.SplitRequests, "split_events": db.SplitEvents, "templates": db.Templates, "wake_channels": db.WakeChannels, "ck_settings": db.CkSettings, "ck_tokens": db.CkTokens, "ck_audit": db.CkAudit, "ck_nonces": db.CkNonces, "xz_devices": db.XzDevices, "xz_cmds": db.XzCmds, "xz_asr": db.XzAsr, "discussions": db.Discussions, "presence_commands": db.PresenceCommands, "approvals": db.Approvals}}
}
func importBundle(body []byte) (map[string]any, error) {
	var in struct {
		Tables            map[string][]map[string]any `json:"tables"`
		FreeChatEnabled   *bool                       `json:"free_chat_enabled"`
		FreeChatUpdatedAt string                      `json:"free_chat_updated_at"`
		FreeChatUpdatedBy int64                       `json:"free_chat_updated_by"`
	}
	if err := json.Unmarshal(body, &in); err != nil {
		return nil, err
	}
	if in.Tables == nil { // 直接 DB 格式
		var d DB
		if err := json.Unmarshal(body, &d); err != nil {
			return nil, err
		}
		db.Members = append(db.Members, d.Members...)
		db.Messages = append(db.Messages, d.Messages...)
		db.Mentions = append(db.Mentions, d.Mentions...)
		db.Tasks = append(db.Tasks, d.Tasks...)
		db.Cards = append(db.Cards, d.Cards...)
		db.Voice = append(db.Voice, d.Voice...)
		db.Files = append(db.Files, d.Files...)
		db.Memory = append(db.Memory, d.Memory...)
		db.Sessions = append(db.Sessions, d.Sessions...)
		db.CustomRules = append(db.CustomRules, d.CustomRules...)
		db.RuleOverrides = mergeRuleOverrides(db.RuleOverrides, d.RuleOverrides)
		db.SplitRequests = append(db.SplitRequests, d.SplitRequests...)
		db.SplitEvents = append(db.SplitEvents, d.SplitEvents...)
		db.Templates = append(db.Templates, d.Templates...)
		db.WakeChannels = append(db.WakeChannels, d.WakeChannels...)
		db.CkSettings = append(db.CkSettings, d.CkSettings...)
		db.CkTokens = append(db.CkTokens, d.CkTokens...)
		db.CkAudit = append(db.CkAudit, d.CkAudit...)
		db.CkNonces = append(db.CkNonces, d.CkNonces...)
		db.XzDevices = append(db.XzDevices, d.XzDevices...)
		db.XzCmds = append(db.XzCmds, d.XzCmds...)
		db.XzAsr = append(db.XzAsr, d.XzAsr...)
		db.Discussions = append(db.Discussions, d.Discussions...)
		db.PresenceCommands = append(db.PresenceCommands, d.PresenceCommands...)
		db.Approvals = append(db.Approvals, d.Approvals...)
		db.FreeChatEnabled, db.FreeChatUpdatedAt, db.FreeChatUpdatedBy = d.FreeChatEnabled, d.FreeChatUpdatedAt, d.FreeChatUpdatedBy
	} else {
		db.Members = append(db.Members, in.Tables["members"]...)
		db.Messages = append(db.Messages, in.Tables["messages"]...)
		db.Mentions = append(db.Mentions, in.Tables["mentions"]...)
		db.Tasks = append(db.Tasks, in.Tables["tasks"]...)
		db.Cards = append(db.Cards, in.Tables["ck_cards"]...)
		db.Voice = append(db.Voice, in.Tables["xz_voice"]...)
		db.Files = append(db.Files, in.Tables["files"]...)
		db.Memory = append(db.Memory, in.Tables["group_memory"]...)
		db.Sessions = append(db.Sessions, in.Tables["sessions"]...)
		db.CustomRules = append(db.CustomRules, in.Tables["custom_rules"]...)
		db.RuleOverrides = mergeRuleOverrides(db.RuleOverrides, in.Tables["rule_overrides"])
		db.SplitRequests = append(db.SplitRequests, in.Tables["split_requests"]...)
		db.SplitEvents = append(db.SplitEvents, in.Tables["split_events"]...)
		db.Templates = append(db.Templates, in.Tables["templates"]...)
		db.WakeChannels = append(db.WakeChannels, in.Tables["wake_channels"]...)
		db.CkSettings = append(db.CkSettings, in.Tables["ck_settings"]...)
		db.CkTokens = append(db.CkTokens, in.Tables["ck_tokens"]...)
		db.CkAudit = append(db.CkAudit, in.Tables["ck_audit"]...)
		db.CkNonces = append(db.CkNonces, in.Tables["ck_nonces"]...)
		db.XzDevices = append(db.XzDevices, in.Tables["xz_devices"]...)
		db.XzCmds = append(db.XzCmds, in.Tables["xz_cmds"]...)
		db.XzAsr = append(db.XzAsr, in.Tables["xz_asr"]...)
		db.Discussions = append(db.Discussions, in.Tables["discussions"]...)
		db.PresenceCommands = append(db.PresenceCommands, in.Tables["presence_commands"]...)
		db.Approvals = append(db.Approvals, in.Tables["approvals"]...)
		if in.FreeChatEnabled != nil {
			db.FreeChatEnabled, db.FreeChatUpdatedAt, db.FreeChatUpdatedBy = *in.FreeChatEnabled, in.FreeChatUpdatedAt, in.FreeChatUpdatedBy
		}
	}
	saveDB()
	logf("数据导入完成 %v", counts())
	return map[string]any{"ok": true, "counts": counts()}, nil
}

func handlerInner(w http.ResponseWriter, r *http.Request) {
	if !isSSEPath(r.URL.Path) {
		atomic.AddInt64(&reqCount, 1)
	}
	w.Header().Set("Access-Control-Allow-Origin", "*")
	w.Header().Set("Access-Control-Allow-Headers", "*")
	if r.Method == "OPTIONS" {
		return
	}
	p := r.URL.Path
	action := r.URL.Query().Get("action")
	var body []byte
	if p != "/api/upload" && p != "/api/env/panfeng/emulator/upload" && p != "/api/env/machao/emulator/upload" && action != "upload_file" {
		body, _ = io.ReadAll(io.LimitReader(r.Body, 32<<20))
	}
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("X-Frame-Options", "DENY")
	w.Header().Set("Referrer-Policy", "no-referrer")
	if !publicGuard(r, p) {
		w.WriteHeader(401)
		writeJSON(w, map[string]any{"ok": false, "msg": "需 Jarvis/成员令牌，或已被限流锁定（失败10次锁5分钟）"})
		return
	}
	if p == "/taskgroup/events" {
		handleSSE(w, r, "main", &db, saveDB)
		return
	}
	if handleScreenProxy(w, r, p, body) {
		return
	}
	if handleUpdates(w, r, p, body) {
		return
	}
	if handleAstock(w, r, p) {
		return
	}
	if handleEnv(w, r, p, body) {
		return
	}
	if handleApps(w, r, p, action, body) {
		return
	}
	switch {
	case p == "/" || p == "/index.html":
		w.Header().Set("Content-Type", "text/html;charset=utf-8")
		html := uiHTML
		if isLoopback(r) {
			// 仅本机界面注入控制令牌供状态页调用；公网/组网访问绝不注入
			html = strings.Replace(html, "__CTRL_TOKEN__", ctrlToken, 1)
		} else {
			html = strings.Replace(html, "__CTRL_TOKEN__", "", 1)
		}
		io.WriteString(w, html)
	case p == "/health":
		// 公开健康检查只回 ok/score：不含路径、计数、隧道地址、版本或配置
		h := health()
		writeJSON(w, map[string]any{"ok": h["ok"], "score": h["score"]})
	case p == "/api/desktop":
		handleDesktop(w, r)
	case p == "/api/exit" && r.Method == "POST":
		if !tokenOK(r) {
			w.WriteHeader(401)
			writeJSON(w, map[string]any{"ok": false, "msg": "需控制令牌"})
			return
		}
		writeJSON(w, map[string]any{"ok": true, "msg": "服务器正在停止"})
		go func() { time.Sleep(400 * time.Millisecond); saveDB(); os.Exit(0) }()
	case p == "/api/server_status":
		handleServerStatus(w, r)
	case p == "/api/status":
		// 详细状态只允许带有效令牌（Jarvis控制令牌或成员令牌），本机无令牌也 401
		if !tokenOK(r) && !memberOK(r, &db) {
			w.WriteHeader(401)
			writeJSON(w, map[string]any{"ok": false, "msg": "需有效令牌"})
			return
		}
		writeJSON(w, status())
	case p == "/api/config" && r.Method == "POST":
		json.Unmarshal(body, &cfg)
		applyMem()
		deploy()
		writeJSON(w, map[string]any{"ok": true, "config": cfg, "status": status()})
	case p == "/api/config":
		writeJSON(w, cfg)
	case p == "/api/deploy":
		err := deploy()
		writeJSON(w, map[string]any{"ok": err == nil, "msg": fmt.Sprint(err), "status": status()})
	case p == "/api/routes":
		routes := []string{fmt.Sprintf("http://%s:%d", lanIP(), Port)}
		if cfg.TunnelURL != "" {
			routes = append(routes, cfg.TunnelURL)
		}
		routes = append(routes, cfg.CloudURL)
		writeJSON(w, map[string]any{"ok": true, "routes": routes})
	case p == "/api/migrate/export":
		writeJSON(w, exportBundle())
	case p == "/api/migrate/import" && r.Method == "POST":
		res, err := importBundle(body)
		if err != nil {
			writeJSON(w, map[string]any{"ok": false, "msg": err.Error()})
		} else {
			writeJSON(w, res)
		}
	case p == "/api/backup":
		os.MkdirAll(filepath.Join(cfg.DataDir, "备份"), 0755)
		name := "备份_" + time.Now().Format("20060102_150405") + ".json"
		b, _ := json.MarshalIndent(exportBundle(), "", " ")
		os.WriteFile(filepath.Join(cfg.DataDir, "备份", name), b, 0644)
		writeJSON(w, map[string]any{"ok": true, "file": name})
	case p == "/api/alerts":
		if r.URL.Query().Get("ack") == "1" {
			alertMu.Lock()
			for i := range alerts {
				alerts[i].Ack = true
			}
			b, _ := json.MarshalIndent(alerts, "", " ")
			os.WriteFile(alertsPath(), b, 0644)
			alertMu.Unlock()
		}
		writeJSON(w, map[string]any{"ok": true, "alerts": alerts, "unacked": unackedAlerts()})
	case p == "/api/daily-backup":
		writeJSON(w, dailyBackup("手动"))
	case p == "/api/tunnel/start":
		res, err := tunnelStart()
		if err != nil {
			writeJSON(w, map[string]any{"ok": false, "msg": err.Error()})
		} else {
			writeJSON(w, res)
		}
	case p == "/api/tunnel/stop":
		writeJSON(w, tunnelStop())
	case p == "/api/logs":
		writeJSON(w, map[string]any{"ok": true, "logs": logs})
	case p == "/api/files":
		var list []map[string]any
		filepath.Walk(cfg.SoftDir, func(path string, fi os.FileInfo, err error) error {
			if err == nil && !fi.IsDir() {
				rel, _ := filepath.Rel(cfg.SoftDir, path)
				list = append(list, map[string]any{"name": rel, "size": fi.Size(), "url": "/download/" + rel})
			}
			return nil
		})
		sort.Slice(list, func(i, j int) bool { return list[i]["name"].(string) < list[j]["name"].(string) })
		writeJSON(w, map[string]any{"ok": true, "files": list})
	case strings.HasPrefix(p, "/download/"):
		rel := filepath.Clean(strings.TrimPrefix(p, "/download/"))
		if strings.Contains(rel, "..") {
			http.Error(w, "bad", 400)
			return
		}
		target := filepath.Join(cfg.SoftDir, rel)
		absSoft, _ := filepath.Abs(cfg.SoftDir)
		absTarget, _ := filepath.Abs(target)
		if absTarget != absSoft && !strings.HasPrefix(absTarget, absSoft+string(os.PathSeparator)) {
			http.Error(w, "bad", 400)
			return
		}
		http.ServeFile(w, r, target) // 支持 Range 断点续传，无10MB限制
	case p == "/api/jarvis":
		writeJSON(w, jarvisInfo())
	case p == "/api/control":
		if r.Header.Get("Authorization") != "Bearer "+ctrlToken {
			w.WriteHeader(401)
			writeJSON(w, map[string]any{"ok": false, "msg": "令牌不对，看数据目录 Jarvis控制令牌.txt"})
			return
		}
		switch action {
		case "deploy":
			deploy()
			writeJSON(w, map[string]any{"ok": true, "status": status()})
		case "backup":
			os.MkdirAll(filepath.Join(cfg.DataDir, "备份"), 0755)
			name := "备份_" + time.Now().Format("20060102_150405") + ".json"
			b, _ := json.MarshalIndent(exportBundle(), "", " ")
			os.WriteFile(filepath.Join(cfg.DataDir, "备份", name), b, 0644)
			writeJSON(w, map[string]any{"ok": true, "file": name})
		case "cleanup":
			writeJSON(w, map[string]any{"ok": true, "cleanup": runCleanup("Jarvis远程")})
		case "daily-backup":
			writeJSON(w, dailyBackup("Jarvis远程"))
		case "tunnel-start":
			res, err := tunnelStart()
			if err != nil {
				writeJSON(w, map[string]any{"ok": false, "msg": err.Error()})
			} else {
				writeJSON(w, res)
			}
		case "tunnel-stop":
			writeJSON(w, tunnelStop())
		case "alerts":
			writeJSON(w, map[string]any{"ok": true, "alerts": alerts, "unacked": unackedAlerts()})
		case "logs":
			writeJSON(w, map[string]any{"ok": true, "logs": logs})
		case "config":
			json.Unmarshal(body, &cfg)
			applyMem()
			deploy()
			writeJSON(w, map[string]any{"ok": true, "config": cfg})
		default:
			writeJSON(w, map[string]any{"ok": true, "status": status(), "health": health()})
		}
	case p == "/api/autostart":
		on := r.URL.Query().Get("on") != "0"
		err := setAutostart(on)
		cfg.AutoStart = on
		saveCfg()
		writeJSON(w, map[string]any{"ok": err == nil, "autoStart": autostartEnabled(), "msg": fmt.Sprint(err)})
	case p == "/api/firewall":
		err := addFirewall()
		writeJSON(w, map[string]any{"ok": err == nil, "msg": fmt.Sprint(err)})
	case p == "/api/metrics":
		var ms runtime.MemStats
		runtime.ReadMemStats(&ms)
		writeJSON(w, map[string]any{"ok": true, "goroutines": runtime.NumGoroutine(), "cpuCores": runtime.NumCPU(), "memAllocMB": float64(ms.Alloc) / 1048576, "memSysMB": float64(ms.Sys) / 1048576, "gcCount": ms.NumGC, "requests": atomic.LoadInt64(&reqCount), "uptimeSec": int(time.Since(startAt).Seconds())})
	case p == "/api/upload" && r.Method == "POST":
		r.ParseMultipartForm(512 << 20)
		f, h, err := r.FormFile("file")
		if err != nil {
			writeJSON(w, map[string]any{"ok": false, "msg": err.Error()})
			return
		}
		defer f.Close()
		defer r.MultipartForm.RemoveAll()
		name := filepath.Base(h.Filename)
		if float64(dirSize(cfg.DataDir)+dirSize(cfg.SoftDir)+h.Size)/1073741824 > float64(cfg.DiskLimitGB) {
			writeJSON(w, map[string]any{"ok": false, "msg": fmt.Sprintf("超过存储分配上限 %dGB，已拒绝上传", cfg.DiskLimitGB)})
			return
		}
		dst := filepath.Join(cfg.SoftDir, name)
		out, _ := os.Create(dst)
		io.Copy(out, f)
		out.Close()
		logf("上传软件 %s", name)
		writeJSON(w, map[string]any{"ok": true, "file": name, "url": "/download/" + name})
	case p == "/api/files/delete":
		name := filepath.Base(r.URL.Query().Get("name"))
		err := os.Remove(filepath.Join(cfg.SoftDir, name))
		writeJSON(w, map[string]any{"ok": err == nil, "msg": fmt.Sprint(err)})
	case p == "/api/cleanup":
		writeJSON(w, map[string]any{"ok": true, "cleanup": runCleanup("手动")})
	case p == "/api/restart":
		writeJSON(w, map[string]any{"ok": true, "msg": "正在重启"})
		go func() { time.Sleep(500 * time.Millisecond); restartSelf() }()
	case strings.Contains(p, "/cardkey"):
		handleCardkey(w, r, action, body, &db, saveDB)
	case strings.Contains(p, "/xiaozhi"):
		handleXiaozhi(w, r, action, body, &db, saveDB)
	case strings.Contains(p, "/taskgroup/api.php"):
		// Muse中心/任务群完整接口语义（taskgroup.go）
		handleTaskgroup(w, r, action, body, &db, saveDB, "main")
	case strings.Contains(p, "api.php") || strings.HasPrefix(p, "/api/"):
		writeJSON(w, map[string]any{"ok": true, "action": action, "msg": "电脑服务器接口已部署，Muse中心数据在本机固定目录", "counts": counts(), "status": status()})
	default:
		writeJSON(w, map[string]any{"ok": true, "endpoints": []string{"/health", "/api/server_status", "/api/status", "/api/config", "/api/deploy", "/api/routes", "/api/files", "/download/", "/api/migrate/export", "/api/migrate/import", "/api/backup", "/taskgroup/events", "/taskgroup/api.php?action=messages", "/cardkey/api.php?action=status", "/xiaozhi/api.php?action=status"}})
	}
	_ = strconv.Itoa
}

func cleanupOld() int { // 旧备份：只保留最近 BackupKeep 份
	n := 0
	dir := filepath.Join(cfg.DataDir, "备份")
	ents, _ := os.ReadDir(dir)
	sort.Slice(ents, func(i, j int) bool { return ents[i].Name() > ents[j].Name() })
	keep := cfg.BackupKeep
	if keep < 1 {
		keep = 14
	}
	for i, e := range ents {
		if i >= keep && !e.IsDir() {
			if os.Remove(filepath.Join(dir, e.Name())) == nil {
				n++
			}
		}
	}
	return n
}

// cleanDirOlderThan 只删指定目录内超过保留天数的文件（不跟随目录外，不删业务数据）
func cleanDirOlderThan(dir string, keepDays int) (int, int64) {
	absDir, err := filepath.Abs(dir)
	if err != nil {
		return 0, 0
	}
	cutoff := time.Now().AddDate(0, 0, -keepDays)
	files, freed := 0, int64(0)
	filepath.Walk(absDir, func(path string, fi os.FileInfo, err error) error {
		if err != nil || path == absDir {
			return nil
		}
		if !strings.HasPrefix(path, absDir+string(os.PathSeparator)) {
			return filepath.SkipDir
		}
		if fi.IsDir() {
			return nil
		}
		if fi.ModTime().Before(cutoff) {
			sz := fi.Size()
			if os.Remove(path) == nil {
				files++
				freed += sz
			}
		}
		return nil
	})
	// 清空目录（保留根目录）
	filepath.Walk(absDir, func(path string, fi os.FileInfo, err error) error {
		if err == nil && fi.IsDir() && path != absDir {
			os.Remove(path)
		} // 非空自动失败
		return nil
	})
	return files, freed
}
func runCleanup(reason string) map[string]any {
	normalizeClean()
	logFiles, logFreed := cleanDirOlderThan(filepath.Join(cfg.DataDir, "日志"), cfg.LogKeepDays)
	cacheFiles, cacheFreed := cleanDirOlderThan(filepath.Join(cfg.DataDir, "缓存"), cfg.CacheKeepDays)
	tmpFiles, tmpFreed := cleanDirOlderThan(filepath.Join(cfg.DataDir, "临时"), cfg.CacheKeepDays)
	// 数据目录根部残留 .tmp 超过1天清掉；绝不碰 muse中心数据.json / 令牌 / 配置
	rootTmp, rootFreed := 0, int64(0)
	if ents, err := os.ReadDir(cfg.DataDir); err == nil {
		for _, e := range ents {
			if e.IsDir() || !strings.HasSuffix(strings.ToLower(e.Name()), ".tmp") {
				continue
			}
			if fi, err := e.Info(); err == nil && fi.ModTime().Before(time.Now().Add(-24*time.Hour)) {
				if os.Remove(filepath.Join(cfg.DataDir, e.Name())) == nil {
					rootTmp++
					rootFreed += fi.Size()
				}
			}
		}
	}
	backupN := cleanupOld()
	mu.Lock()
	if len(logs) > 200 {
		logs = logs[len(logs)-200:]
	}
	mu.Unlock()
	debug.FreeOSMemory()
	lastClean = time.Now()
	res := map[string]any{"reason": reason, "time": lastClean.Format("2006-01-02 15:04:05"),
		"logFiles": logFiles, "cacheFiles": cacheFiles, "tmpFiles": tmpFiles + rootTmp, "backupFiles": backupN,
		"freedBytes":  logFreed + cacheFreed + tmpFreed + rootFreed,
		"freedMB":     float64(logFreed+cacheFreed+tmpFreed+rootFreed) / 1048576,
		"logKeepDays": cfg.LogKeepDays, "cacheKeepDays": cfg.CacheKeepDays, "backupKeep": cfg.BackupKeep,
		"note": "只清日志/缓存/临时/旧备份，不动Muse中心数据、软件目录、令牌和配置"}
	lastCleanResult = res
	logf("定时清理(%s) 日志%d个 缓存%d个 临时%d个 旧备份%d个 释放%.2fMB", reason, logFiles, cacheFiles, tmpFiles+rootTmp, backupN, res["freedMB"])
	return res
}
func doBackup() {
	os.MkdirAll(filepath.Join(cfg.DataDir, "备份"), 0755)
	name := "备份_" + time.Now().Format("20060102_150405") + ".json"
	b, _ := json.MarshalIndent(exportBundle(), "", " ")
	os.WriteFile(filepath.Join(cfg.DataDir, "备份", name), b, 0644)
	cleanupOld()
	logf("自动备份 %s", name)
}
func probeExisting() int {
	client := &http.Client{Timeout: 350 * time.Millisecond}
	for port := 18766; port <= 18785; port++ {
		resp, err := client.Get(fmt.Sprintf("http://127.0.0.1:%d/health", port))
		if err != nil {
			continue
		}
		var v map[string]any
		json.NewDecoder(resp.Body).Decode(&v)
		resp.Body.Close()
		if _, ok := v["score"]; ok {
			return port
		}
	}
	return 0
}
func main() {
	background := false
	waitFree := false
	for _, a := range os.Args[1:] {
		if a == "--background" || a == "-background" {
			background = true
		}
		if a == "--wait-port-free" {
			waitFree = true
		}
	}
	if waitFree { // 重启时等旧进程退出，避免单实例误判
		for i := 0; i < 60 && probeExisting() != 0; i++ {
			time.Sleep(250 * time.Millisecond)
		}
	}
	if !background {
		if port := probeExisting(); port != 0 {
			// 服务器已在后台运行：双击图标只打开界面，不起第二个服务器
			url := fmt.Sprintf("http://127.0.0.1:%d", port)
			if runDesktopWindow(url) {
				return
			}
			openBrowser(url)
			return
		}
	}
	loadCfg()
	if err := deploy(); err != nil {
		showError("部署失败：" + err.Error() + "\n请检查固定盘目录是否可写")
		if !background {
			return
		}
	}
	if cfg.AutoStart {
		setAutostart(true)
	}
	if cfg.KeepAwake {
		keepAwake()
	}
	startOps()
	go approvalBackgroundLoop() // 上级10分钟未处理自动升级助理+超时提醒（约1分钟检查）
	go collabBackgroundLoop()   // 效率协同：每分钟在线巡检，离线有活自动唤醒（10分钟节流）
	go astockDailyLoop()        // A股收盘后全市场日K入库本地库
	go func() {
		for {
			h := cfg.AutoBackupHours
			if h < 1 {
				h = 24
			}
			time.Sleep(time.Duration(h) * time.Hour)
			doBackup()
		}
	}()
	go func() {
		time.Sleep(30 * time.Second)
		if cfg.AutoClean {
			runCleanup("启动")
		}
		for {
			time.Sleep(time.Minute)
			if !cfg.AutoClean {
				continue
			}
			normalizeClean()
			if lastClean.IsZero() || time.Since(lastClean) >= time.Duration(cfg.CleanIntervalH)*time.Hour {
				runCleanup("定时")
			}
		}
	}()
	go func() {
		for {
			time.Sleep(10 * time.Second)
			if memMB() > float64(cfg.MemLimitMB)*0.9 {
				debug.FreeOSMemory()
				logf("内存接近上限，已回收 %.1fMB", memMB())
			}
		}
	}()
	// 端口被占自动换端口，绝不闪退；18766常被电脑控制占用
	var ln net.Listener
	var err error
	for port := 18766; port <= 18785; port++ {
		ln, err = net.Listen("tcp", fmt.Sprintf(":%d", port))
		if err == nil {
			Port = port
			break
		}
		logf("端口%d被占用，自动换下一个", port)
	}
	if ln == nil {
		showError("18766-18785端口全被占用，服务器无法启动")
		return
	}
	srv := &http.Server{Handler: gzipHandler(http.HandlerFunc(handler)), ReadTimeout: 30 * time.Second, WriteTimeout: 60 * time.Second}
	go srv.Serve(ln)
	url := fmt.Sprintf("http://127.0.0.1:%d", Port)
	logf("电脑服务器 v%s 启动 %s 数据=%s 软件=%s 内存上限=%dMB", Version, url, cfg.DataDir, cfg.SoftDir, cfg.MemLimitMB)
	if background {
		startTray(url) // 后台运行也挂托盘，双击托盘打开界面
		select {}
	}
	if desktopLoop(url) {
		return
	}
	// WebView2不可用回退默认浏览器，并保持运行不闪退
	openBrowser(url)
	showError("已在浏览器打开电脑服务器界面：" + url + "\n关闭此提示后服务器继续后台运行")
	select {}
}

type gzipResponseWriter struct {
	http.ResponseWriter
	gz *gzip.Writer
}

func (g *gzipResponseWriter) Write(b []byte) (int, error) { return g.gz.Write(b) }
func gzipHandler(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if isSSEPath(r.URL.Path) || strings.HasPrefix(r.URL.Path, "/screen/") || strings.Contains(r.URL.Path, "/download") || !strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
			next.ServeHTTP(w, r)
			return
		}
		w.Header().Set("Content-Encoding", "gzip")
		w.Header().Add("Vary", "Accept-Encoding")
		gz := gzip.NewWriter(w)
		defer gz.Close()
		next.ServeHTTP(&gzipResponseWriter{ResponseWriter: w, gz: gz}, r)
	})
}
