package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestPcControlToken(t *testing.T) {
	dir := t.TempDir()
	t.Setenv("XDG_CONFIG_HOME", dir)
	_ = os.MkdirAll(filepath.Join(dir, "PcControl"), 0700)
	_ = os.WriteFile(filepath.Join(dir, "PcControl", "pc-control-config.json"), []byte(`{"token":"pc-test123"}`), 0600)
	if got := pcControlToken(); got != "pc-test123" {
		t.Fatalf("got %q", got)
	}
}
