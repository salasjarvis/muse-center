package main

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
)

const sampleRSC = "0:{\"a\":\"$@1\"}\n1:{\"subscription\":{\"subscriptionType\":\"FREE\",\"usageRowLabel\":\"免费版\",\"usage\":{\"state\":\"ACTIVE\",\"percentUsed\":37.4,\"quotaStatus\":\"OK\",\"resetsAt\":1798761600},\"topupRowLabel\":\"额外的使用额度\",\"topupBalance\":80,\"topupTotal\":100}}\n"

func TestParseSubscription(t *testing.T) {
	r := parseSubscriptionResponse(sampleRSC)
	if r == nil {
		t.Fatal("parse nil")
	}
	if r.PercentUsed == nil || *r.PercentUsed != 37.4 {
		t.Fatalf("percentUsed=%v", r.PercentUsed)
	}
	if r.PercentRemaining == nil || *r.PercentRemaining != 62.6 {
		t.Fatalf("remaining=%v", r.PercentRemaining)
	}
	if r.QuotaStatus != "OK" || r.PlanLabel != "免费版" {
		t.Fatalf("status/label %q %q", r.QuotaStatus, r.PlanLabel)
	}
	if r.ResetsAtMs != 1798761600000 {
		t.Fatalf("resetsAtMs=%d", r.ResetsAtMs)
	}
	if r.TopupUsedPercent == nil || *r.TopupUsedPercent != 20 {
		t.Fatalf("topupUsed=%v", r.TopupUsedPercent)
	}
}

func TestParseUnlimitedAndDepleted(t *testing.T) {
	r := parseSubscriptionResponse(`1:{"subscription":{"usage":{"state":"UNLIMITED"}}}`)
	if r == nil || r.PercentUsed != nil || r.ValueLabel != "无限额度" {
		t.Fatalf("unlimited %+v", r)
	}
	r = parseSubscriptionResponse(`1:{"subscription":{"usage":{"quotaStatus":"DEPLETED"}}}`)
	if r == nil || r.PercentRemaining == nil || *r.PercentRemaining != 0 {
		t.Fatalf("depleted %+v", r)
	}
	if parseSubscriptionResponse("garbage\n1:{\"x\":1}") != nil {
		t.Fatal("should be nil")
	}
}

func TestNormalizeCookie(t *testing.T) {
	ck, err := normalizeCookie("Cookie: a=1234567890; b=two=23456789\r\n")
	if err != nil || ck != "a=1234567890; b=two=23456789" {
		t.Fatalf("%q %v", ck, err)
	}
	ck, err = normalizeCookie("host: muse.ai\ncookie: session=abcdef0123456789; x=y\naccept: */*")
	if err != nil || !strings.HasPrefix(ck, "session=") {
		t.Fatalf("headers %q %v", ck, err)
	}
	if _, err := normalizeCookie("hello"); err == nil {
		t.Fatal("should reject")
	}
}

func TestFetchByCookieAndRetryable(t *testing.T) {
	var actionCalls atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/api/auth/check":
			if !strings.Contains(r.Header.Get("Cookie"), "session=good") {
				w.WriteHeader(401)
				fmt.Fprint(w, `{"ok":false}`)
				return
			}
			fmt.Fprint(w, `{"ok":true}`)
		case r.URL.Path == "/" && r.Method == "POST":
			if r.Header.Get("next-action") != defaultSubActionID {
				t.Errorf("next-action=%q", r.Header.Get("next-action"))
			}
			if actionCalls.Add(1) == 1 {
				w.WriteHeader(503)
				return
			}
			fmt.Fprint(w, sampleRSC)
		default:
			w.WriteHeader(404)
		}
	}))
	defer srv.Close()
	old := museOrigin
	museOrigin = srv.URL
	defer func() { museOrigin = old }()

	// 401 不可重试
	_, err := fetchQuotaByCookie(context.Background(), "session=bad0123456789")
	qe, ok := err.(*quotaError)
	if !ok || qe.retryable {
		t.Fatalf("401 err=%v", err)
	}
	// 503 可重试，第二次成功
	_, err = fetchQuotaByCookie(context.Background(), "session=good0123456789")
	qe, ok = err.(*quotaError)
	if !ok || !qe.retryable {
		t.Fatalf("503 err=%v", err)
	}
	res, err := fetchQuotaByCookie(context.Background(), "session=good0123456789")
	if err != nil || res == nil || res.Source != "cookie" {
		t.Fatalf("res=%+v err=%v", res, err)
	}
}

func TestTotalsOnlyRealRead(t *testing.T) {
	quotaMu.Lock()
	old := quotaData
	used := 40.0
	rem := 60.0
	quotaData = quotaStore{Accounts: []*quotaAccount{
		{ID: "a", Name: "A", Last: &QuotaResult{PercentUsed: &used, PercentRemaining: &rem}},
		{ID: "b", Name: "B", LastError: "登录已过期"}, // 未读到，不计入
		{ID: "c", Name: "C", Last: &QuotaResult{State: "UNLIMITED"}},
	}}
	quotaMu.Unlock()
	defer func() { quotaMu.Lock(); quotaData = old; quotaMu.Unlock() }()

	p := quotaStatusPayload()
	totals := p["totals"].(map[string]any)
	if totals["read"] != 2 || totals["remainingSum"] != 60.0 || totals["unlimited"] != 1 {
		t.Fatalf("totals=%v", totals)
	}
	// API 不回传 Cookie
	quotaMu.Lock()
	quotaData.Accounts[0].Cookie = "session=secretvalue0123456789"
	quotaMu.Unlock()
	views := quotaStatusPayload()["accounts"].([]quotaAccountView)
	if !views[0].HasCookie {
		t.Fatal("hasCookie should be true")
	}
}
