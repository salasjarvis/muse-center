package main

// 自动重启 / 异常报警 / 每日备份 / 公网隧道
import (
	"bytes"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"time"
)

type Alert struct {
	Time string `json:"time"`
	Kind string `json:"kind"`
	Msg  string `json:"msg"`
	Ack  bool   `json:"ack"`
}

var alertMu sync.Mutex
var alerts = []Alert{}
var lastDailyBackup string
var lastDailyRestart string
var tunnelCmd *exec.Cmd

func alertsPath() string { return filepath.Join(cfg.DataDir, "报警.json") }
func loadAlerts() {
	if b, err := os.ReadFile(alertsPath()); err == nil {
		json.Unmarshal(b, &alerts)
	}
	if b, err := os.ReadFile(filepath.Join(cfg.DataDir, "每日任务.json")); err == nil {
		var m map[string]string
		json.Unmarshal(b, &m)
		lastDailyBackup = m["backup"]
		lastDailyRestart = m["restart"]
	}
}
func saveDailyMarks() {
	b, _ := json.Marshal(map[string]string{"backup": lastDailyBackup, "restart": lastDailyRestart})
	os.WriteFile(filepath.Join(cfg.DataDir, "每日任务.json"), b, 0644)
}
func raiseAlert(kind, msg string) {
	a := Alert{Time: time.Now().Format("2006-01-02 15:04:05"), Kind: kind, Msg: msg}
	alertMu.Lock()
	for i := len(alerts) - 1; i >= 0 && i >= len(alerts)-5; i-- {
		if alerts[i].Kind == kind && alerts[i].Msg == msg {
			alertMu.Unlock()
			return
		}
	}
	alerts = append(alerts, a)
	if len(alerts) > 100 {
		alerts = alerts[len(alerts)-100:]
	}
	b, _ := json.MarshalIndent(alerts, "", " ")
	os.MkdirAll(cfg.DataDir, 0755)
	os.WriteFile(alertsPath(), b, 0644)
	alertMu.Unlock()
	logf("异常报警[%s] %s", kind, msg)
	if cfg.AlertWebhook != "" {
		go func() {
			body, _ := json.Marshal(map[string]any{"title": "电脑服务器异常报警", "kind": kind, "msg": msg, "time": a.Time})
			req, err := http.NewRequest("POST", cfg.AlertWebhook, bytes.NewReader(body))
			if err == nil {
				req.Header.Set("Content-Type", "application/json")
				client := &http.Client{Timeout: 10 * time.Second}
				if resp, err := client.Do(req); err == nil {
					resp.Body.Close()
				}
			}
		}()
	}
}
func unackedAlerts() int {
	n := 0
	for _, a := range alerts {
		if !a.Ack {
			n++
		}
	}
	return n
}
func dailyBackup(reason string) map[string]any {
	doBackup()
	files := []string{}
	for _, info := range listApps() {
		n := info["name"].(string)
		d := loadApp(n)
		fn := "每日备份_" + n + "_" + time.Now().Format("20060102") + ".json"
		b, _ := json.MarshalIndent(exportOf(d), "", " ")
		os.MkdirAll(filepath.Join(cfg.DataDir, "备份"), 0755)
		if os.WriteFile(filepath.Join(cfg.DataDir, "备份", fn), b, 0644) == nil {
			files = append(files, fn)
		}
	}
	cleanupOld()
	lastDailyBackup = time.Now().Format("2006-01-02")
	saveDailyMarks()
	logf("每日备份完成(%s) 软件%d个", reason, len(files))
	return map[string]any{"ok": true, "date": lastDailyBackup, "appFiles": files}
}
func startOps() {
	loadAlerts()
	go func() {
		for {
			time.Sleep(30 * time.Second)
			now := time.Now()
			if memMB() > float64(cfg.MemLimitMB)*0.95 {
				raiseAlert("内存", fmt.Sprintf("内存占用 %.0fMB 超过上限 %dMB 的95%%", memMB(), cfg.MemLimitMB))
				if cfg.AutoRestart {
					logf("内存超限，自动重启服务器")
					restartSelf()
				}
			}
			if _, err := os.Stat(cfg.DataDir); err != nil {
				raiseAlert("数据目录", "数据目录不可访问："+cfg.DataDir)
			}
			usedGB := float64(dirSize(cfg.DataDir)+dirSize(cfg.SoftDir)) / 1073741824
			if cfg.DiskLimitGB > 0 && usedGB > float64(cfg.DiskLimitGB)*0.9 {
				raiseAlert("存储", fmt.Sprintf("存储已用 %.2fGB，超过分配 %dGB 的90%%", usedGB, cfg.DiskLimitGB))
			}
			today := now.Format("2006-01-02")
			if cfg.DailyBackupHour >= 0 && now.Hour() == cfg.DailyBackupHour && lastDailyBackup != today {
				dailyBackup("定时")
			}
			if cfg.AutoRestart && cfg.RestartHour >= 0 && now.Hour() == cfg.RestartHour && lastDailyRestart != today && time.Since(startAt) > 10*time.Minute {
				lastDailyRestart = today
				saveDailyMarks()
				logf("每日自动重启（%d点）", cfg.RestartHour)
				restartSelf()
			}
		}
	}()
}
func runTunnelCmd(cmd *exec.Cmd, re *regexp.Regexp, waitSec int) (string, error) {
	logDir := filepath.Join(cfg.DataDir, "日志")
	os.MkdirAll(logDir, 0755)
	logPath := filepath.Join(logDir, fmt.Sprintf("隧道-%d.log", time.Now().Unix()))
	lf, err := os.Create(logPath)
	if err != nil {
		return "", err
	}
	cmd.Stdout = lf
	cmd.Stderr = lf
	if err := cmd.Start(); err != nil {
		lf.Close()
		return "", err
	}
	tunnelCmd = cmd
	done := make(chan error, 1)
	go func() { done <- cmd.Wait(); lf.Close() }()
	for i := 0; i < waitSec; i++ {
		select {
		case err := <-done:
			b, _ := os.ReadFile(logPath)
			tail := string(b)
			if len(tail) > 300 {
				tail = tail[len(tail)-300:]
			}
			if tunnelCmd == cmd {
				tunnelCmd = nil
			}
			return "", fmt.Errorf("隧道进程退出 %v：%s", err, strings.TrimSpace(tail))
		case <-time.After(time.Second):
		}
		b, _ := os.ReadFile(logPath)
		if m := re.FindString(string(b)); m != "" {
			cfg.TunnelURL = m
			saveCfg()
			logf("公网隧道已通 %s", m)
			// 进程退出后清掉失效地址，避免界面显示假地址
			go func(c *exec.Cmd, url string) {
				<-done
				if tunnelCmd == c {
					tunnelCmd = nil
					if cfg.TunnelURL == url {
						cfg.TunnelURL = ""
						saveCfg()
					}
					raiseAlert("隧道", "公网隧道已断开，地址失效，需重新开启")
				}
			}(cmd, m)
			return m, nil
		}
	}
	cmd.Process.Kill()
	if tunnelCmd == cmd {
		tunnelCmd = nil
	}
	return "", fmt.Errorf("隧道启动超时（%d秒未拿到地址）", waitSec)
}
func tunnelStart() (map[string]any, error) {
	if cfg.TunnelURL != "" && tunnelCmd != nil && tunnelCmd.ProcessState == nil {
		return map[string]any{"ok": true, "tunnelUrl": cfg.TunnelURL, "msg": "隧道已在运行"}, nil
	}
	// 首选 Cloudflare 快速隧道
	exeName := "cloudflared"
	asset := "cloudflared-linux-amd64"
	if runtime.GOOS == "windows" {
		exeName = "cloudflared.exe"
		asset = "cloudflared-windows-amd64.exe"
	}
	exe := filepath.Join(cfg.DataDir, exeName)
	if _, err := os.Stat(exe); err != nil {
		url := "https://" + "github.com/cloudflare/cloudflared/releases/latest/download/" + asset
		logf("下载 cloudflared 隧道程序…")
		resp, err := (&http.Client{Timeout: 180 * time.Second}).Get(url)
		if err == nil && resp.StatusCode == 200 {
			out, cerr := os.Create(exe)
			if cerr == nil {
				io.Copy(out, resp.Body)
				out.Close()
				os.Chmod(exe, 0755)
			}
		}
		if resp != nil {
			resp.Body.Close()
		}
	}
	var cfErr error
	if _, err := os.Stat(exe); err == nil {
		cmd := exec.Command(exe, "tunnel", "--no-autoupdate", "--url", fmt.Sprintf("http://127.0.0.1:%d", Port))
		if m, err := runTunnelCmd(cmd, regexp.MustCompile(`https://[a-z0-9-]+\.trycloudflare\.com`), 45); err == nil {
			return map[string]any{"ok": true, "tunnelUrl": m, "provider": "cloudflare", "note": "快速隧道免费地址，服务器重启后地址会变；访问需 Muse中心令牌"}, nil
		} else {
			cfErr = err
			logf("Cloudflare隧道失败，改走备用隧道：%v", err)
		}
	}
	// 备用 localhost.run（免注册 SSH 隧道）；公网访问仍需 Muse中心令牌验证
	sshExe, _ := exec.LookPath("ssh")
	if sshExe == "" && runtime.GOOS == "windows" {
		for _, cand := range []string{`C:\Windows\System32\OpenSSH\ssh.exe`, `C:\Program Files\Git\usr\bin\ssh.exe`, `C:\Program Files (x86)\Git\usr\bin\ssh.exe`} {
			if _, err := os.Stat(cand); err == nil {
				sshExe = cand
				break
			}
		}
		if sshExe == "" {
			sshExe = `C:\Windows\System32\OpenSSH\ssh.exe`
		}
	}
	nullFile := "/dev/null"
	if runtime.GOOS == "windows" {
		nullFile = "NUL"
	}
	cmd := exec.Command(sshExe, "-o", "StrictHostKeyChecking=no", "-o", "UserKnownHostsFile="+nullFile,
		"-o", "ServerAliveInterval=30", "-o", "ExitOnForwardFailure=yes",
		"-R", fmt.Sprintf("80:127.0.0.1:%d", Port), "nokey@localhost.run")
	if m, err := runTunnelCmd(cmd, regexp.MustCompile(`https://[a-z0-9.-]+\.lhr\.life`), 45); err == nil {
		return map[string]any{"ok": true, "tunnelUrl": m, "provider": "localhost.run", "note": "备用隧道免费地址，断开重连后地址会变；访问需 Muse中心令牌"}, nil
	} else {
		raiseAlert("隧道", fmt.Sprintf("公网隧道开启失败 cloudflare=%v localhost.run=%v", cfErr, err))
		return nil, fmt.Errorf("隧道开启失败：cloudflare=%v；localhost.run=%v", cfErr, err)
	}
}
func tunnelStop() map[string]any {
	if tunnelCmd != nil && tunnelCmd.Process != nil {
		tunnelCmd.Process.Kill()
		tunnelCmd = nil
	}
	cfg.TunnelURL = ""
	saveCfg()
	logf("公网隧道已关闭")
	return map[string]any{"ok": true, "msg": "隧道已关闭"}
}

