//go:build windows

package main

import (
	"os"
	"os/exec"
	"runtime"
	"sync"
	"syscall"
	"unsafe"

	webview2 "github.com/jchv/go-webview2"
)

func runDesktopWindow(url string) bool {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	w := webview2.NewWithOptions(webview2.WebViewOptions{AutoFocus: true, WindowOptions: webview2.WindowOptions{Title: "电脑服务器 v" + Version + " · 运行中（关窗后台继续跑）", Width: 1360, Height: 920, Center: true}})
	if w == nil {
		return false
	}
	defer w.Destroy()
	w.SetSize(1080, 720, webview2.HintMin)
	w.Navigate(url)
	w.Run()
	return true
}

// desktopLoop 桌面端主循环：关窗不关服，缩到托盘；双击托盘重新打开界面。
func desktopLoop(url string) bool {
	startTray(url)
	if !runDesktopWindow(url) {
		return false
	}
	logf("界面已关闭，服务器后台继续运行（双击托盘图标或桌面图标重新打开）")
	select {}
}

func openBrowser(url string) { exec.Command("rundll32", "url.dll,FileProtocolHandler", url).Start() }
func showError(msg string) {
	u32 := syscall.NewLazyDLL("user32.dll")
	mb := u32.NewProc("MessageBoxW")
	t, _ := syscall.UTF16PtrFromString("电脑服务器")
	m, _ := syscall.UTF16PtrFromString(msg)
	mb.Call(0, uintptr(unsafe.Pointer(m)), uintptr(unsafe.Pointer(t)), 0x40)
}

// ---------- 系统托盘（纯 Win32，无黑框、不抢焦点） ----------

var (
	trayOpenCh = make(chan struct{}, 1)
	trayOnce   sync.Once
	trayURL    string
)

const (
	wmTrayCallback = 0x0400 + 100 // WM_USER+100
	wmLButtonDbl   = 0x0203
	wmRButtonUp    = 0x0205
	nimAdd         = 0x00000000
	nimDelete      = 0x00000002
	nifMessage     = 0x00000001
	nifIcon        = 0x00000002
	nifTip         = 0x00000004
	menuOpen       = 1001
	menuRestart    = 1002
	menuExit       = 1003
)

type notifyIconData struct {
	cbSize           uint32
	hWnd             uintptr
	uID              uint32
	uFlags           uint32
	uCallbackMessage uint32
	hIcon            uintptr
	szTip            [128]uint16
	dwState          uint32
	dwStateMask      uint32
	szInfo           [256]uint16
	uTimeout         uint32
	szInfoTitle      [64]uint16
	dwInfoFlags      uint32
	guidItem         [16]byte
	hBalloonIcon     uintptr
}

type wndClassEx struct {
	cbSize        uint32
	style         uint32
	lpfnWndProc   uintptr
	cbClsExtra    int32
	cbWndExtra    int32
	hInstance     uintptr
	hIcon         uintptr
	hCursor       uintptr
	hbrBackground uintptr
	lpszMenuName  *uint16
	lpszClassName *uint16
	hIconSm       uintptr
}

type winMsg struct {
	hWnd    uintptr
	message uint32
	wParam  uintptr
	lParam  uintptr
	time    uint32
	pt      struct{ x, y int32 }
}

func startTray(url string) {
	trayURL = url
	trayOnce.Do(func() { go trayLoop() })
}

