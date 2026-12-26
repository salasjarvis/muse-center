package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

// 在线更新（与手机端 shared-update 同一口径，电脑版实现）：
// 双清单都查、取 version_code 最高者——电脑服务器清单可能滞后，
// 不能先到先得挡住兜底清单的新版；两份都带防缓存参数与请求头。
// 一键更新：下载 → 校验大小+SHA256 → 改名旧 exe → 新 exe 就位 →
// 启动新版并退出旧版；任一步失败明示原因，替换失败自动回滚旧版。
const (
	updateAppID    = "muse-center-pc"
	updateAppName  = "Muse中心电脑版"
	versionCode    = 10302 // 1.3.2：主*10000+次*100+修订，只升不降
	fallbackUpdate = "https://你的下载直链.example.com/download/updates-muse-center-pc.json"
)

type updateEntry struct {
	AppID       string `json:"app_id"`
	AppName     string `json:"app_name"`
	VersionName string `json:"version_name"`
	VersionCode int64  `json:"version_code"`
	URL         string `json:"url"`
	Size        int64  `json:"size"`
	SHA256      string `json:"sha256"`
	Notes       string `json:"notes"`
	Force       bool   `json:"force"`
	MinCode     int64  `json:"min_code"`
	Source      string `json:"source,omitempty"` // 电脑服务器 / 兜底直链（本机标注，不来自清单）
}

type manifestResult struct {
	Name        string `json:"name"`
	OK          bool   `json:"ok"`
	VersionCode int64  `json:"version_code,omitempty"`
	VersionName string `json:"version_name,omitempty"`
	Error       string `json:"error,omitempty"`
}

type manifestSource struct {
	name string // 电脑服务器 / 兜底直链
	url  string
	base string // 解析清单里 /download/ 相对地址用
	auth bool   // 只给电脑服务器带老板令牌，兜底直链不带
}

// 清单分组：组内是同一清单的备选地址（本机回环→Funnel），组间双清单都查。
var updateManifestGroups = func() [][]manifestSource {
	pc := []manifestSource{}
	base := discoverServerBase()
	pc = append(pc, manifestSource{
		name: "电脑服务器", base: base, auth: true,
		url: base + "/api/updates?app=" + updateAppID,
	})
	if base != funnelBase {
		pc = append(pc, manifestSource{
			name: "电脑服务器", base: funnelBase, auth: true,
			url: funnelBase + "/api/updates?app=" + updateAppID,
		})
	}
	return [][]manifestSource{pc, {{
		name: "兜底直链", base: "https://你的下载直链.example.com",
		url: fallbackUpdate,
	}}}
}

var (
	updMu         sync.Mutex
	updChecking   bool
	updApplying   bool
	updPhase      = "idle" // idle/checking/latest/available/downloading/verifying/swapping/restarting/error
	updMessage    string
	updError      string
	updLatest     *updateEntry
	updManifests  []manifestResult
	updDone       int64
	updTotal      int64
	updLastCheck  time.Time
	updSnoozeCode int64
	updSnoozeTill int64 // unix 秒
)

func updateStatePath() string { return filepath.Join(dir, "update-state.json") }

func loadUpdateState() {
	if dir == "" {
		return
	}
	b, err := os.ReadFile(updateStatePath())
	if err != nil {
		return
	}
	var s struct {
		SnoozeCode int64 `json:"snooze_code"`
		SnoozeTill int64 `json:"snooze_until"`
	}
	if json.Unmarshal(b, &s) == nil {
		updMu.Lock()
		updSnoozeCode, updSnoozeTill = s.SnoozeCode, s.SnoozeTill
		updMu.Unlock()
	}
}

func saveUpdateState() {
	if dir == "" {
		return
	}
	updMu.Lock()
	b, _ := json.Marshal(map[string]int64{
		"snooze_code": updSnoozeCode, "snooze_until": updSnoozeTill})
	updMu.Unlock()
	_ = os.WriteFile(updateStatePath(), b, 0600)
}