var rateMu sync.Mutex
var rateMap = map[string][]time.Time{}
var failMap = map[string][]time.Time{}

func clientIP(r *http.Request) string {
	// 公网隧道（Cloudflare/localhost.run/Funnel）都从本机转发，必须认转发头里的真实 IP，
	// 否则公网请求会被误判成本机直连而绕过令牌验证。
	if ip := r.Header.Get("Cf-Connecting-Ip"); ip != "" {
		return strings.TrimSpace(ip)
	}
	if xff := r.Header.Get("X-Forwarded-For"); xff != "" {
		return strings.TrimSpace(strings.Split(xff, ",")[0])
	}
	if ip := r.Header.Get("X-Real-Ip"); ip != "" {
		return strings.TrimSpace(ip)
	}
	host := r.RemoteAddr
	if i := strings.LastIndex(host, ":"); i > 0 {
		host = host[:i]
	}
	return strings.Trim(host, "[]")
}
func isLoopback(r *http.Request) bool {
	// 带任何转发头的请求一律不是本机直连（隧道转发必带转发头）
	if r.Header.Get("Cf-Connecting-Ip") != "" || r.Header.Get("X-Forwarded-For") != "" || r.Header.Get("X-Real-Ip") != "" {
		return false
	}
	ip := clientIP(r)
	return ip == "127.0.0.1" || ip == "::1" || ip == "localhost"
}
func rateAllow(ip string, limit int) bool {
	rateMu.Lock()
	defer rateMu.Unlock()
	now := time.Now()
	var keep []time.Time
	for _, t := range rateMap[ip] {
		if now.Sub(t) < time.Minute {
			keep = append(keep, t)
		}
	}
	if len(keep) >= limit {
		rateMap[ip] = keep
		return false
	}
	rateMap[ip] = append(keep, now)
	if len(rateMap) > 10000 {
		rateMap = map[string][]time.Time{}
	}
	return true
}
func authFail(ip string) {
	rateMu.Lock()
	now := time.Now()
	var keep []time.Time
	for _, t := range failMap[ip] {
		if now.Sub(t) < 5*time.Minute {
			keep = append(keep, t)
		}
	}
	keep = append(keep, now)
	failMap[ip] = keep
	n := len(keep)
	rateMu.Unlock()
	if n == 5 || n == 10 {
		raiseAlert("安全", fmt.Sprintf("IP %s 鉴权失败 %d 次，已限流锁定", ip, n))
	}
}
func lockedOut(ip string) bool {
	rateMu.Lock()
	defer rateMu.Unlock()
	now := time.Now()
	n := 0
	for _, t := range failMap[ip] {
		if now.Sub(t) < 5*time.Minute {
			n++
		}
	}
	return n >= 10
}
func tokenOK(r *http.Request) bool {
	t := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
	return len(t) == len(ctrlToken) && subtle.ConstantTimeCompare([]byte(t), []byte(ctrlToken)) == 1
}
func memberOK(r *http.Request, d *DB) bool {
	t := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
	if t == "" {
		return false
	}
	if tokenOK(r) {
		return true
	}
	h := sha256.Sum256([]byte(t))
	hs := hex.EncodeToString(h[:])
	// Muse中心令牌验证：主数据成员 + Muse中心隔离空间成员，老板/成员令牌都认
	for _, members := range [][]map[string]any{d.Members, loadApp("Muse中心").Members} {
		for _, m := range members {
			if v, ok := m["token_hash"].(string); ok && len(v) == len(hs) && subtle.ConstantTimeCompare([]byte(v), []byte(hs)) == 1 {
				return true
			}
		}
	}
	return false
}

