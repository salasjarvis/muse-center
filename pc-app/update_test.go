package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func manifestJSON(code int64, ver, url string, size int64, sha string) string {
	b, _ := json.Marshal(map[string]any{"ok": true, "app_id": updateAppID, "update": map[string]any{
		"app_id": updateAppID, "app_name": updateAppName, "version_name": ver,
		"version_code": code, "url": url, "size": size, "sha256": sha,
		"notes": "测试更新内容", "force": false, "min_code": 0}})
	return string(b)
}

var testSHA = strings.Repeat("a", 64)

// 双清单都查取最高：电脑清单滞后（旧版）时不能挡住兜底新版，反之亦然；
// 防缓存参数必带；令牌只发电脑清单不发兜底。
func TestFetchBestUpdatePicksHigher(t *testing.T) {
	var pcBust, fbBust, pcAuth, fbAuth atomic.Value
	mk := func(code int64, ver string, bust, auth *atomic.Value) *httptest.Server {
		return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			bust.Store(r.URL.Query().Get("t"))
			auth.Store(r.Header.Get("Authorization"))
			if r.Header.Get("Cache-Control") != "no-cache" {
				t.Errorf("missing no-cache header")
			}
			fmt.Fprint(w, manifestJSON(code, ver, "https://example.com/x.exe", 123, testSHA))
		}))
	}
	oldToken := token
	token = "test-token"
	defer func() { token = oldToken }()
	oldGroups := updateManifestGroups
	defer func() { updateManifestGroups = oldGroups }()

	cases := []struct {
		pcCode, fbCode int64
		wantCode       int64
		wantSource     string
	}{
		{10301, 10303, 10303, "兜底直链"}, // 电脑清单滞后
		{10304, 10302, 10304, "电脑服务器"},
		{10305, 10305, 10305, "电脑服务器"}, // 同版取电脑清单
	}
	for _, c := range cases {
		pc := mk(c.pcCode, "x", &pcBust, &pcAuth)
		fb := mk(c.fbCode, "y", &fbBust, &fbAuth)
		updateManifestGroups = func() [][]manifestSource {
			return [][]manifestSource{
				{{name: "电脑服务器", url: pc.URL + "/api/updates?app=" + updateAppID, base: pc.URL, auth: true}},
				{{name: "兜底直链", url: fb.URL + "/download/updates-" + updateAppID + ".json", base: fb.URL}},
			}
		}
		best, results, err := fetchBestUpdate()
		pc.Close()
		fb.Close()
		if err != nil {
			t.Fatalf("pc=%d fb=%d: %v", c.pcCode, c.fbCode, err)
		}
		if best.VersionCode != c.wantCode || best.Source != c.wantSource {
			t.Fatalf("pc=%d fb=%d: best=%d/%s want %d/%s",
				c.pcCode, c.fbCode, best.VersionCode, best.Source, c.wantCode, c.wantSource)
		}
		if len(results) != 2 || !results[0].OK || !results[1].OK {
			t.Fatalf("both manifests must be queried: %+v", results)
		}
		if pcBust.Load() == "" || fbBust.Load() == "" {
			t.Fatalf("cache-bust param missing pc=%v fb=%v", pcBust.Load(), fbBust.Load())
		}
		if pcAuth.Load() != "Bearer test-token" {
			t.Fatalf("pc manifest auth=%v", pcAuth.Load())
		}
		if fbAuth.Load() != "" {
			t.Fatalf("fallback must not receive token, got %v", fbAuth.Load())
		}
	}
}

