package main

// 电脑服务状态摘要接口与真实请求/负荷指标。
// GET /api/server_status：老板令牌或 Jarvis 控制令牌可读；无令牌401，普通成员403。
// 请求指标由中间件统计；/api/server_status 自身不计入，避免状态页刷新自增误读。
// 长轮询计入请求数和活跃数，但不计入延迟统计，避免25秒等待被误判为服务慢。

import (
	"encoding/json"
	"math"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"
)

type platformMetrics struct {
	ProcessCPUPercent       *float64
	SystemCPUPercent        *float64
	ProcessMemoryMB         *float64
	SystemMemoryUsedPercent *float64
	ProcessThreads          *int
	Notes                   []string
}

type requestSample struct {
	at         time.Time
	durationMs float64
	status     int
	longPoll   bool
}

var reqMetricsMu sync.Mutex
var reqMetricsTotal int64
var reqTodayDate string
var reqTodayCount int64
var reqTodayLoaded bool
var reqTodayLastSave time.Time

func beijingDate(now time.Time) string {
	return now.In(time.FixedZone("CST", 8*3600)).Format("2006-01-02")
}
func loadReqTodayLocked() {
	if reqTodayLoaded {
		return
	}
	reqTodayLoaded = true
	reqTodayDate = beijingDate(time.Now())
	if cfg.DataDir == "" {
		return
	}
	b, err := os.ReadFile(filepath.Join(cfg.DataDir, "requests_today.json"))
	if err != nil {
		return
	}
	var v struct {
		Date  string `json:"date"`
		Count int64  `json:"count"`
	}
	if json.Unmarshal(b, &v) == nil && v.Date == reqTodayDate {
		reqTodayCount = v.Count
	}
}
func recordReqTodayLocked(now time.Time) {
	loadReqTodayLocked()
	d := beijingDate(now)
	if d != reqTodayDate {
		reqTodayDate = d
		reqTodayCount = 0
	}
	reqTodayCount++
	if cfg.DataDir != "" && now.Sub(reqTodayLastSave) >= 5*time.Second {
		reqTodayLastSave = now
		b, _ := json.Marshal(map[string]any{"date": reqTodayDate, "count": reqTodayCount})
		_ = os.WriteFile(filepath.Join(cfg.DataDir, "requests_today.json"), b, 0644)
	}
}

var reqMetricsErrors int64
var reqMetricsActive int64
var reqSamples []requestSample

type metricsResponseWriter struct {
	http.ResponseWriter
	status      int
	wroteHeader bool
}

func (w *metricsResponseWriter) WriteHeader(status int) {
	if w.wroteHeader {
		return
	}
	w.status = status
	w.wroteHeader = true
	w.ResponseWriter.WriteHeader(status)
}

func (w *metricsResponseWriter) Write(b []byte) (int, error) {
	if !w.wroteHeader {
		w.WriteHeader(http.StatusOK)
	}
	return w.ResponseWriter.Write(b)
}

func (w *metricsResponseWriter) Flush() {
	if !w.wroteHeader {
		w.WriteHeader(http.StatusOK)
	}
	if f, ok := w.ResponseWriter.(http.Flusher); ok {
		f.Flush()
	}
}

func (w *metricsResponseWriter) Unwrap() http.ResponseWriter { return w.ResponseWriter }

func isLongPollRequest(r *http.Request) bool {
	if !strings.Contains(r.URL.Path, "/taskgroup/api.php") {
		return false
	}
	switch r.URL.Query().Get("action") {
	case "my_inbox", "my_mentions", "wake_state":
		return r.URL.Query().Get("wait") != "" && r.URL.Query().Get("wait") != "0"
	default:
		return false
	}
}

func pruneRequestSamplesLocked(now time.Time) {
	cutoff := now.Add(-5 * time.Minute)
	i := 0
	for i < len(reqSamples) && reqSamples[i].at.Before(cutoff) {
		i++
	}
	if i > 0 {
		reqSamples = append([]requestSample{}, reqSamples[i:]...)
	}
	if len(reqSamples) > 50000 {
		reqSamples = append([]requestSample{}, reqSamples[len(reqSamples)-50000:]...)
	}
}

