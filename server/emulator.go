package main

// 测试验证共用雷电模拟器“验机测试”：老板 2026-12-25 放行潘凤、马超共用同一实例。
// 新建实例 index=2（不碰老板原有 index=0/1），共享目录隔离到验机测试目录。
// 只允许潘凤、马超本人令牌（或老板 admin）调用白名单动作，不开放任意 shell。

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	emulatorDisplayName = "验机测试"
	emulatorIndex       = "2"
	emulatorSerial      = "127.0.0.1:5559"
	emulatorADBPort     = "5037"
)

var emulatorMu sync.Mutex

func emulatorBaseDir() string {
	if v := strings.TrimSpace(os.Getenv("PANFENG_EMULATOR_DIR")); v != "" {
		return v
	}
	if runtime.GOOS == "windows" {
		return `F:\MUSE\emulator\panfeng-yanji-test`
	}
	return filepath.Join(cfg.DataDir, "成员环境", "panfeng", "emulator")
}

func emulatorLDDir() string {
	if v := strings.TrimSpace(os.Getenv("PANFENG_LDPLAYER_DIR")); v != "" {
		return v
	}
	if runtime.GOOS == "windows" {
		return `F:\安卓模拟器\LDPlayer9`
	}
	return filepath.Join(emulatorBaseDir(), "LDPlayer9")
}

func emulatorSDKDir() string    { return filepath.Join(emulatorBaseDir(), "sdk") }
func emulatorInboxDir() string  { return filepath.Join(emulatorBaseDir(), "inbox") }
func emulatorOutboxDir() string { return filepath.Join(emulatorBaseDir(), "outbox") }
func emulatorLogsDir() string   { return filepath.Join(emulatorBaseDir(), "logs") }

func emulatorLDConsole() string {
	name := "ldconsole"
	if runtime.GOOS == "windows" {
		name += ".exe"
	}
	return filepath.Join(emulatorLDDir(), name)
}

func emulatorADBExe() string {
	name := "adb"
	if runtime.GOOS == "windows" {
		name += ".exe"
	}
	// 用雷电自带 adb：与雷电实例版本匹配，避免新版 adb 杀掉雷电 adb server。
	return filepath.Join(emulatorLDDir(), name)
}

func emulatorEnv() []string {
	os.MkdirAll(emulatorLogsDir(), 0755)
	env := os.Environ()
	env = append(env,
		"ANDROID_HOME="+emulatorSDKDir(),
		"ANDROID_SDK_ROOT="+emulatorSDKDir(),
		"ANDROID_SDK_HOME="+emulatorBaseDir(),
		"ANDROID_ADB_SERVER_PORT="+emulatorADBPort,
		// adb 日志/临时文件只写潘凤隔离目录，避免碰老板目录或因权限失败。
		"TEMP="+emulatorLogsDir(),
		"TMP="+emulatorLogsDir(),
	)
	return env
}

func emulatorRun(timeout time.Duration, name string, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	cmd := exec.CommandContext(ctx, name, args...)
	cmd.Env = emulatorEnv()
	cmd.Dir = emulatorBaseDir()
	out, err := cmd.CombinedOutput()
	if ctx.Err() == context.DeadlineExceeded {
		return string(out), fmt.Errorf("超时（%s）", timeout)
	}
	return string(out), err
}

func emulatorLD(timeout time.Duration, args ...string) (string, error) {
	return emulatorRun(timeout, emulatorLDConsole(), args...)
}

func emulatorADB(timeout time.Duration, args ...string) (string, error) {
	return emulatorRun(timeout, emulatorADBExe(), args...)
}

func emulatorDeviceADB(timeout time.Duration, args ...string) (string, error) {
	full := append([]string{"-s", emulatorSerial}, args...)
	return emulatorADB(timeout, full...)
}

