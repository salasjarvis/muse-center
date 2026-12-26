package main

import "testing"

// 2026-12-25 老板定岗后链：子龙技术组归卧龙，马超测试验证归凤雏。
func TestApprovalChainZilongMachao(t *testing.T) {
	if got := reporterLevel("子龙", "技术组"); got != "卧龙" {
		t.Fatalf("子龙首层=%s want 卧龙", got)
	}
	if got := reporterLevel("马超", "测试验证"); got != "凤雏" {
		t.Fatalf("马超首层=%s want 凤雏", got)
	}
	if approvalChainNext["子龙"] != "卧龙" || approvalChainNext["马超"] != "凤雏" {
		t.Fatalf("chainNext 子龙=%s 马超=%s", approvalChainNext["子龙"], approvalChainNext["马超"])
	}
	if !chainReaches("子龙", "卧龙") || !chainReaches("子龙", "凤雏") || !chainReaches("马超", "凤雏") || chainReaches("马超", "卧龙") {
		t.Fatal("chainReaches 与定岗不一致")
	}
	// 潘凤独立复检直达助理，不经凤雏决定
	if reporterLevel("潘凤", "测试") != "助理" || chainReaches("潘凤", "凤雏") {
		t.Fatal("潘凤应直达助理")
	}
}
