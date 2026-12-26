package main

import (
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

func TestAstockWhitelist(t *testing.T) {
	if _, _, ok := astockUpstream("kline", url.Values{"secid": {"1.600519"}, "klt": {"101"}}); !ok {
		t.Fatal("valid kline rejected")
	}
	if _, _, ok := astockUpstream("kline", url.Values{"secid": {"../../etc"}}); ok {
		t.Fatal("bad secid accepted")
	}
	if _, _, ok := astockUpstream("evil", url.Values{}); ok {
		t.Fatal("unknown action accepted")
	}
	rec := httptest.NewRecorder()
	req := httptest.NewRequest("GET", "/apps/astock/data?action=universe", nil)
	if !handleAstock(rec, req, "/apps/astock/data") || !strings.Contains(rec.Body.String(), "600519") {
		t.Fatal("universe failed")
	}
	if handleAstock(rec, req, "/taskgroup/api.php") {
		t.Fatal("astock handler leaked to other routes")
	}
}
