//go:build !windows

package main

import (
	"fmt"
	"os/exec"
	"runtime"
)

func runDesktopWindow(url string) bool { return false }
func desktopLoop(url string) bool      { return false }
func startTray(url string)             {}
func openBrowser(url string) {
	if runtime.GOOS == "darwin" {
		exec.Command("open", url).Start()
	} else {
		exec.Command("xdg-open", url).Start()
	}
}
func showError(msg string) { fmt.Println(msg) }
