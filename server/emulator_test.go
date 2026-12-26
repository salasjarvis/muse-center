package main

import (
	"bytes"
	"mime/multipart"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestPanfengEmulatorPermissionAndWhitelist(t *testing.T) {
	envTestSetup(t)
	t.Setenv("PANFENG_EMULATOR_DIR", t.TempDir())
	t.Setenv("PANFENG_LDPLAYER_DIR", t.TempDir())

	// 其他成员不能调用潘凤模拟器
	if w := envReq("POST", "/api/env/panfeng/emulator", "feng-tok", `{"action":"status"}`); w.Code != 403 {
		t.Fatalf("other member emulator should 403, got %d %s", w.Code, w.Body.String())
	}
	// 无令牌 401
	if w := envReq("POST", "/api/env/panfeng/emulator", "", `{"action":"status"}`); w.Code != 401 {
		t.Fatalf("no token emulator should 401, got %d", w.Code)
	}
	// 潘凤本人可看状态（未安装也应明示，不假装在线）
	w := envReq("POST", "/api/env/panfeng/emulator", "pan-tok", `{"action":"status"}`)
	if w.Code != 200 || !strings.Contains(w.Body.String(), "验机测试") || !strings.Contains(w.Body.String(), `"installed":false`) {
		t.Fatalf("panfeng status: %d %s", w.Code, w.Body.String())
	}
	// 马超本人令牌走自己的入口可看同一实例状态
	w = envReq("POST", "/api/env/machao/emulator", "ma-tok", `{"action":"status"}`)
	if w.Code != 200 || !strings.Contains(w.Body.String(), "潘凤、马超共用") {
		t.Fatalf("machao status: %d %s", w.Code, w.Body.String())
	}
	// 马超不能借潘凤入口，潘凤也不能借马超入口
	if w := envReq("POST", "/api/env/panfeng/emulator", "ma-tok", `{"action":"status"}`); w.Code != 403 {
		t.Fatalf("machao via panfeng slug should 403, got %d", w.Code)
	}
	if w := envReq("POST", "/api/env/machao/emulator", "pan-tok", `{"action":"status"}`); w.Code != 403 {
		t.Fatalf("panfeng via machao slug should 403, got %d", w.Code)
	}
	// 老板可看
	if w := envReq("GET", "/api/env/panfeng/emulator", "boss-tok", ""); w.Code != 200 {
		t.Fatalf("admin status: %d %s", w.Code, w.Body.String())
	}
	// 白名单外动作拒绝（不开放任意 shell）
	if w := envReq("POST", "/api/env/panfeng/emulator", "pan-tok", `{"action":"shell","text":"whoami"}`); w.Code != 400 {
		t.Fatalf("shell action should 400, got %d %s", w.Code, w.Body.String())
	}
	// install 路径穿越拒绝
	if w := envReq("POST", "/api/env/panfeng/emulator", "pan-tok", `{"action":"install","file":"../evil.apk"}`); w.Code != 400 {
		t.Fatalf("path traversal should 400, got %d %s", w.Code, w.Body.String())
	}
	// 包名校验
	if w := envReq("POST", "/api/env/panfeng/emulator", "pan-tok", `{"action":"launch","package":"a;rm"}`); w.Code != 400 {
		t.Fatalf("bad package should 400, got %d %s", w.Code, w.Body.String())
	}
	// 输入文本校验
	if w := envReq("POST", "/api/env/panfeng/emulator", "pan-tok", `{"action":"text","text":"a;rm -rf"}`); w.Code != 400 {
		t.Fatalf("bad text should 400, got %d %s", w.Code, w.Body.String())
	}
}

func TestPanfengEmulatorUploadAPKOnly(t *testing.T) {
	envTestSetup(t)
	dir := t.TempDir()
	t.Setenv("PANFENG_EMULATOR_DIR", dir)
	t.Setenv("PANFENG_LDPLAYER_DIR", t.TempDir())

	uploadPath := func(token, filename, path string) *httptest.ResponseRecorder {
		var buf bytes.Buffer
		mw := multipart.NewWriter(&buf)
		fw, _ := mw.CreateFormFile("file", filename)
		fw.Write([]byte("fake-apk"))
		mw.Close()
		r := httptest.NewRequest("POST", path, &buf)
		r.Header.Set("Authorization", "Bearer "+token)
		r.Header.Set("Content-Type", mw.FormDataContentType())
		w := httptest.NewRecorder()
		handleEnv(w, r, path, nil)
		return w
	}
	upload := func(token, filename string) *httptest.ResponseRecorder {
		return uploadPath(token, filename, "/api/env/panfeng/emulator/upload")
	}

	if w := upload("feng-tok", "app.apk"); w.Code != 403 {
		t.Fatalf("other upload should 403, got %d %s", w.Code, w.Body.String())
	}
	if w := upload("pan-tok", "app.txt"); w.Code != 400 {
		t.Fatalf("non-apk should 400, got %d %s", w.Code, w.Body.String())
	}
	w := upload("pan-tok", "app.apk")
	if w.Code != 200 {
		t.Fatalf("panfeng upload apk: %d %s", w.Code, w.Body.String())
	}
	if _, err := os.Stat(filepath.Join(dir, "inbox", "app.apk")); err != nil {
		t.Fatalf("uploaded apk not in isolated inbox: %v", err)
	}
	// 马超上传进同一共用收件箱，next 指向马超自己的入口
	w = uploadPath("ma-tok", "ma.apk", "/api/env/machao/emulator/upload")
	if w.Code != 200 || !strings.Contains(w.Body.String(), "/api/env/machao/emulator") {
		t.Fatalf("machao upload apk: %d %s", w.Code, w.Body.String())
	}
	if _, err := os.Stat(filepath.Join(dir, "inbox", "ma.apk")); err != nil {
		t.Fatalf("machao uploaded apk not in shared inbox: %v", err)
	}
}

func TestEmulatorOutputFailureNotMisreportedOK(t *testing.T) {
	cases := []string{
		"Failure [INSTALL_FAILED_OLDER_SDK: Failed parse during installPackageLI: /data/app/x.apk (at Binary XML file line #7): Requires newer sdk version #30 (current version is #28)]",
		"Error: Activity not started, unable to resolve Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] pkg=com.example.x }",
		"Error type 3\nError: Activity class {com.example.x/com.example.x.Main} does not exist.",
	}
	for _, c := range cases {
		if emulatorOutputFailure(c) == "" {
			t.Fatalf("should detect failure: %q", c)
		}
	}
	if emulatorOutputFailure("Success\nStarting: Intent { act=android.intent.action.MAIN }") != "" {
		t.Fatal("success output must not be failure")
	}
	if !emulatorValidPNG([]byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 1, 2}) {
		t.Fatal("valid png rejected")
	}
	if emulatorValidPNG([]byte("not a png at all")) {
		t.Fatal("invalid png accepted")
	}
}