// emulatorListRow 解析 ldconsole list2 中 index=2 的一行。
func emulatorListRow() ([]string, bool) {
	out, err := emulatorLD(15*time.Second, "list2")
	if err != nil {
		return nil, false
	}
	for _, line := range strings.Split(out, "\n") {
		line = strings.TrimSpace(line)
		if strings.HasPrefix(line, emulatorIndex+",") {
			return strings.Split(line, ","), true
		}
	}
	return nil, false
}

func emulatorInstalled() bool {
	if _, err := os.Stat(emulatorLDConsole()); err != nil {
		return false
	}
	if _, err := os.Stat(emulatorADBExe()); err != nil {
		return false
	}
	_, ok := emulatorListRow()
	return ok
}

func emulatorOnline() bool {
	// 雷电实例 adb 端口：index 0=5555，之后每 +1 实例端口 +2，index2=5559。
	emulatorADB(8*time.Second, "connect", emulatorSerial)
	out, err := emulatorADB(8*time.Second, "devices")
	if err != nil {
		return false
	}
	for _, line := range strings.Split(out, "\n") {
		f := strings.Fields(strings.TrimSpace(line))
		if len(f) >= 2 && f[0] == emulatorSerial && f[1] == "device" {
			return true
		}
	}
	return false
}

func emulatorStatus() map[string]any {
	st := map[string]any{
		"name":          emulatorDisplayName,
		"provider":      "雷电模拟器",
		"index":         2,
		"serial":        emulatorSerial,
		"adb_port":      emulatorADBPort,
		"installed":     emulatorInstalled(),
		"online":        false,
		"booted":        false,
		"owner":         "潘凤、马超共用",
		"allowed_users": []string{"潘凤", "马超"},
		"isolated_dir":  emulatorBaseDir(),
	}
	if row, ok := emulatorListRow(); ok && len(row) >= 10 {
		st["width"] = row[7]
		st["height"] = row[8]
		st["dpi"] = row[9]
		st["android_started"] = row[4] == "1"
	}
	if st["installed"] != true {
		st["msg"] = "雷电验机测试实例尚未就绪"
		return st
	}
	if !emulatorOnline() {
		st["msg"] = "模拟器未启动或 adb 未上线，可用 action=start 启动"
		return st
	}
	st["online"] = true
	if out, err := emulatorDeviceADB(8*time.Second, "shell", "getprop", "sys.boot_completed"); err == nil {
		st["booted"] = strings.TrimSpace(out) == "1"
	}
	if out, err := emulatorDeviceADB(8*time.Second, "shell", "getprop", "ro.build.version.release"); err == nil {
		st["android_version"] = strings.TrimSpace(out)
	}
	if out, err := emulatorDeviceADB(8*time.Second, "shell", "getprop", "ro.product.model"); err == nil {
		st["model"] = strings.TrimSpace(out)
	}
	if out, err := emulatorDeviceADB(8*time.Second, "shell", "getprop", "ro.build.version.sdk"); err == nil {
		if sdk, e := strconv.Atoi(strings.TrimSpace(out)); e == nil {
			st["sdk_int"] = sdk
			st["apk_min_sdk_max"] = sdk
			st["apk_hint"] = fmt.Sprintf("验机模拟器 API %d：APK 的 minSdk 必须 <= %d，minSdk 更高的包（如 minSdk 30）装不进去，install 会明确报错不再误报成功", sdk, sdk)
		}
	}
	return st
}

func emulatorStart(visible bool) (map[string]any, error) {
	if !emulatorInstalled() {
		return nil, fmt.Errorf("雷电验机测试实例尚未就绪")
	}
	if emulatorOnline() {
		return emulatorStatus(), nil
	}
	os.MkdirAll(emulatorLogsDir(), 0755)
	os.MkdirAll(emulatorInboxDir(), 0755)
	os.MkdirAll(emulatorOutboxDir(), 0755)
	// 优先用交互式计划任务在老板桌面会话打开窗口；任务不存在时直接 ldconsole launch。
	out, err := emulatorRun(30*time.Second, "schtasks.exe", "/run", "/tn", "MuseYanJiTestLDPlayer")
	if err != nil {
		out, err = emulatorLD(30*time.Second, "launch", "--index", emulatorIndex)
		if err != nil {
			return nil, fmt.Errorf("启动雷电失败：%v %s", err, strings.TrimSpace(out))
		}
	}
	deadline := time.Now().Add(120 * time.Second)
	for time.Now().Before(deadline) {
		if emulatorOnline() {
			break
		}
		time.Sleep(3 * time.Second)
	}
	st := emulatorStatus()
	st["visible_requested"] = visible
	st["start_output"] = strings.TrimSpace(out)
	if st["online"] != true {
		st["msg"] = "启动命令已发出，adb 尚未上线；稍后用 action=status 复查"
	}
	return st, nil
}

