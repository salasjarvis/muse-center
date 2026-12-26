//go:build windows

package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
)

func hiddenCmd(name string, args ...string) *exec.Cmd {
	c := exec.Command(name, args...)
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	return c
}
func startupBat() string {
	return filepath.Join(os.Getenv("APPDATA"), "Microsoft", "Windows", "Start Menu", "Programs", "Startup", "电脑服务器.bat")
}

// autostartEnabled 只认计划任务 JarvisPCServer（登录触发、后台、无窗口）
func autostartEnabled() bool {
	out, err := hiddenCmd("schtasks", "/Query", "/TN", "JarvisPCServer").CombinedOutput()
	return err == nil && strings.Contains(string(out), "JarvisPCServer")
}

// setAutostart 只用一个计划任务，清理旧 bat/注册表重复入口，避免开机重复拉起和弹窗
func setAutostart(on bool) error {
	exe, _ := os.Executable()
	os.Remove(startupBat())
	hiddenCmd("reg", "delete", `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`, "/v", "电脑服务器", "/f").Run()
	if !on {
		err := hiddenCmd("schtasks", "/Delete", "/TN", "JarvisPCServer", "/F").Run()
		logf("开机启动已关闭")
		return err
	}
	tr := fmt.Sprintf(`"%s" --background`, exe)
	err := hiddenCmd("schtasks", "/Create", "/TN", "JarvisPCServer", "/TR", tr,
		"/SC", "ONLOGON", "/DELAY", "0000:30", "/RL", "LIMITED", "/F").Run()
	if err == nil {
		logf("开机启动已开启（计划任务，后台无窗口）")
	}
	return err
}
func keepAwake() {
	k := syscall.NewLazyDLL("kernel32.dll")
	p := k.NewProc("SetThreadExecutionState")
	p.Call(0x80000000 | 0x00000001 | 0x00000002)
	logf("保活防睡眠已开启")
}
func addFirewall() error {
	return hiddenCmd("netsh", "advfirewall", "firewall", "add", "rule", "name=电脑服务器", "dir=in", "action=allow", "protocol=TCP", fmt.Sprintf("localport=%d", Port)).Run()
}
func restartSelf() {
	exe, _ := os.Executable()
	args := append([]string{}, os.Args[1:]...)
	hasWait := false
	for _, a := range args {
		if a == "--wait-port-free" {
			hasWait = true
		}
	}
	if !hasWait {
		args = append(args, "--wait-port-free")
	}
	c := exec.Command(exe, args...)
	c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	c.Start()
	os.Exit(0)
}