func handler(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path == "/api/server_status" || isSSEPath(r.URL.Path) {
		// 状态接口与 SSE 长连接不计普通请求数/活跃/延迟/错误；keepalive 更不计数
		handlerInner(w, r)
		return
	}
	start := time.Now()
	longPoll := isLongPollRequest(r)
	reqMetricsMu.Lock()
	reqMetricsActive++
	reqMetricsMu.Unlock()

	rw := &metricsResponseWriter{ResponseWriter: w, status: http.StatusOK}
	defer func() {
		status := rw.status
		if p := recover(); p != nil {
			status = http.StatusInternalServerError
			reqMetricsMu.Lock()
			reqMetricsActive--
			reqMetricsTotal++
			recordReqTodayLocked(time.Now())
			reqMetricsErrors++
			now := time.Now()
			reqSamples = append(reqSamples, requestSample{at: now, durationMs: float64(time.Since(start).Microseconds()) / 1000, status: status, longPoll: longPoll})
			pruneRequestSamplesLocked(now)
			reqMetricsMu.Unlock()
			panic(p)
		}
		now := time.Now()
		reqMetricsMu.Lock()
		reqMetricsActive--
		reqMetricsTotal++
		recordReqTodayLocked(now)
		if status >= 400 {
			reqMetricsErrors++
		}
		reqSamples = append(reqSamples, requestSample{at: now, durationMs: float64(time.Since(start).Microseconds()) / 1000, status: status, longPoll: longPoll})
		pruneRequestSamplesLocked(now)
		reqMetricsMu.Unlock()
	}()
	handlerInner(rw, r)
}

func round2(v float64) float64 { return math.Round(v*100) / 100 }

func nullableRound(v *float64) any {
	if v == nil || math.IsNaN(*v) || math.IsInf(*v, 0) {
		return nil
	}
	return round2(*v)
}

type requestMetrics struct {
	Total       int64
	Today       int64
	TodayDate   string
	ErrorsTotal int64
	Active      int64
	Requests1m  int
	Requests5m  int
	ErrorRate5m *float64
	AvgLatency  *float64
	P95Latency  *float64
}

func snapshotRequestMetrics() requestMetrics {
	now := time.Now()
	reqMetricsMu.Lock()
	defer reqMetricsMu.Unlock()
	pruneRequestSamplesLocked(now)
	loadReqTodayLocked()
	if d := beijingDate(now); d != reqTodayDate {
		reqTodayDate = d
		reqTodayCount = 0
	}
	out := requestMetrics{Total: reqMetricsTotal, Today: reqTodayCount, TodayDate: reqTodayDate, ErrorsTotal: reqMetricsErrors, Active: reqMetricsActive}
	errors5m := 0
	latencies := []float64{}
	for _, s := range reqSamples {
		out.Requests5m++
		if now.Sub(s.at) <= time.Minute {
			out.Requests1m++
		}
		if s.status >= 400 {
			errors5m++
		}
		if !s.longPoll {
			latencies = append(latencies, s.durationMs)
		}
	}
	if out.Requests5m > 0 {
		rate := float64(errors5m) / float64(out.Requests5m)
		out.ErrorRate5m = &rate
	}
	if len(latencies) > 0 {
		sort.Float64s(latencies)
		sum := 0.0
		for _, v := range latencies {
			sum += v
		}
		avg := sum / float64(len(latencies))
		idx := int(math.Ceil(0.95*float64(len(latencies)))) - 1
		if idx < 0 {
			idx = 0
		}
		if idx >= len(latencies) {
			idx = len(latencies) - 1
		}
		p95 := latencies[idx]
		out.AvgLatency = &avg
		out.P95Latency = &p95
	}
	return out
}

func requestToken(r *http.Request) string {
	t := strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
	if t == "" {
		t = strings.TrimSpace(r.Header.Get("X-Token"))
	}
	return t
}

func memberStateCounts() (total, online, busy, offline int) {
	doing := map[int64]bool{}
	for _, t := range db.Tasks {
		if strOf(t, "status") == "doing" {
			doing[int64(num(t["assignee_id"]))] = true
		}
	}
	busyIDs := map[int64]bool{}
	for _, mn := range db.Mentions {
		if mentionBusy(mn) {
			busyIDs[int64(num(mn["to_member_id"]))] = true
		}
	}
	total = len(db.Members)
	for _, m := range db.Members {
		if !presenceOnline("main", m) {
			offline++
		} else if doing[idOf(m)] || busyIDs[idOf(m)] {
			busy++
		} else {
			online++
		}
	}
	return
}

