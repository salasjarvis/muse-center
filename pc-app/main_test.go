package main

import (
	"strings"
	"testing"
)

// 业务只用电脑服务器：入口只能是本机回环或电脑服务器 Funnel 地址；
// workers.dev 只允许出现在在线更新兜底清单（update.go），业务线路不得用。
func TestOnlyComputerServer(t *testing.T) {
	if strings.Contains(funnelBase, "workers.dev") || !strings.Contains(funnelBase, "ts.net") {
		t.Fatalf("funnelBase=%q, want computer server Funnel", funnelBase)
	}
	base := discoverServerBase()
	if base != funnelBase && !strings.HasPrefix(base, "http://127.0.0.1:187") {
		t.Fatalf("discoverServerBase=%q, want loopback computer server or Funnel", base)
	}
	if version != "1.3.2" {
		t.Fatalf("version=%q", version)
	}
}
