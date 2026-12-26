package main

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode/utf16"
)

var pcMu sync.Mutex
var authorized = map[string]bool{}

type pcLogEntry struct {
	Time   string `json:"time"`
	Member string `json:"member"`
	Op     string `json:"op"`
	Detail string `json:"detail"`
	Result string `json:"result"`
}

func pcLogPath() string { return filepath.Join(dir, "pc-control-log.jsonl") }
func shotPath() string  { return filepath.Join(os.TempDir(), "muse-center-shot.png") }

func writePCLog(member, op, detail, result string) {
	pcMu.Lock()
	defer pcMu.Unlock()
	e := pcLogEntry{time.Now().Format("2006-01-02 15:04:05"), member, op, detail, result}
	b, _ := json.Marshal(e)
	f, err := os.OpenFile(pcLogPath(), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0600)
	if err == nil {
		f.Write(append(b, '\n'))
		f.Close()
	}
}
func readPCLog() []pcLogEntry {
	b, err := os.ReadFile(pcLogPath())
	if err != nil {
		return []pcLogEntry{}
	}
	var out []pcLogEntry
	for _, line := range strings.Split(strings.TrimSpace(string(b)), "\n") {
		var e pcLogEntry
		if json.Unmarshal([]byte(line), &e) == nil {
			out = append(out, e)
		}
	}
	if len(out) > 100 {
		out = out[len(out)-100:]
	}
	// newest first
	for i, j := 0, len(out)-1; i < j; i, j = i+1, j-1 {
		out[i], out[j] = out[j], out[i]
	}
	if out == nil {
		out = []pcLogEntry{}
	}
	return out
}

func psEncoded(script string) string {
	u := utf16.Encode([]rune(script))
	buf := make([]byte, len(u)*2)
	for i, v := range u {
		buf[i*2] = byte(v)
		buf[i*2+1] = byte(v >> 8)
	}
	return base64.StdEncoding.EncodeToString(buf)
}
func runPS(script string, env []string, timeout time.Duration) (string, error) {
	if runtime.GOOS != "windows" {
		return "", fmt.Errorf("此功能只在 Windows 电脑版可用")
	}
	cmd := exec.Command("powershell", "-NoProfile", "-EncodedCommand", psEncoded(script))
	cmd.Env = append(os.Environ(), env...)
	hideWindow(cmd)
	done := make(chan error, 1)
	var out []byte
	go func() { var err error; out, err = cmd.Output(); done <- err }()
	select {
	case err := <-done:
		return strings.TrimSpace(string(out)), err
	case <-time.After(timeout):
		if cmd.Process != nil {
			cmd.Process.Kill()
		}
		return "", fmt.Errorf("超时")
	}
}

func findTool(cands []string) string {
	for _, c := range cands {
		if _, err := os.Stat(c); err == nil {
			return c
		}
	}
	return ""
}