func emulatorStop() (map[string]any, error) {
	if !emulatorInstalled() {
		return nil, fmt.Errorf("雷电验机测试实例尚未就绪")
	}
	out, err := emulatorLD(30*time.Second, "quit", "--index", emulatorIndex)
	// 断开隔离 adb 连接，不影响老板其他设备。
	emulatorADB(8*time.Second, "disconnect", emulatorSerial)
	st := emulatorStatus()
	st["stop_output"] = strings.TrimSpace(out)
	return st, err
}

var emulatorPackageRe = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$`)
var emulatorTextRe = regexp.MustCompile(`^[A-Za-z0-9 _.\-@:/]+$`)

func emulatorSafeAPKName(name string) (string, bool) {
	base := filepath.Base(strings.TrimSpace(name))
	if base == "." || base == string(os.PathSeparator) || base != strings.TrimSpace(name) {
		return "", false
	}
	if !strings.HasSuffix(strings.ToLower(base), ".apk") {
		return "", false
	}
	if strings.Contains(base, "..") {
		return "", false
	}
	return base, true
}

// adb shell / adb install 经常“进程退出码 0、输出里写 Failure/Error”，
// 旧逻辑只看 err 就回 ok=true，是 launch/install 误报成功的根因。
// 这里统一解析输出文本，失败一律转成真错误（非 200、ok=false）。
func emulatorOutputFailure(out string) string {
	low := strings.ToLower(out)
	markers := []string{
		"failure [", "install_failed", "error:", "error type",
		"unable to resolve intent", "activity not started",
		"no activity found", "securityexception", "permission denial",
		"does not exist", "unknown package", "failed to",
	}
	for _, m := range markers {
		if strings.Contains(low, m) {
			return strings.TrimSpace(out)
		}
	}
	return ""
}

func emulatorSDKInt() int {
	out, err := emulatorDeviceADB(8*time.Second, "shell", "getprop", "ro.build.version.sdk")
	if err != nil {
		return 0
	}
	n, _ := strconv.Atoi(strings.TrimSpace(out))
	return n
}

func emulatorInstallHint(out string) string {
	if strings.Contains(out, "INSTALL_FAILED_OLDER_SDK") || strings.Contains(out, "INSTALL_PARSE_FAILED") {
		if sdk := emulatorSDKInt(); sdk > 0 {
			return fmt.Sprintf("；验机模拟器是 API %d，APK 的 minSdk 高于 %d（如 minSdk 30）无法安装，请用 minSdk<=%d 的测试包，或升级模拟器安卓版本后再测", sdk, sdk, sdk)
		}
		return "；多为 APK 的 minSdk 高于模拟器 API，请用 minSdk 不高于模拟器 API 的测试包"
	}
	return ""
}

func emulatorValidPNG(b []byte) bool {
	return len(b) > 8 && len(b) <= 20<<20 &&
		bytes.Equal(b[:8], []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'})
}

func emulatorScreenshot() (map[string]any, error) {
	if !emulatorOnline() {
		return nil, fmt.Errorf("模拟器未启动或未上线，先 action=start")
	}
	os.MkdirAll(emulatorOutboxDir(), 0755)
	name := "screenshot_" + time.Now().Format("20060102_150405") + ".png"
	path := filepath.Join(emulatorOutboxDir(), name)
	var errs []string
	// 路径一：exec-out 直出 PNG（捕获 stderr，旧版吞掉 stderr 只剩 exit status 无法定位）。
	for attempt := 1; attempt <= 2; attempt++ {
		ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
		cmd := exec.CommandContext(ctx, emulatorADBExe(), "-s", emulatorSerial, "exec-out", "screencap", "-p")
		cmd.Env = emulatorEnv()
		cmd.Dir = emulatorBaseDir()
		var stderr bytes.Buffer
		cmd.Stderr = &stderr
		png, err := cmd.Output()
		cancel()
		if err == nil && emulatorValidPNG(png) {
			if werr := os.WriteFile(path, png, 0644); werr != nil {
				return nil, werr
			}
			return map[string]any{"file": name, "size": len(png), "mime": "image/png", "method": "exec-out",
				"png_base64": base64.StdEncoding.EncodeToString(png)}, nil
		}
		errs = append(errs, fmt.Sprintf("exec-out第%d次 err=%v stderr=%s bytes=%d", attempt, err, strings.TrimSpace(stderr.String()), len(png)))
		emulatorADB(8*time.Second, "connect", emulatorSerial)
	}
	// 路径二兜底：设备内 screencap 落文件再 pull（雷电 exec-out 偶发空输出/500 时走这条）。
	devPath := "/sdcard/Download/muse_yanji_screenshot.png"
	if out, err := emulatorDeviceADB(30*time.Second, "shell", "screencap", "-p", devPath); err != nil || emulatorOutputFailure(out) != "" {
		errs = append(errs, fmt.Sprintf("device screencap err=%v out=%s", err, strings.TrimSpace(out)))
	} else if out, err := emulatorDeviceADB(30*time.Second, "pull", devPath, path); err != nil {
		errs = append(errs, fmt.Sprintf("pull err=%v out=%s", err, strings.TrimSpace(out)))
	} else if png, rerr := os.ReadFile(path); rerr == nil && emulatorValidPNG(png) {
		emulatorDeviceADB(8*time.Second, "shell", "rm", "-f", devPath)
		return map[string]any{"file": name, "size": len(png), "mime": "image/png", "method": "device-file-pull",
			"png_base64": base64.StdEncoding.EncodeToString(png)}, nil
	} else {
		errs = append(errs, fmt.Sprintf("pull后文件无效 err=%v bytes=%d", rerr, len(png)))
	}
	return nil, fmt.Errorf("截图失败（已重试 exec-out 并兜底落文件 pull）：%s", strings.Join(errs, " | "))
}

type emulatorRequest struct {
	Action  string `json:"action"`
	Visible bool   `json:"visible"`
	File    string `json:"file"`
	Package string `json:"package"`
	X       int    `json:"x"`
	Y       int    `json:"y"`
	X2      int    `json:"x2"`
	Y2      int    `json:"y2"`
	MS      int    `json:"ms"`
	Key     string `json:"key"`
	Text    string `json:"text"`
	Lines   int    `json:"lines"`
}

// 卸载白名单：只允许验机实例 index=2 上明确列出的自研测试包，
// 不开放 com.musecenter.* 通配，防止误传包名误删 Muse中心/卡密等其他测试包。
var emulatorUninstallAllowlist = map[string]bool{
	"com.musecenter.aixuexi": true, "com.musecenter.astock": true,
	"com.musecenter.captureguide": true, "com.musecenter.cardkeyadmin": true,
	"com.musecenter.emuprobe": true, "com.musecenter.ippurewidget": true,
	"com.musecenter.musedashboard": true, "com.musecenter.musetaskgroup": true,
	"com.musecenter.navtools": true, "com.musecenter.netdata": true,
	"com.musecenter.packetcapture": true, "com.musecenter.pcscreen": true,
	"com.musecenter.phonecontrol": true, "com.musecenter.phonemaster": true,
	"com.musecenter.phoneserver": true, "com.musecenter.servercontrol": true,
	"com.musecenter.servermanager": true, "com.musecenter.snake": true,
	"com.musecenter.softwaredownloads": true, "com.musecenter.survivor": true,
	"com.musecenter.webdevassistant": true, "com.musecenter.workhours": true,
}

func emulatorUninstallAllowed(pkg string) bool {
	return emulatorPackageRe.MatchString(pkg) && emulatorUninstallAllowlist[pkg]
}

func emulatorPackages() ([]string, error) {
	out, err := emulatorDeviceADB(30*time.Second, "shell", "pm", "list", "packages", "-3")
	var pkgs []string
	for _, line := range strings.Split(out, "\n") {
		line = strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(line), "package:"))
		if line != "" {
			pkgs = append(pkgs, line)
		}
	}
	if pkgs == nil {
		pkgs = []string{}
	}
	return pkgs, err
}

func emulatorAuditUninstall(actor, pkg, result, output string, pkgs []string) {
	os.MkdirAll(emulatorLogsDir(), 0755)
	row := map[string]any{"time": time.Now().Format("2006-01-02 15:04:05"),
		"actor": actor, "instance_index": 2, "package": pkg,
		"result": result, "output": strings.TrimSpace(output), "packages_after": pkgs}
	b, _ := json.Marshal(row)
	f, err := os.OpenFile(filepath.Join(emulatorLogsDir(), "uninstall_audit.log"),
		os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0644)
	if err == nil {
		f.Write(append(b, '\n'))
		f.Close()
	}
}

func emulatorDo(req emulatorRequest, actor string) (any, int, error) {
	switch req.Action {
	case "status":
		return emulatorStatus(), 200, nil
	case "start":
		st, err := emulatorStart(req.Visible)
		return st, 200, err
	case "stop":
		st, err := emulatorStop()
		return st, 200, err
	case "screenshot":
		r, err := emulatorScreenshot()
		return r, 200, err
	case "install":
		name, ok := emulatorSafeAPKName(req.File)
		if !ok {
			return nil, 400, fmt.Errorf("file 只能是收件箱里的 .apk 文件名，不能带路径")
		}
		if !emulatorOnline() {
			return nil, 409, fmt.Errorf("模拟器未启动或未上线，先 action=start 并等 booted=true")
		}
		path := filepath.Join(emulatorInboxDir(), name)
		if _, err := os.Stat(path); err != nil {
			return nil, 404, fmt.Errorf("收件箱里没有 %s，先 POST /api/env/<panfeng|machao>/emulator/upload 上传 APK", name)
		}
		out, err := emulatorDeviceADB(240*time.Second, "install", "-r", "-t", path)
		res := map[string]any{"file": name, "output": strings.TrimSpace(out), "sdk_int": emulatorSDKInt()}
		if err == nil {
			if f := emulatorOutputFailure(out); f != "" || !strings.Contains(out, "Success") {
				return res, 422, fmt.Errorf("安装失败：%s%s", strings.TrimSpace(out), emulatorInstallHint(out))
			}
		}
		return res, 200, err
	case "launch":
		if !emulatorPackageRe.MatchString(req.Package) {
			return nil, 400, fmt.Errorf("package 格式不对")
		}
		if !emulatorOnline() {
			return nil, 409, fmt.Errorf("模拟器未启动或未上线")
		}
		// 先确认包真装上了：minSdk30 装进 API28 模拟器会 install 失败、包不存在，
		// 旧逻辑 am start 输出 Error 仍回 ok=true，必须在此拦下报真错。
		if pout, perr := emulatorDeviceADB(15*time.Second, "shell", "pm", "path", req.Package); perr != nil || !strings.Contains(pout, "package:") {
			return map[string]any{"package": req.Package, "output": strings.TrimSpace(pout), "sdk_int": emulatorSDKInt()}, 404,
				fmt.Errorf("包 %s 未安装在验机模拟器（API %d），先 install 成功再 launch；若 APK minSdk 高于模拟器 API 会装不上", req.Package, emulatorSDKInt())
		}
		out, err := emulatorDeviceADB(30*time.Second, "shell", "am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", req.Package)
		res := map[string]any{"package": req.Package, "output": strings.TrimSpace(out)}
		if err == nil {
			if f := emulatorOutputFailure(out); f != "" {
				return res, 422, fmt.Errorf("启动失败：%s", f)
			}
		}
		return res, 200, err
	case "uninstall":
		if !emulatorPackageRe.MatchString(req.Package) {
			return nil, 400, fmt.Errorf("package 格式不对")
		}
		if !emulatorUninstallAllowed(req.Package) {
			return nil, 400, fmt.Errorf("包 %s 不在验机卸载白名单内，只允许明确列出的自研测试包", req.Package)
		}
		if !emulatorOnline() {
			return nil, 409, fmt.Errorf("模拟器未启动或未上线")
		}
		before, _ := emulatorPackages()
		installed := false
		for _, p := range before {
			if p == req.Package {
				installed = true
			}
		}
		if !installed {
			res := map[string]any{"package": req.Package, "instance_index": 2,
				"installed": false, "not_installed": true, "packages_after": before}
			emulatorAuditUninstall(actor, req.Package, "not_installed", "", before)
			return res, 404, fmt.Errorf("包 %s 未安装在验机模拟器，未执行卸载", req.Package)
		}
		out, err := emulatorDeviceADB(60*time.Second, "uninstall", req.Package)
		after, _ := emulatorPackages()
		still := false
		for _, p := range after {
			if p == req.Package {
				still = true
			}
		}
		res := map[string]any{"package": req.Package, "instance_index": 2,
			"output": strings.TrimSpace(out), "packages_after": after,
			"package_present": still}
		if err != nil || !strings.Contains(out, "Success") || still {
			emulatorAuditUninstall(actor, req.Package, "failed", out, after)
			return res, 422, fmt.Errorf("卸载失败：%s", strings.TrimSpace(out))
		}
		emulatorAuditUninstall(actor, req.Package, "success", out, after)
		return res, 200, nil
	case "clear_data":
		if !emulatorPackageRe.MatchString(req.Package) {
			return nil, 400, fmt.Errorf("package 格式不对")
		}
		if !emulatorOnline() {
			return nil, 409, fmt.Errorf("模拟器未启动或未上线")
		}
		out, err := emulatorDeviceADB(30*time.Second, "shell", "pm", "clear", req.Package)
		if err == nil && !strings.Contains(out, "Success") {
			return map[string]any{"package": req.Package, "output": strings.TrimSpace(out)}, 422, fmt.Errorf("清数据失败：%s", strings.TrimSpace(out))
		}
		return map[string]any{"package": req.Package, "output": strings.TrimSpace(out)}, 200, err
	case "packages":
		if !emulatorOnline() {
			return nil, 409, fmt.Errorf("模拟器未启动或未上线")
		}
		out, err := emulatorDeviceADB(30*time.Second, "shell", "pm", "list", "packages", "-3")
		var pkgs []string
		for _, line := range strings.Split(out, "\n") {
			line = strings.TrimSpace(strings.TrimPrefix(strings.TrimSpace(line), "package:"))
			if line != "" {
				pkgs = append(pkgs, line)
			}
		}
		return map[string]any{"packages": pkgs}, 200, err
	case "logcat":
		if !emulatorOnline() {
			return nil, 409, fmt.Errorf("模拟器未启动或未上线")
		}
		lines := req.Lines
		if lines <= 0 {
			lines = 200
		}
		if lines > 500 {
			lines = 500
		}
		out, err := emulatorDeviceADB(30*time.Second, "logcat", "-d", "-t", strconv.Itoa(lines))
		if len(out) > 64<<10 {
			out = out[len(out)-(64<<10):]
		}
		return map[string]any{"logcat": out}, 200, err
	case "tap":
		if req.X < 0 || req.X > 10000 || req.Y < 0 || req.Y > 10000 {
			return nil, 400, fmt.Errorf("x/y 超出范围")
		}
		if !emulatorOnline() {
			return nil, 409, fmt.Errorf("模拟器未启动或未上线")
		}
		out, err := emulatorDeviceADB(15*time.Second, "shell", "input", "tap", strconv.Itoa(req.X), strconv.Itoa(req.Y))
		return map[string]any{"output": strings.TrimSpace(out)}, 200, err
	case "swipe":
		for _, v := range []int{req.X, req.Y, req.X2, req.Y2} {
			if v < 0 || v > 10000 {
				return nil, 400, fmt.Errorf("坐标超出范围")
			}
		}
		ms := req.MS
		if ms <= 0 {
			ms = 300
		}
		if ms > 5000 {
			ms = 5000
		}
		if !emulatorOnline() {
			return nil, 409, fmt.Errorf("模拟器未启动或未上线")
		}
		out, err := emulatorDeviceADB(15*time.Second, "shell", "input", "swipe",
			strconv.Itoa(req.X), strconv.Itoa(req.Y), strconv.Itoa(req.X2), strconv.Itoa(req.Y2), strconv.Itoa(ms))
		return map[string]any{"output": strings.TrimSpace(out)}, 200, err
	case "key":
		keys := map[string]string{
			"BACK": "4", "HOME": "3", "ENTER": "66", "MENU": "82",
			"APP_SWITCH": "187", "DEL": "67", "TAB": "61", "ESCAPE": "111",
		}
		code, ok := keys[strings.ToUpper(strings.TrimSpace(req.Key))]
		if !ok {
			return nil, 400, fmt.Errorf("key 只支持 BACK/HOME/ENTER/MENU/APP_SWITCH/DEL/TAB/ESCAPE")
		}
		if !emulatorOnline() {
			return nil, 409, fmt.Errorf("模拟器未启动或未上线")
		}
		out, err := emulatorDeviceADB(15*time.Second, "shell", "input", "keyevent", code)
		return map[string]any{"key": strings.ToUpper(req.Key), "output": strings.TrimSpace(out)}, 200, err
	case "text":
		text := strings.TrimSpace(req.Text)
		if text == "" || len([]rune(text)) > 200 || !emulatorTextRe.MatchString(text) {
			return nil, 400, fmt.Errorf("text 只支持 200 字内字母数字空格和 _.-@:/")
		}
		if !emulatorOnline() {
			return nil, 409, fmt.Errorf("模拟器未启动或未上线")
		}
		out, err := emulatorDeviceADB(15*time.Second, "shell", "input", "text", strings.ReplaceAll(text, " ", "%s"))
		return map[string]any{"output": strings.TrimSpace(out)}, 200, err
	default:
		return nil, 400, fmt.Errorf("action 只支持 status/start/stop/screenshot/install/launch/uninstall/clear_data/packages/logcat/tap/swipe/key/text")
	}
}

func handlePanfengEmulator(w http.ResponseWriter, r *http.Request, me map[string]any, isAdmin bool, parts []string, body []byte) {
	// 潘凤、马超共用同一验机测试实例，各用本人令牌（或老板 admin）；其他成员一律 403。
	// 路径 slug 必须与本人一致（admin 除外），防止借用对方入口混淆日志。
	name := strOf(me, "name")
	slugByName := map[string]string{"潘凤": "panfeng", "马超": "machao"}
	ownSlug, allowed := slugByName[name]
	if !isAdmin && !isTestTokenMember(me) && (!allowed || parts[0] != ownSlug) {
		w.WriteHeader(403)
		writeJSON(w, map[string]any{"ok": false, "msg": "验机测试模拟器只开放给潘凤、马超本人令牌调用，请用自己的 /api/env/<panfeng|machao>/emulator 入口"})
		return
	}
	// 上传 APK 到共用隔离收件箱：POST /api/env/<panfeng|machao>/emulator/upload（multipart file）
	if len(parts) == 3 && parts[2] == "upload" {
		if r.Method != "POST" {
			w.WriteHeader(405)
			writeJSON(w, map[string]any{"ok": false, "msg": "用POST上传"})
			return
		}
		r.Body = http.MaxBytesReader(w, r.Body, 256<<20)
		if err := r.ParseMultipartForm(32 << 20); err != nil {
			w.WriteHeader(400)
			writeJSON(w, map[string]any{"ok": false, "msg": "上传解析失败（上限256MB）：" + err.Error()})
			return
		}
		defer r.MultipartForm.RemoveAll()
		f, h, err := r.FormFile("file")
		if err != nil {
			w.WriteHeader(400)
			writeJSON(w, map[string]any{"ok": false, "msg": "缺少 file 字段"})
			return
		}
		defer f.Close()
		name, ok := emulatorSafeAPKName(filepath.Base(h.Filename))
		if !ok {
			w.WriteHeader(400)
			writeJSON(w, map[string]any{"ok": false, "msg": "只接受 .apk 文件"})
			return
		}
		emulatorMu.Lock()
		defer emulatorMu.Unlock()
		os.MkdirAll(emulatorInboxDir(), 0755)
		dst := filepath.Join(emulatorInboxDir(), name)
		tmp := dst + ".tmp"
		out, err := os.Create(tmp)
		if err != nil {
			w.WriteHeader(500)
			writeJSON(w, map[string]any{"ok": false, "msg": err.Error()})
			return
		}
		n, copyErr := io.Copy(out, f)
		closeErr := out.Close()
		if copyErr != nil || closeErr != nil {
			os.Remove(tmp)
			w.WriteHeader(500)
			writeJSON(w, map[string]any{"ok": false, "msg": fmt.Sprint(copyErr, closeErr)})
			return
		}
		if err := os.Rename(tmp, dst); err != nil {
			os.Remove(tmp)
			w.WriteHeader(500)
			writeJSON(w, map[string]any{"ok": false, "msg": err.Error()})
			return
		}
		envLogInvoke(envBySlug(parts[0]), strOf(me, "name"), "emulator_upload:"+name)
		writeJSON(w, map[string]any{"ok": true, "file": name, "size": n,
			"next": "POST /api/env/" + parts[0] + "/emulator {\"action\":\"install\",\"file\":\"" + name + "\"}"})
		return
	}
	if len(parts) != 2 {
		w.WriteHeader(404)
		writeJSON(w, map[string]any{"ok": false, "msg": "未知模拟器接口"})
		return
	}
	var req emulatorRequest
	if r.Method == "GET" {
		req.Action = "status"
	} else if r.Method == "POST" {
		if json.Unmarshal(body, &req) != nil || req.Action == "" {
			w.WriteHeader(400)
			writeJSON(w, map[string]any{"ok": false, "msg": "请求须为 JSON 且带 action"})
			return
		}
	} else {
		w.WriteHeader(405)
		writeJSON(w, map[string]any{"ok": false, "msg": "用GET看状态或POST调用"})
		return
	}
	// 卸载是破坏性操作：通用测试令牌不给卸载权，只允许潘凤/马超本人令牌或老板 admin。
	if req.Action == "uninstall" && isTestTokenMember(me) {
		w.WriteHeader(403)
		writeJSON(w, map[string]any{"ok": false, "msg": "通用测试令牌无卸载权限，请用潘凤/马超本人令牌或老板令牌"})
		return
	}
	// 写操作串行，避免同时 start/install 互相干扰；status 不阻塞太久也走同一把锁保一致。
	emulatorMu.Lock()
	result, code, err := emulatorDo(req, strOf(me, "name"))
	emulatorMu.Unlock()
	envLogInvoke(envBySlug(parts[0]), strOf(me, "name"), "emulator_"+req.Action)
	if err != nil {
		if code == 200 {
			code = 500
		}
		w.WriteHeader(code)
		writeJSON(w, map[string]any{"ok": false, "action": req.Action, "msg": err.Error(), "result": result})
		return
	}
	writeJSON(w, map[string]any{"ok": true, "action": req.Action, "result": result})
}