// 纯逻辑（与 shared-update/UpdateLogic.java 同口径）
func updHasUpdate(current, latest int64) bool { return current > 0 && latest > current }
func updIsForce(force bool, current, minCode int64) bool {
	return force || (minCode > 0 && current < minCode)
}
func updSnoozed(latest, snoozeCode, snoozeTill, now int64) bool {
	return latest == snoozeCode && now < snoozeTill
}
func updURLok(u string) bool {
	u = strings.TrimSpace(u)
	if strings.Contains(u, "..") {
		return false
	}
	if strings.HasPrefix(u, "https://") || strings.HasPrefix(u, "/download/") {
		return true
	}
	// 本机回环 http 允许（电脑服务器本机清单的 /download/ 解析后即此形态；
	// 完整性由大小+SHA256 校验兜底），公网 http 不允许。
	if strings.HasPrefix(u, "http://") {
		if parsed, err := url.Parse(u); err == nil {
			return isLoopbackHost(parsed.Host)
		}
	}
	return false
}
func updSHAok(expected, actual string) bool {
	e := strings.ToLower(strings.TrimSpace(expected))
	a := strings.ToLower(strings.TrimSpace(actual))
	if len(e) != 64 {
		return false
	}
	if _, err := hex.DecodeString(e); err != nil {
		return false
	}
	return e == a
}
func updFormatSize(n int64) string {
	switch {
	case n < 0:
		return "未知大小"
	case n < 1024:
		return fmt.Sprintf("%d B", n)
	case n < 1024*1024:
		return fmt.Sprintf("%.1f KB", float64(n)/1024)
	default:
		return fmt.Sprintf("%.2f MB", float64(n)/1048576)
	}
}

func parseManifest(body []byte, src manifestSource) (*updateEntry, error) {
	var wrap struct {
		Update *updateEntry `json:"update"`
	}
	_ = json.Unmarshal(body, &wrap)
	e := wrap.Update
	if e == nil {
		var bare updateEntry
		if err := json.Unmarshal(body, &bare); err != nil {
			return nil, fmt.Errorf("清单解析失败")
		}
		e = &bare
	}
	if e.AppID != "" && e.AppID != updateAppID {
		return nil, fmt.Errorf("清单 app_id 不符（%s）", e.AppID)
	}
	if e.VersionCode <= 0 {
		return nil, fmt.Errorf("清单为空或 version_code 非法")
	}
	if !updURLok(e.URL) {
		return nil, fmt.Errorf("清单下载地址不合法")
	}
	if e.Size <= 0 {
		return nil, fmt.Errorf("清单缺少文件大小")
	}
	if !updSHAok(e.SHA256, e.SHA256) {
		return nil, fmt.Errorf("清单 SHA256 非法")
	}
	if strings.HasPrefix(e.URL, "/download/") {
		e.URL = strings.TrimSuffix(src.base, "/") + e.URL
	}
	e.Source = src.name
	return e, nil
}

