//go:build !windows

package main

// 非 Windows 无系统代理注册表，只认环境变量代理 + 直连（自测用）。
func readSystemProxy() systemProxyConfig { return systemProxyConfig{} }
