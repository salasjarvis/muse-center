//go:build windows

package main

import (
	"os/exec"
	"syscall"
)

// hideWindow 子进程不弹黑窗：CREATE_NO_WINDOW + HideWindow。
// adb/cloudflared/taskkill/rundll32 都是控制台程序，GUI 主程序拉起时
// 默认会闪一个 CMD 黑窗，点一次功能弹一次。
func hideWindow(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{
		HideWindow:    true,
		CreationFlags: 0x08000000, // CREATE_NO_WINDOW
	}
}

// detachCmd 更新后启动新版：独立进程组+脱离控制台，旧版退出不带走新版。
func detachCmd(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{
		CreationFlags: 0x00000200 | 0x00000008, // CREATE_NEW_PROCESS_GROUP | DETACHED_PROCESS
	}
}
