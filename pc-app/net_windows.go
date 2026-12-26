//go:build windows

package main

import (
	"strings"

	"golang.org/x/sys/windows/registry"
)

// readSystemProxy 现读 Windows 系统代理（Internet 设置注册表）。
// 代理软件开「系统代理」时写这里；Go 默认不读，这正是旧版开代理连不上的原因。
func readSystemProxy() systemProxyConfig {
	var cfg systemProxyConfig
	k, err := registry.OpenKey(registry.CURRENT_USER,
		`Software\Microsoft\Windows\CurrentVersion\Internet Settings`, registry.QUERY_VALUE)
	if err != nil {
		return cfg
	}
	defer k.Close()
	if pac, _, err := k.GetStringValue("AutoConfigURL"); err == nil {
		cfg.pacURL = strings.TrimSpace(pac)
	}
	enable, _, err := k.GetIntegerValue("ProxyEnable")
	if err != nil || enable == 0 {
		return cfg
	}
	server, _, err := k.GetStringValue("ProxyServer")
	if err != nil {
		return cfg
	}
	cfg.rawProxy = strings.TrimSpace(server)
	cfg.proxy = parseProxyServerValue(cfg.rawProxy)
	if override, _, err := k.GetStringValue("ProxyOverride"); err == nil {
		cfg.bypass = splitBypass(override)
	}
	return cfg
}