func pcHandler(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	enc := json.NewEncoder(w)
	if r.URL.Path == "/api/pc/auth" {
		if r.Method == "POST" {
			var req struct {
				MemberID string `json:"member_id"`
				Name     string `json:"name"`
				Enabled  bool   `json:"enabled"`
			}
			_ = json.NewDecoder(r.Body).Decode(&req)
			if req.MemberID == "" {
				enc.Encode(map[string]any{"ok": false, "msg": "缺少成员"})
				return
			}
			pcMu.Lock()
			if req.Enabled {
				authorized[req.MemberID] = true
			} else {
				delete(authorized, req.MemberID)
			}
			pcMu.Unlock()
			saveConfig()
			action := "撤销电脑控制授权"
			if req.Enabled {
				action = "授予电脑控制授权"
			}
			writePCLog("老板", action, req.Name+" ("+req.MemberID+")", "成功")
		}
		ids := []string{}
		for id := range authorized {
			ids = append(ids, id)
		}
		sort.Strings(ids)
		enc.Encode(map[string]any{"ok": true, "authorized": ids, "log": readPCLog()})
		return
	}
	// /api/pc/op
	var req struct {
		MemberID string `json:"member_id"`
		Name     string `json:"name"`
		Op       string `json:"op"`
		Path     string `json:"path"`
		Text     string `json:"text"`
		Key      string `json:"key"`
		Cmd      string `json:"cmd"`
		Confirm  bool   `json:"confirm"`
		X        int    `json:"x"`
		Y        int    `json:"y"`
	}
	_ = json.NewDecoder(r.Body).Decode(&req)
	if req.MemberID == "" || !authorized[req.MemberID] {
		writePCLog(req.Name, req.Op, "未授权拦截", "拒绝")
		enc.Encode(map[string]any{"ok": false, "msg": "该成员未授权电脑控制（默认全关，请先在授权区打开）"})
		return
	}
	member := req.Name
	if member == "" {
		member = req.MemberID
	}
	fail := func(detail string, err error) {
		writePCLog(member, req.Op, detail, "失败: "+err.Error())
		enc.Encode(map[string]any{"ok": false, "msg": err.Error()})
	}
	ok := func(detail string, extra map[string]any) {
		writePCLog(member, req.Op, detail, "成功")
		m := map[string]any{"ok": true}
		for k, v := range extra {
			m[k] = v
		}
		enc.Encode(m)
	}
	switch req.Op {
	case "screenshot":
		script := "Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $b=[System.Windows.Forms.SystemInformation]::VirtualScreen; $bmp=New-Object System.Drawing.Bitmap $b.Width,$b.Height; $g=[System.Drawing.Graphics]::FromImage($bmp); $g.CopyFromScreen($b.X,$b.Y,0,0,$bmp.Size); $bmp.Save($env:MUSE_SHOT,[System.Drawing.Imaging.ImageFormat]::Png); $g.Dispose(); $bmp.Dispose(); Write-Output \"$($b.Width)x$($b.Height)\""
		out, err := runPS(script, []string{"MUSE_SHOT=" + shotPath()}, 20*time.Second)
		if err != nil {
			fail("截图", err)
			return
		}
		ok("截图 "+out, map[string]any{"size": out, "url": fmt.Sprintf("/api/pc/shot.png?t=%d", time.Now().UnixMilli())})
	case "open_app":
		if strings.TrimSpace(req.Path) == "" {
			fail("打开软件", fmt.Errorf("请填软件名或路径"))
			return
		}
		if runtime.GOOS != "windows" {
			fail(req.Path, fmt.Errorf("只在 Windows 可用"))
			return
		}
		cmd := exec.Command("cmd", "/c", "start", "", req.Path)
		hideWindow(cmd)
		if err := cmd.Start(); err != nil {
			fail(req.Path, err)
			return
		}
		ok("打开 "+req.Path, nil)
	case "click":
		script := fmt.Sprintf("Add-Type -TypeDefinition 'using System;using System.Runtime.InteropServices;public class M{[DllImport(\"user32.dll\")]public static extern bool SetCursorPos(int x,int y);[DllImport(\"user32.dll\")]public static extern void mouse_event(uint f,int x,int y,uint d,IntPtr e);}'; [M]::SetCursorPos(%d,%d); Start-Sleep -Milliseconds 120; [M]::mouse_event(2,0,0,0,[IntPtr]::Zero); [M]::mouse_event(4,0,0,0,[IntPtr]::Zero)", req.X, req.Y)
		if _, err := runPS(script, nil, 15*time.Second); err != nil {
			fail(fmt.Sprintf("点按 %d,%d", req.X, req.Y), err)
			return
		}
		ok(fmt.Sprintf("点按 %d,%d", req.X, req.Y), nil)
	case "type":
		script := "Set-Clipboard -Value $env:MUSE_TEXT; Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait('^v')"
		if _, err := runPS(script, []string{"MUSE_TEXT=" + req.Text}, 15*time.Second); err != nil {
			fail("输入文字", err)
			return
		}
		ok("输入文字 "+fmt.Sprint(len([]rune(req.Text)))+"字", nil)
	case "key":
		keys := map[string]string{"Enter": "{ENTER}", "Tab": "{TAB}", "Esc": "{ESC}", "Backspace": "{BACKSPACE}", "Space": " ", "Up": "{UP}", "Down": "{DOWN}", "Left": "{LEFT}", "Right": "{RIGHT}"}
		k, exists := keys[req.Key]
		if !exists {
			fail(req.Key, fmt.Errorf("不支持的按键"))
			return
		}
		script := "Add-Type -AssemblyName System.Windows.Forms; [System.Windows.Forms.SendKeys]::SendWait($env:MUSE_KEY)"
		if _, err := runPS(script, []string{"MUSE_KEY=" + k}, 15*time.Second); err != nil {
			fail("按键 "+req.Key, err)
			return
		}
		ok("按键 "+req.Key, nil)
	case "list_files":
		p := req.Path
		if p == "" {
			p, _ = os.UserHomeDir()
		}
		ents, err := os.ReadDir(p)
		if err != nil {
			fail(p, err)
			return
		}
		type item struct {
			Name string `json:"name"`
			Dir  bool   `json:"dir"`
			Size int64  `json:"size"`
			Path string `json:"path"`
		}
		items := []item{}
		for _, e := range ents {
			var sz int64
			if info, err := e.Info(); err == nil {
				sz = info.Size()
			}
			items = append(items, item{e.Name(), e.IsDir(), sz, filepath.Join(p, e.Name())})
			if len(items) >= 300 {
				break
			}
		}
		ok("浏览 "+p, map[string]any{"path": p, "parent": filepath.Dir(p), "items": items})
	case "open_path":
		if runtime.GOOS != "windows" {
			fail(req.Path, fmt.Errorf("只在 Windows 可用"))
			return
		}
		cmd := exec.Command("explorer", req.Path)
		hideWindow(cmd)
		_ = cmd.Start()
		ok("打开路径 "+req.Path, nil)
	case "run_cmd":
		if !req.Confirm {
			enc.Encode(map[string]any{"ok": false, "msg": "运行命令需先确认"})
			return
		}
		out, err := runPS(req.Cmd, nil, 30*time.Second)
		if len(out) > 8000 {
			out = out[:8000] + "\n…(已截断)"
		}
		if err != nil && out == "" {
			fail(req.Cmd, err)
			return
		}
		ok("运行命令: "+req.Cmd, map[string]any{"output": out})
	case "phone_check":
		adb := findTool([]string{
			filepath.Join(dir, "platform-tools", "adb.exe"),
			`F:\MUSE\下载\2026-12-22_手机调试工具_v1.4.1\platform-tools\adb.exe`,
			`F:\MUSE\下载\2026-12-22_手机调试工具_v1.4.0\platform-tools\adb.exe`,
		})
		if adb == "" {
			if p, err := exec.LookPath("adb"); err == nil {
				adb = p
			}
		}
		if adb == "" {
			fail("手机检查", fmt.Errorf("没找到 adb，请先装手机调试工具"))
			return
		}
		cmd := exec.Command(adb, "devices", "-l")
		hideWindow(cmd)
		out, err := cmd.Output()
		if err != nil {
			fail("手机检查", err)
			return
		}
		ok("手机连接检查", map[string]any{"output": strings.TrimSpace(string(out))})
	case "open_phone_tool":
		tool := findTool([]string{
			filepath.Join(dir, "手机调试工具.exe"),
			`F:\MUSE\下载\2026-12-22_手机调试工具_v1.4.1\手机调试工具.exe`,
			`F:\MUSE\下载\2026-12-22_手机调试工具_v1.4.0\手机调试工具.exe`,
		})
		if tool == "" {
			fail("打开手机调试工具", fmt.Errorf("没找到手机调试工具，请先下载解压到 F:\\MUSE\\下载"))
			return
		}
		cmd := exec.Command(tool)
		cmd.Dir = filepath.Dir(tool)
		if err := cmd.Start(); err != nil {
			fail("打开手机调试工具", err)
			return
		}
		ok("打开手机调试工具", nil)
	default:
		enc.Encode(map[string]any{"ok": false, "msg": "未知操作"})
	}
}