// 一份清单挂了用另一份；两份都挂明示双份原因。
func TestFetchBestUpdateOneDown(t *testing.T) {
	oldGroups := updateManifestGroups
	defer func() { updateManifestGroups = oldGroups }()
	down := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(500)
	}))
	defer down.Close()
	up := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, manifestJSON(10309, "1.3.9", "https://example.com/x.exe", 1, testSHA))
	}))
	defer up.Close()
	updateManifestGroups = func() [][]manifestSource {
		return [][]manifestSource{
			{{name: "电脑服务器", url: down.URL, base: down.URL, auth: true}},
			{{name: "兜底直链", url: up.URL, base: up.URL}},
		}
	}
	best, results, err := fetchBestUpdate()
	if err != nil || best.VersionCode != 10309 || results[0].OK || !results[1].OK {
		t.Fatalf("best=%+v results=%+v err=%v", best, results, err)
	}
	updateManifestGroups = func() [][]manifestSource {
		return [][]manifestSource{
			{{name: "电脑服务器", url: down.URL, base: down.URL, auth: true}},
			{{name: "兜底直链", url: down.URL, base: down.URL}},
		}
	}
	if _, _, err := fetchBestUpdate(); err == nil ||
		!strings.Contains(err.Error(), "电脑服务器") || !strings.Contains(err.Error(), "兜底直链") {
		t.Fatalf("both down must name both sources, err=%v", err)
	}
}

func TestUpdateLogic(t *testing.T) {
	if version != "1.3.2" || versionCode != 10302 {
		t.Fatalf("version=%s code=%d", version, versionCode)
	}
	if !updHasUpdate(10301, 10302) || updHasUpdate(10302, 10302) || updHasUpdate(10302, 10301) {
		t.Fatal("hasUpdate logic wrong: any older version must upgrade, same/lower must not")
	}
	if !updIsForce(true, 10302, 0) || !updIsForce(false, 10301, 10302) || updIsForce(false, 10302, 10302) {
		t.Fatal("force logic wrong")
	}
	if !updSnoozed(10303, 10303, 200, 100) || updSnoozed(10304, 10303, 200, 100) || updSnoozed(10303, 10303, 200, 200) {
		t.Fatal("snooze logic wrong")
	}
	if !updURLok("https://x/y.exe") || !updURLok("/download/y.exe") ||
		updURLok("http://x/y.exe") || !updURLok("http://127.0.0.1:18767/download/y.exe") || updURLok("https://x/../y") || updURLok("") {
		t.Fatal("url logic wrong")
	}
	if !updSHAok(testSHA, strings.ToUpper(testSHA)) || updSHAok("abc", "abc") || updSHAok(testSHA, strings.Repeat("b", 64)) {
		t.Fatal("sha logic wrong")
	}
	// 清单校验：app 不符/相对地址解析/坏哈希
	src := manifestSource{name: "电脑服务器", base: "https://pc.example"}
	if _, err := parseManifest([]byte(manifestJSON(1, "x", "/download/a.exe", 1, testSHA)), src); err != nil {
		t.Fatal(err)
	}
	e, _ := parseManifest([]byte(manifestJSON(1, "x", "/download/a.exe", 1, testSHA)), src)
	if e.URL != "https://pc.example/download/a.exe" {
		t.Fatalf("relative url resolved to %q", e.URL)
	}
	bad := strings.Replace(manifestJSON(1, "x", "https://e/a.exe", 1, testSHA), updateAppID, "other-app", -1)
	if _, err := parseManifest([]byte(bad), src); err == nil {
		t.Fatal("app_id mismatch must be rejected")
	}
	if _, err := parseManifest([]byte(manifestJSON(1, "x", "https://e/a.exe", 1, "zz")), src); err == nil {
		t.Fatal("bad sha must be rejected")
	}
	if _, err := parseManifest([]byte(`{"ok":true,"update":null}`), src); err == nil {
		t.Fatal("empty manifest must be rejected")
	}
}