func fetchManifest(src manifestSource) (*updateEntry, error) {
	// 防缓存：每次带时间戳参数 + no-cache 头，中间缓存不能挡住新版。
	u := src.url
	sep := "?"
	if strings.Contains(u, "?") {
		sep = "&"
	}
	u += sep + "t=" + strconv.FormatInt(time.Now().UnixNano(), 10)
	req, err := http.NewRequest(http.MethodGet, u, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Cache-Control", "no-cache")
	req.Header.Set("Pragma", "no-cache")
	req.Header.Set("User-Agent", "Mozilla/5.0 MuseCenterPC/"+version)
	if src.auth && token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := netClient(15 * time.Second).Do(req)
	if err != nil {
		return nil, fmt.Errorf("%s", netErrText(err))
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	return parseManifest(body, src)
}

// fetchBestUpdate 双清单都查（并行），取 version_code 最高；
// 同版时保留先到组（电脑服务器优先）。两份都失败才报错。
func fetchBestUpdate() (*updateEntry, []manifestResult, error) {
	groups := updateManifestGroups()
	type groupOut struct {
		entry *updateEntry
		res   manifestResult
	}
	outs := make([]groupOut, len(groups))
	var wg sync.WaitGroup
	for i, group := range groups {
		wg.Add(1)
		go func(i int, group []manifestSource) {
			defer wg.Done()
			var lastErr error
			for _, src := range group { // 组内备选地址依次试
				e, err := fetchManifest(src)
				if err == nil {
					outs[i] = groupOut{e, manifestResult{
						Name: src.name, OK: true,
						VersionCode: e.VersionCode, VersionName: e.VersionName}}
					return
				}
				lastErr = err
			}
			name := ""
			if len(group) > 0 {
				name = group[0].name
			}
			msg := "连不上"
			if lastErr != nil {
				msg = lastErr.Error()
			}
			outs[i] = groupOut{nil, manifestResult{Name: name, Error: msg}}
		}(i, group)
	}
	wg.Wait()
	var best *updateEntry
	results := make([]manifestResult, 0, len(outs))
	var errs []string
	for _, o := range outs {
		results = append(results, o.res)
		if o.entry == nil {
			errs = append(errs, o.res.Name+"："+o.res.Error)
			continue
		}
		if best == nil || o.entry.VersionCode > best.VersionCode {
			best = o.entry
		}
	}
	if best == nil {
		return nil, results, fmt.Errorf("双清单都查不到（%s）", strings.Join(errs, "；"))
	}
	return best, results, nil
}

func updatePayload() map[string]any {
	updMu.Lock()
	defer updMu.Unlock()
	has := updLatest != nil && updHasUpdate(versionCode, updLatest.VersionCode)
	force := has && updIsForce(updLatest.Force, versionCode, updLatest.MinCode)
	snoozed := has && !force &&
		updSnoozed(updLatest.VersionCode, updSnoozeCode, updSnoozeTill, time.Now().Unix())
	pct := -1
	if updTotal > 0 {
		pct = int(updDone * 100 / updTotal)
		if pct > 100 {
			pct = 100
		}
	}
	p := map[string]any{
		"ok": true, "appId": updateAppID, "appName": updateAppName,
		"currentVersion": version, "currentCode": versionCode,
		"checking": updChecking, "applying": updApplying, "phase": updPhase,
		"message": updMessage, "error": updError,
		"hasUpdate": has, "force": force, "snoozed": snoozed,
		"progressDone": updDone, "progressTotal": updTotal, "percent": pct,
		"manifests": updManifests, "updatedFrom": os.Getenv("MUSE_CENTER_UPDATED_FROM"),
	}
	if updLatest != nil {
		p["latest"] = updLatest
		p["latestSizeText"] = updFormatSize(updLatest.Size)
	}
	if !updLastCheck.IsZero() {
		p["lastCheckAt"] = updLastCheck.Format("15:04:05")
	}
	return p
}

func setUpdPhase(phase, msg, errText string) {
	updMu.Lock()
	updPhase, updMessage, updError = phase, msg, errText
	updMu.Unlock()
}

// checkForUpdate 查双清单并更新状态；manual 只影响界面是否明示结果，
// 检查本身启动/手动同一逻辑（都不受节流挡住，稍后只挡自动弹窗）。
func checkForUpdate() map[string]any {
	updMu.Lock()
	if updChecking || updApplying {
		updMu.Unlock()
		return updatePayload()
	}
	updChecking = true
	updPhase, updError = "checking", ""
	updMu.Unlock()

	best, results, err := fetchBestUpdate()

	updMu.Lock()
	updChecking = false
	updManifests = results
	updLastCheck = time.Now()
	if err != nil {
		updPhase, updError = "error", "检查更新失败："+err.Error()+"。可检查网络/代理后重试。"
		updMessage = ""
	} else {
		updLatest = best
		updError = ""
		if updHasUpdate(versionCode, best.VersionCode) {
			updPhase = "available"
			updMessage = fmt.Sprintf("有新版 v%s（当前 v%s，%s，来自%s清单）",
				best.VersionName, version, updFormatSize(best.Size), best.Source)
		} else {
			updPhase = "latest"
			updMessage = "已是最新版 v" + version
		}
	}
	updMu.Unlock()
	return updatePayload()
}

// startUpdateChecker 启动后自动检查一次，之后每小时查一次。
func startUpdateChecker() {
	go func() {
		time.Sleep(2 * time.Second)
		checkForUpdate()
		t := time.NewTicker(time.Hour)
		defer t.Stop()
		for range t.C {
			checkForUpdate()
		}
	}()
}

func downloadUpdate(e *updateEntry, partPath string, progress func(done, total int64)) error {
	req, err := http.NewRequest(http.MethodGet, e.URL, nil)
	if err != nil {
		return err
	}
	req.Header.Set("Cache-Control", "no-cache")
	req.Header.Set("Pragma", "no-cache")
	req.Header.Set("User-Agent", "Mozilla/5.0 MuseCenterPC/"+version)
	// 令牌只发给电脑服务器（Funnel/本机回环），直链不带。
	if u, err := url.Parse(e.URL); err == nil && token != "" &&
		(u.Host == "你的服务器地址.example.com" || isLoopbackHost(u.Host)) {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := netClient(10 * time.Minute).Do(req)
	if err != nil {
		return fmt.Errorf("下载失败：%s", netErrText(err))
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("下载失败：HTTP %d", resp.StatusCode)
	}
	f, err := os.Create(partPath)
	if err != nil {
		return fmt.Errorf("无法写入更新文件（%s）：%v。请确认软件所在目录可写，或把软件移到可写目录再更新", partPath, err)
	}
	h := sha256.New()
	var done int64
	buf := make([]byte, 65536)
	for {
		n, rerr := resp.Body.Read(buf)
		if n > 0 {
			if _, werr := f.Write(buf[:n]); werr != nil {
				f.Close()
				os.Remove(partPath)
				return fmt.Errorf("写入更新文件失败：%v", werr)
			}
			h.Write(buf[:n])
			done += int64(n)
			if done > e.Size+1024*1024 {
				f.Close()
				os.Remove(partPath)
				return fmt.Errorf("文件大小异常（已超过清单大小 %d），已停止并删除", e.Size)
			}
			if progress != nil {
				progress(done, e.Size)
			}
		}
		if rerr == io.EOF {
			break
		}
		if rerr != nil {
			f.Close()
			os.Remove(partPath)
			return fmt.Errorf("下载中断：%s，已删除残缺文件，可重试", netErrText(rerr))
		}
	}
	if err := f.Close(); err != nil {
		os.Remove(partPath)
		return fmt.Errorf("保存更新文件失败：%v", err)
	}
	if done != e.Size {
		os.Remove(partPath)
		return fmt.Errorf("大小校验不过（期望 %d 字节，实际 %d），已删除，可重新下载", e.Size, done)
	}
	actual := hex.EncodeToString(h.Sum(nil))
	if !updSHAok(e.SHA256, actual) {
		os.Remove(partPath)
		return fmt.Errorf("SHA256 校验不过，文件可能损坏或被篡改，已删除，可重新下载")
	}
	return nil
}

var osRename = os.Rename

// swapExe Windows 覆盖运行中 exe 的标准做法：运行中的 exe 可以改名，
// 不能直接覆盖。旧版改名为 .old（留作回滚），新版改到原名；
// 第二步失败立即把旧版改回来，旧版照常能用。
func swapExe(current, newPath string) (backup string, err error) {
	if st, err := os.Stat(newPath); err != nil || st.Size() == 0 {
		return "", fmt.Errorf("新版文件不存在或为空，未做任何替换")
	}
	backup = current + ".old"
	if _, err := os.Stat(backup); err == nil {
		if os.Remove(backup) != nil { // 旧备份删不掉就换个名字，不挡更新
			backup = fmt.Sprintf("%s.old-%s", current, time.Now().Format("20060102-150405"))
		}
	}
	if err := osRename(current, backup); err != nil {
		return "", fmt.Errorf("改名旧版失败（未替换，旧版仍可用）：%v。请确认软件目录可写、没有杀毒软件锁定", err)
	}
	if err := osRename(newPath, current); err != nil {
		if rerr := osRename(backup, current); rerr != nil {
			return backup, fmt.Errorf("替换失败且自动回滚也失败：%v / %v。请手动把「%s」改名回「%s」即可恢复旧版",
				err, rerr, backup, current)
		}
		return "", fmt.Errorf("替换新版失败，已自动回滚旧版（旧版仍可用）：%v", err)
	}
	return backup, nil
}

var exePathFunc = os.Executable // 变量形式便于自测注入临时 exe 路径

var launchNewExe = func(exe string) error {
	cmd := exec.Command(exe)
	cmd.Dir = filepath.Dir(exe)
	cmd.Env = append(os.Environ(), "MUSE_CENTER_UPDATED_FROM="+version)
	detachCmd(cmd)
	return cmd.Start()
}

var exitAfterUpdate = func() {
	go func() {
		time.Sleep(800 * time.Millisecond) // 给界面留出显示「正在重启」的时间
		os.Exit(0)
	}()
}

// applyUpdate 一键更新全流程（后台跑，界面轮询进度）。
func applyUpdate() map[string]any {
	updMu.Lock()
	if updApplying || updChecking {
		updMu.Unlock()
		return updatePayload()
	}
	latest := updLatest
	updMu.Unlock()
	if latest == nil || !updHasUpdate(versionCode, latest.VersionCode) {
		// 没查过或状态过期：先查一遍再决定
		p := checkForUpdate()
		updMu.Lock()
		latest = updLatest
		updMu.Unlock()
		if latest == nil || !updHasUpdate(versionCode, latest.VersionCode) {
			return p
		}
	}
	updMu.Lock()
	if updApplying {
		updMu.Unlock()
		return updatePayload()
	}
	updApplying = true
	updPhase, updError = "downloading", ""
	updDone, updTotal = 0, latest.Size
	updMessage = "正在下载新版 v" + latest.VersionName + "…"
	updMu.Unlock()

	go func(e *updateEntry) {
		fail := func(err error) {
			updMu.Lock()
			updApplying = false
			updPhase, updError = "error", err.Error()
			updMessage = ""
			updMu.Unlock()
		}
		exe, err := exePathFunc()
		if err != nil {
			fail(fmt.Errorf("找不到当前程序路径，未更新：%v", err))
			return
		}
		if resolved, err := filepath.EvalSymlinks(exe); err == nil {
			exe = resolved
		}
		exeDir := filepath.Dir(exe)
		part := exe + ".update.part"
		newPath := exe + ".update.new"
		// 先探目录可写，别下载完才发现替换不了
		probe := filepath.Join(exeDir, ".muse-center-update-probe")
		if f, err := os.Create(probe); err != nil {
			fail(fmt.Errorf("软件所在目录不可写（%s），无法在线更新。请把软件移到可写目录（如桌面/文档）再试，或手动下载新版覆盖", exeDir))
			return
		} else {
			f.Close()
			os.Remove(probe)
		}
		os.Remove(part)
		os.Remove(newPath)
		if err := downloadUpdate(e, part, func(done, total int64) {
			updMu.Lock()
			updDone, updTotal = done, total
			updMu.Unlock()
		}); err != nil {
			fail(err)
			return
		}
		setUpdPhase("verifying", "下载完成，大小与 SHA256 校验通过，正在替换…", "")
		if err := osRename(part, newPath); err != nil {
			os.Remove(part)
			fail(fmt.Errorf("保存新版文件失败（旧版未动）：%v", err))
			return
		}
		setUpdPhase("swapping", "正在替换为新版 v"+e.VersionName+"（旧版改名备份，可回滚）…", "")
		backup, err := swapExe(exe, newPath)
		if err != nil {
			os.Remove(newPath)
			fail(err)
			return
		}
		if err := launchNewExe(exe); err != nil {
			// 新版已就位但启动失败：把旧版换回来并明示
			failed := exe + ".failed"
			os.Remove(failed)
			if osRename(exe, failed) == nil && osRename(backup, exe) == nil {
				os.Remove(failed)
				fail(fmt.Errorf("新版启动失败，已自动回滚旧版 v%s（旧版仍可用）：%v", version, err))
			} else {
				fail(fmt.Errorf("新版启动失败：%v。新版文件在「%s」，旧版备份在「%s」，手动把备份改名回原名即可恢复", err, exe, backup))
			}
			return
		}
		updMu.Lock()
		updApplying = false
		updPhase = "restarting"
		updMessage = "已更新到 v" + e.VersionName + "，正在重启新版…（旧版备份：" + filepath.Base(backup) + "）"
		updMu.Unlock()
		exitAfterUpdate()
	}(latest)
	return updatePayload()
}

func updateHandler(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	action := strings.TrimPrefix(r.URL.Path, "/api/update/")
	switch action {
	case "status":
		_ = json.NewEncoder(w).Encode(updatePayload())
	case "check":
		if r.Method != http.MethodPost {
			fmt.Fprint(w, `{"ok":false,"msg":"请用 POST"}`)
			return
		}
		_ = json.NewEncoder(w).Encode(checkForUpdate())
	case "snooze":
		if r.Method != http.MethodPost {
			fmt.Fprint(w, `{"ok":false,"msg":"请用 POST"}`)
			return
		}
		updMu.Lock()
		if updLatest != nil {
			updSnoozeCode = updLatest.VersionCode
			updSnoozeTill = time.Now().Add(24 * time.Hour).Unix()
		}
		updMu.Unlock()
		saveUpdateState()
		_ = json.NewEncoder(w).Encode(updatePayload())
	case "apply":
		if r.Method != http.MethodPost {
			fmt.Fprint(w, `{"ok":false,"msg":"请用 POST"}`)
			return
		}
		_ = json.NewEncoder(w).Encode(applyUpdate())
	default:
		fmt.Fprint(w, `{"ok":false,"msg":"未知更新操作"}`)
	}
}