func TestEmulatorUninstallAllowlist(t *testing.T) {
	if !emulatorUninstallAllowed("com.musecenter.phonecontrol") {
		t.Fatal("phonecontrol should be in uninstall allowlist")
	}
	for _, pkg := range []string{"com.musecenter.unknown", "com.android.settings", "a;rm", "com.musecenter.*"} {
		if emulatorUninstallAllowed(pkg) {
			t.Fatalf("package %q must not be uninstallable", pkg)
		}
	}
	envTestSetup(t)
	t.Setenv("PANFENG_EMULATOR_DIR", t.TempDir())
	t.Setenv("PANFENG_LDPLAYER_DIR", t.TempDir())
	// 非白名单包名 400（在查模拟器在线之前拦截）
	if w := envReq("POST", "/api/env/machao/emulator", "ma-tok", `{"action":"uninstall","package":"com.android.settings"}`); w.Code != 400 {
		t.Fatalf("non-allowlist uninstall should 400, got %d %s", w.Code, w.Body.String())
	}
	// 其他成员无权卸载
	if w := envReq("POST", "/api/env/machao/emulator", "feng-tok", `{"action":"uninstall","package":"com.musecenter.phonecontrol"}`); w.Code != 403 {
		t.Fatalf("other member uninstall should 403, got %d", w.Code)
	}
}