// 鉴权规则：本机界面直连免令牌；局域网/组网/公网隧道访问一律要令牌——
// Jarvis 控制令牌或 Muse中心老板/成员令牌（Authorization: Bearer <令牌>）；
// 只有 /health 公开（供隧道连通性检查，不含数据内容）；
// 限流 600次/分钟/IP，鉴权失败10次锁5分钟。
func publicGuard(r *http.Request, p string) bool {
	ip := clientIP(r)
	if lockedOut(ip) && !isLoopback(r) {
		return false
	}
	if !rateAllow(ip, 600) {
		return false
	}
	if isLoopback(r) {
		return true
	}
	if p == "/health" {
		return true
	}
	// 卡密/语音接口自鉴权（verify/token_verify/login/管理老板令牌、语音手机令牌），
	// 与 Cloudflare 版一致放行到接口内校验；无令牌由接口回 401。
	if p == "/apps/astock/data" {
		// A股行情只读接口自带参数白名单+缓存+限流，公开市场数据无秘密
		return true
	}
	// 电脑投屏代理：令牌由本机电脑控制端校验，服务器只转发三个投屏接口
	if strings.HasPrefix(p, "/screen/api/") {
		return true
	}
	if strings.Contains(p, "/cardkey") || strings.Contains(p, "/xiaozhi") {
		return true
	}
	// 成员环境：网页壳无数据可公开；/api/env 在接口内按成员令牌鉴权并隔离
	if p == "/env" || strings.HasPrefix(p, "/env/") || strings.HasPrefix(p, "/api/env") {
		return true
	}
	// SSE 持久连接在接口内按成员令牌鉴权（无/错令牌401并记失败）
	if isSSEPath(p) {
		return true
	}
	// wake_state 无令牌只回两字段；download_file 靠分享key/成员令牌在接口内校验
	if strings.Contains(p, "/taskgroup/api.php") {
		a := r.URL.Query().Get("action")
		if a == "wake_state" || a == "download_file" {
			return true
		}
		// 任务群接口：成员令牌即可（接口内再校验身份），不要求 Jarvis 令牌
		if memberOK(r, &db) {
			return true
		}
		// 通用测试令牌（全员共用、受限）：公网守卫放行到接口内校验，
		// 共享区/共用代码等白名单动作可用，越界动作由接口回403，不在守卫误报401。
		if universalTestTokenOK(r) {
			return true
		}
		// 隔离空间成员令牌也认（接口内按该空间校验）
		if strings.HasPrefix(p, "/apps/") {
			parts := strings.SplitN(strings.TrimPrefix(p, "/apps/"), "/", 2)
			if len(parts) == 2 && validAppName(parts[0]) && authMember(r, loadApp(parts[0])) != nil {
				return true
			}
		}
		authFail(ip)
		return false
	}
	if tokenOK(r) || memberOK(r, &db) {
		return true
	}
	authFail(ip)
	return false
}