// 下载校验：正常通过；哈希/大小不对删除残件并明示。
func TestDownloadVerify(t *testing.T) {
	payload := []byte("fake-exe-content-for-update-test")
	sum := sha256.Sum256(payload)
	sha := hex.EncodeToString(sum[:])
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write(payload)
	}))
	defer srv.Close()
	dir := t.TempDir()
	part := filepath.Join(dir, "x.part")

	e := &updateEntry{URL: srv.URL + "/x.exe", Size: int64(len(payload)), SHA256: sha}
	var lastDone int64
	if err := downloadUpdate(e, part, func(done, total int64) { lastDone = done }); err != nil {
		t.Fatal(err)
	}
	if lastDone != int64(len(payload)) {
		t.Fatalf("progress done=%d", lastDone)
	}
	if b, _ := os.ReadFile(part); string(b) != string(payload) {
		t.Fatal("downloaded content mismatch")
	}
	e2 := &updateEntry{URL: srv.URL + "/x.exe", Size: int64(len(payload)), SHA256: testSHA}
	if err := downloadUpdate(e2, part, nil); err == nil || !strings.Contains(err.Error(), "SHA256") {
		t.Fatalf("sha mismatch err=%v", err)
	}
	if _, err := os.Stat(part); !os.IsNotExist(err) {
		t.Fatal("sha mismatch must delete file")
	}
	e3 := &updateEntry{URL: srv.URL + "/x.exe", Size: int64(len(payload)) + 5, SHA256: sha}
	if err := downloadUpdate(e3, part, nil); err == nil || !strings.Contains(err.Error(), "大小校验") {
		t.Fatalf("size mismatch err=%v", err)
	}
	if _, err := os.Stat(part); !os.IsNotExist(err) {
		t.Fatal("size mismatch must delete file")
	}
}

// 替换：旧版改名备份、新版就位；第二步失败自动回滚旧版。
func TestSwapExeAndRollback(t *testing.T) {
	dir := t.TempDir()
	cur := filepath.Join(dir, "Muse中心电脑版.exe")
	newP := filepath.Join(dir, "Muse中心电脑版.exe.update.new")
	os.WriteFile(cur, []byte("old"), 0755)
	os.WriteFile(newP, []byte("new"), 0755)
	backup, err := swapExe(cur, newP)
	if err != nil {
		t.Fatal(err)
	}
	if b, _ := os.ReadFile(cur); string(b) != "new" {
		t.Fatalf("current=%q want new", b)
	}
	if b, _ := os.ReadFile(backup); string(b) != "old" {
		t.Fatalf("backup=%q want old", b)
	}
	// 回滚：注入第二次改名失败
	os.WriteFile(newP, []byte("newer"), 0755)
	calls := 0
	oldRename := osRename
	osRename = func(a, b string) error {
		calls++
		if calls == 2 {
			return fmt.Errorf("injected rename failure")
		}
		return oldRename(a, b)
	}
	defer func() { osRename = oldRename }()
	if _, err := swapExe(cur, newP); err == nil || !strings.Contains(err.Error(), "回滚") {
		t.Fatalf("rollback err=%v", err)
	}
	if b, _ := os.ReadFile(cur); string(b) != "new" {
		t.Fatalf("after rollback current=%q want previous new", b)
	}
	// 新版缺失：不动旧版
	if _, err := swapExe(cur, filepath.Join(dir, "missing.exe")); err == nil {
		t.Fatal("missing new file must fail")
	}
	if b, _ := os.ReadFile(cur); string(b) != "new" {
		t.Fatal("missing new file must not touch current")
	}
}

// 界面静态审计：版本号一致、手动入口/弹窗/进度都在。
func TestUpdateUIWired(t *testing.T) {
	for _, want := range []string{
		"const VERSION='1.3.2'", "检查更新", "updCheckManual", "updApply",
		"updOverlay", "当前 v", "更新内容", "立即更新", "稍后",
		"/api/update/", "updBadge", "SHA256",
	} {
		if !strings.Contains(uiHTML, want) {
			t.Fatalf("ui.html missing %q", want)
		}
	}
	if strings.Contains(uiHTML, "1.3.1") {
		t.Fatal("ui.html still mentions old version 1.3.1")
	}
}