func trayLoop() {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	u32 := syscall.NewLazyDLL("user32.dll")
	k32 := syscall.NewLazyDLL("kernel32.dll")
	s32 := syscall.NewLazyDLL("shell32.dll")
	hInst, _, _ := k32.NewProc("GetModuleHandleW").Call(0)
	hIcon, _, _ := u32.NewProc("LoadIconW").Call(0, 32512) // IDI_APPLICATION
	className, _ := syscall.UTF16PtrFromString("JarvisPCServerTray")
	wndProc := syscall.NewCallback(func(hWnd uintptr, msg uint32, wParam, lParam uintptr) uintptr {
		switch msg {
		case wmTrayCallback:
			switch lParam {
			case wmLButtonDbl:
				select {
				case trayOpenCh <- struct{}{}:
				default:
				}
			case wmRButtonUp:
				trayMenu(u32, hWnd)
			}
			return 0
		case 0x0010: // WM_CLOSE
			return 0
		}
		r, _, _ := u32.NewProc("DefWindowProcW").Call(hWnd, uintptr(msg), wParam, lParam)
		return r
	})
	wc := wndClassEx{cbSize: uint32(unsafe.Sizeof(wndClassEx{})), lpfnWndProc: wndProc, hInstance: hInst, lpszClassName: className}
	if r, _, _ := u32.NewProc("RegisterClassExW").Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
		logf("托盘注册失败，服务器仍后台运行")
		return
	}
	hWnd, _, _ := u32.NewProc("CreateWindowExW").Call(0,
		uintptr(unsafe.Pointer(className)), uintptr(unsafe.Pointer(className)),
		0, 0, 0, 0, 0, ^uintptr(2), 0, hInst, 0) // HWND_MESSAGE
	if hWnd == 0 {
		logf("托盘窗口创建失败，服务器仍后台运行")
		return
	}
	nid := notifyIconData{
		cbSize: uint32(unsafe.Sizeof(notifyIconData{})), hWnd: hWnd, uID: 1,
		uFlags: nifMessage | nifIcon | nifTip, uCallbackMessage: wmTrayCallback, hIcon: hIcon,
	}
	tip, _ := syscall.UTF16FromString("电脑服务器 v" + Version + " 运行中 · 双击打开界面")
	copy(nid.szTip[:], tip)
	s32.NewProc("Shell_NotifyIconW").Call(nimAdd, uintptr(unsafe.Pointer(&nid)))
	logf("托盘图标已挂载")
	var msg winMsg
	for {
		r, _, _ := u32.NewProc("GetMessageW").Call(uintptr(unsafe.Pointer(&msg)), 0, 0, 0)
		if int32(r) <= 0 {
			break
		}
		u32.NewProc("TranslateMessage").Call(uintptr(unsafe.Pointer(&msg)))
		u32.NewProc("DispatchMessageW").Call(uintptr(unsafe.Pointer(&msg)))
	}
	s32.NewProc("Shell_NotifyIconW").Call(nimDelete, uintptr(unsafe.Pointer(&nid)))
}

func trayMenu(u32 *syscall.LazyDLL, hWnd uintptr) {
	menu, _, _ := u32.NewProc("CreatePopupMenu").Call()
	if menu == 0 {
		return
	}
	appendItem := func(id uintptr, text string) {
		t, _ := syscall.UTF16PtrFromString(text)
		u32.NewProc("AppendMenuW").Call(menu, 0, id, uintptr(unsafe.Pointer(t)))
	}
	appendItem(menuOpen, "打开界面")
	appendItem(menuRestart, "重启服务器")
	appendItem(menuExit, "退出服务器")
	var pt struct{ x, y int32 }
	u32.NewProc("GetCursorPos").Call(uintptr(unsafe.Pointer(&pt)))
	u32.NewProc("SetForegroundWindow").Call(hWnd)
	cmd, _, _ := u32.NewProc("TrackPopupMenu").Call(menu, 0x0100|0x0002, uintptr(pt.x), uintptr(pt.y), 0, hWnd, 0)
	u32.NewProc("DestroyMenu").Call(menu)
	switch cmd {
	case menuOpen:
		select {
		case trayOpenCh <- struct{}{}:
		default:
		}
		// 若当前没有界面窗口在等（后台模式），直接新开一个界面进程连现有服务器
		go func() {
			exe, _ := os.Executable()
			c := exec.Command(exe)
			c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
			c.Start()
		}()
	case menuRestart:
		restartSelf()
	case menuExit:
		saveDB()
		os.Exit(0)
	}
}
