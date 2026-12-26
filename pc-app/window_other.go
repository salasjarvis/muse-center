//go:build !windows

package main

import "fmt"

// 非 Windows 无桌面窗口，回退浏览器模式（仅供本机自测）。
func runDesktopWindow(url string) bool { return false }

func openQuotaWindow(accountID, name, dataPath string) (*webviewQuotaPayload, error) {
	return nil, fmt.Errorf("窗口登录只在 Windows 电脑版可用，请改用粘贴 Cookie")
}

func openQuadWindow(accountID, name, dataPath, prompt string) (*webviewQuadPayload, error) {
	return nil, fmt.Errorf("叠话发送只在 Windows 电脑版可用")
}
