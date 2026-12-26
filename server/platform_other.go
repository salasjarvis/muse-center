//go:build !windows

package main

import (
	"errors"
	"os"
	"os/exec"
)

func autostartEnabled() bool { return false }
func setAutostart(on bool) error {
	logf("开机启动仅Windows，当前系统跳过 on=%v", on)
	return nil
}
func keepAwake()         { logf("保活防睡眠仅Windows") }
func addFirewall() error { return errors.New("仅Windows") }
func restartSelf()       { exe, _ := os.Executable(); exec.Command(exe, os.Args[1:]...).Start(); os.Exit(0) }