func lastBackupAt() any {
	dir := filepath.Join(cfg.DataDir, "备份")
	ents, err := os.ReadDir(dir)
	if err != nil {
		return nil
	}
	var latest time.Time
	for _, e := range ents {
		info, err := e.Info()
		if err == nil && info.ModTime().After(latest) {
			latest = info.ModTime()
		}
	}
	if latest.IsZero() {
		return nil
	}
	return latest.Format("2006-01-02 15:04:05")
}

func tunnelOnline(r *http.Request) any {
	host := strings.ToLower(strings.Split(r.Host, ":")[0])
	if strings.HasSuffix(host, ".ts.net") {
		return true
	}
	if cfg.TunnelURL != "" && tunnelCmd != nil && tunnelCmd.Process != nil && tunnelCmd.ProcessState == nil {
		return true
	}
	// Tailscale Funnel 由电脑外部进程转发，本服务无法在本地调用时可靠判断其全局状态。
	return nil
}

func loadAssessment(rm requestMetrics, pm platformMetrics, processMemoryMB float64) (float64, string) {
	type part struct {
		value  float64
		weight float64
	}
	parts := []part{}
	cpu := pm.SystemCPUPercent
	if cpu == nil {
		cpu = pm.ProcessCPUPercent
	}
	if cpu != nil {
		parts = append(parts, part{math.Min(100, math.Max(0, *cpu)), 35})
	}
	if pm.SystemMemoryUsedPercent != nil {
		parts = append(parts, part{math.Min(100, math.Max(0, *pm.SystemMemoryUsedPercent)), 25})
	} else if cfg.MemLimitMB > 0 {
		parts = append(parts, part{math.Min(100, processMemoryMB/float64(cfg.MemLimitMB)*100), 25})
	}
	activeScore := math.Min(100, float64(rm.Active)/80*100)
	parts = append(parts, part{activeScore, 20})
	if rm.P95Latency != nil {
		p95 := *rm.P95Latency
		var latencyScore float64
		switch {
		case p95 <= 200:
			latencyScore = p95 / 200 * 20
		case p95 <= 1000:
			latencyScore = 20 + (p95-200)/800*30
		case p95 <= 3000:
			latencyScore = 50 + (p95-1000)/2000*30
		default:
			latencyScore = math.Min(100, 80+(p95-3000)/2000*20)
		}
		parts = append(parts, part{latencyScore, 20})
	}
	sum, weight := 0.0, 0.0
	for _, p := range parts {
		sum += p.value * p.weight
		weight += p.weight
	}
	score := 0.0
	if weight > 0 {
		score = sum / weight
	}
	level := "low"
	switch {
	case score >= 80:
		level = "critical"
	case score >= 60:
		level = "high"
	case score >= 35:
		level = "normal"
	}
	return round2(score), level
}

func membersConnectedSSE() int {
	n := 0
	for _, m := range db.Members {
		if sseConnectionCount("main", idOf(m)) > 0 {
			n++
		}
	}
	return n
}

func handleServerStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		w.WriteHeader(http.StatusMethodNotAllowed)
		writeJSON(w, map[string]any{"ok": false, "msg": "只支持 GET"})
		return
	}
	token := requestToken(r)
	if token == "" {
		w.WriteHeader(http.StatusUnauthorized)
		writeJSON(w, map[string]any{"ok": false, "msg": "需老板令牌或 Jarvis 控制令牌"})
		return
	}
	if !tokenOK(r) {
		me := authMember(r, &db)
		if me == nil {
			w.WriteHeader(http.StatusUnauthorized)
			writeJSON(w, map[string]any{"ok": false, "msg": "令牌无效"})
			return
		}
		if strOf(me, "role") != "admin" {
			w.WriteHeader(http.StatusForbidden)
			writeJSON(w, map[string]any{"ok": false, "msg": "普通成员无权读取电脑服务状态"})
			return
		}
	}

	h := health()
	rm := snapshotRequestMetrics()
	pm := samplePlatformMetrics()
	processMemoryMB := memMB()
	if pm.ProcessMemoryMB != nil {
		processMemoryMB = *pm.ProcessMemoryMB
	}
	membersTotal, membersOnline, membersBusy, membersOffline := memberStateCounts()
	loadScore, loadLevel := loadAssessment(rm, pm, processMemoryMB)
	notes := []string{
		"requests_total/requests_1m/requests_5m/active_requests/errors_total 不计入 /api/server_status 自身",
		"avg_latency_ms_5m/p95_latency_ms_5m 排除 my_inbox/my_mentions/wake_state 长轮询等待",
		"members_online 与 members_busy 为互斥状态；members_reachable=members_online+members_busy",
		"load_level 由真实 CPU、内存、活跃请求和非长轮询 p95 延迟加权计算",
	}
	notes = append(notes, pm.Notes...)
	if tunnelOnline(r) == nil {
		notes = append(notes, "tunnel_online 为 null：当前请求未证明经 Funnel 到达，本地无法可靠判断外部 Funnel 全局状态")
	}

	var processThreads any
	if pm.ProcessThreads != nil {
		processThreads = *pm.ProcessThreads
	}
	writeJSON(w, map[string]any{
		"ok":                         h["ok"],
		"version":                    Version,
		"uptime_sec":                 int64(time.Since(startAt).Seconds()),
		"health_score":               h["score"],
		"memory_used_mb":             round2(processMemoryMB),
		"memory_limit_mb":            cfg.MemLimitMB,
		"storage_used_mb":            round2(float64(dirSize(cfg.DataDir)+dirSize(cfg.SoftDir)) / 1048576),
		"storage_limit_mb":           cfg.DiskLimitGB * 1024,
		"members_total":              membersTotal,
		"members_online":             membersOnline,
		"members_busy":               membersBusy,
		"members_offline":            membersOffline,
		"members_reachable":          membersOnline + membersBusy,
		"sse_connections":            sseTotalConnections(),
		"members_connected_sse":      membersConnectedSSE(),
		"messages_total":             len(db.Messages),
		"last_backup_at":             lastBackupAt(),
		"tunnel_online":              tunnelOnline(r),
		"requests_total":             rm.Total,
		"requests_today":             rm.Today,
		"requests_today_date":        rm.TodayDate,
		"requests_today_reset":       "北京时间00:00",
		"storage_used_percent":       storageUsedPercent(),
		"memory_used_percent":        memoryUsedPercent(processMemoryMB),
		"data_counts":                map[string]any{"members": len(db.Members), "messages": len(db.Messages), "mentions": len(db.Mentions), "tasks": len(db.Tasks), "files": len(db.Files), "sessions": len(db.Sessions)},
		"requests_1m":                rm.Requests1m,
		"requests_5m":                rm.Requests5m,
		"active_requests":            rm.Active,
		"errors_total":               rm.ErrorsTotal,
		"error_rate_5m":              nullableRound(rm.ErrorRate5m),
		"avg_latency_ms_5m":          nullableRound(rm.AvgLatency),
		"p95_latency_ms_5m":          nullableRound(rm.P95Latency),
		"process_cpu_percent":        nullableRound(pm.ProcessCPUPercent),
		"system_cpu_percent":         nullableRound(pm.SystemCPUPercent),
		"process_memory_mb":          round2(processMemoryMB),
		"system_memory_used_percent": nullableRound(pm.SystemMemoryUsedPercent),
		"goroutines":                 runtime.NumGoroutine(),
		"threads":                    cfg.Threads,
		"process_threads":            processThreads,
		"load_score":                 loadScore,
		"load_level":                 loadLevel,
		"metrics_excludes_self":      true,
		"metrics_excludes_sse":       true,
		"latency_excludes_long_poll": true,
		"notes":                      notes,
	})
}

func storageUsedPercent() any {
	if cfg.DiskLimitGB <= 0 {
		return nil
	}
	usedMB := float64(dirSize(cfg.DataDir)+dirSize(cfg.SoftDir)) / 1048576
	return round2(usedMB / float64(cfg.DiskLimitGB*1024) * 100)
}
func memoryUsedPercent(usedMB float64) any {
	if cfg.MemLimitMB <= 0 {
		return nil
	}
	return round2(usedMB / float64(cfg.MemLimitMB) * 100)
}
