package main

import "testing"

func TestPickLANIP(t *testing.T) {
	if got := pickLANIP([]string{"169.254.214.50", "100.70.116.86", "192.168.1.20"}); got != "192.168.1.20" {
		t.Fatalf("pick=%s", got)
	}
	if got := pickLANIP([]string{"169.254.1.1"}); got != "127.0.0.1" {
		t.Fatalf("linklocal only=%s", got)
	}
}