// 端到端模拟一键更新：双清单（电脑滞后+兜底新版）→下载校验→改名替换→启动新版；
// 以及新版启动失败自动回滚。全部在临时目录，不动真实程序。
func TestApplyUpdateEndToEndAndLaunchRollback(t *testing.T) {
	payload := []byte("new-exe-payload-v1.3.3")
	sum := sha256.Sum256(payload)
	sha := hex.EncodeToString(sum[:])
	mux := http.NewServeMux()
	var srv *httptest.Server
	mux.HandleFunc("/pc", func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, manifestJSON(versionCode, version, srv.URL+"/x.exe", int64(len(payload)), sha))
	})
	mux.HandleFunc("/fb", func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, manifestJSON(versionCode+1, "1.3.3", srv.URL+"/x.exe", int64(len(payload)), sha))
	})
	mux.HandleFunc("/x.exe", func(w http.ResponseWriter, r *http.Request) { w.Write(payload) })
	srv = httptest.NewServer(mux)
	defer srv.Close()

	oldGroups, oldExe, oldLaunch, oldExit := updateManifestGroups, exePathFunc, launchNewExe, exitAfterUpdate
	oldDir := dir
	defer func() {
		updateManifestGroups, exePathFunc, launchNewExe, exitAfterUpdate, dir =
			oldGroups, oldExe, oldLaunch, oldExit, oldDir
		updMu.Lock()
		updLatest, updPhase, updError = nil, "idle", ""
		updMu.Unlock()
	}()
	updateManifestGroups = func() [][]manifestSource {
		return [][]manifestSource{
			{{name: "电脑服务器", url: srv.URL + "/pc", base: srv.URL, auth: true}},
			{{name: "兜底直链", url: srv.URL + "/fb", base: srv.URL}},
		}
	}
	tmp := t.TempDir()
	dir = tmp
	cur := filepath.Join(tmp, "Muse中心电脑版.exe")
	os.WriteFile(cur, []byte("old-exe"), 0755)
	exePathFunc = func() (string, error) { return cur, nil }
	launched := ""
	launchNewExe = func(exe string) error { launched = exe; return nil }
	exited := false
	exitAfterUpdate = func() { exited = true }

	waitPhase := func(want string) map[string]any {
		for i := 0; i < 100; i++ {
			p := updatePayload()
			if p["phase"] == want {
				return p
			}
			if p["phase"] == "error" && want != "error" {
				t.Fatalf("phase=error: %v", p["error"])
			}
			time.Sleep(20 * time.Millisecond)
		}
		t.Fatalf("phase never became %s, now %v", want, updatePayload()["phase"])
		return nil
	}
	updMu.Lock()
	updLatest = nil
	updMu.Unlock()
	applyUpdate() // 没查过：内部先查双清单再更新
	p := waitPhase("restarting")
	if b, _ := os.ReadFile(cur); string(b) != string(payload) {
		t.Fatalf("exe after update=%q", b)
	}
	if b, _ := os.ReadFile(cur + ".old"); string(b) != "old-exe" {
		t.Fatalf("backup=%q", b)
	}
	if launched != cur || !exited {
		t.Fatalf("launched=%q exited=%v", launched, exited)
	}
	if !strings.Contains(fmt.Sprint(p["message"]), "1.3.3") {
		t.Fatalf("message=%v", p["message"])
	}

	// 新版启动失败：自动回滚到更新前版本并明示
	launchNewExe = func(exe string) error { return fmt.Errorf("injected launch failure") }
	exited = false
	applyUpdate()
	p = waitPhase("error")
	if b, _ := os.ReadFile(cur); string(b) != string(payload) {
		t.Fatalf("after launch-failure rollback exe=%q want previous version", b)
	}
	if exited {
		t.Fatal("must not exit when launch failed and rolled back")
	}
	if !strings.Contains(fmt.Sprint(p["error"]), "回滚") {
		t.Fatalf("error must mention rollback: %v", p["error"])
	}
}
