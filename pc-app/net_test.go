package main

import (
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestParseProxyServerValue(t *testing.T) {
	cases := map[string]string{
		"127.0.0.1:7890": "http://127.0.0.1:7890",
		"http=127.0.0.1:7890;https=127.0.0.1:7892": "http://127.0.0.1:7892",
		"socks=127.0.0.1:7891":                     "socks5://127.0.0.1:7891",
		"https://user:pass@proxy.example.com:8443": "https://user:pass@proxy.example.com:8443",
		"":                 "",
		"ftp=127.0.0.1:21": "",
	}
	for in, want := range cases {
		got := parseProxyServerValue(in)
		gotS := ""
		if got != nil {
			gotS = got.String()
		}
		if gotS != want {
			t.Errorf("parse %q = %q, want %q", in, gotS, want)
		}
	}
}

func TestBypassMatch(t *testing.T) {
	list := splitBypass("localhost,*.example.com;<local>;10.0.0.0")
	for host, want := range map[string]bool{
		"localhost:8080": true, "a.example.com": true, "example.com": true,
		"intranet": true, "muse.ai": false, "badexample.com": false,
	} {
		if got := bypassMatch(host, list); got != want {
			t.Errorf("bypass %q = %v want %v", host, got, want)
		}
	}
}

func TestRoutesOrderAndBypass(t *testing.T) {
	t.Setenv("HTTPS_PROXY", "http://127.0.0.1:1111")
	t.Setenv("NO_PROXY", "")
	old := systemProxy
	systemProxy = func() systemProxyConfig {
		return systemProxyConfig{proxy: parseProxyValue("127.0.0.1:2222")}
	}
	defer func() { systemProxy = old; routeCacheAt = time.Time{} }()
	routeCacheAt = time.Time{}
	routeMu.Lock()
	lastGoodRoute = map[string]goodRoute{}
	routeMu.Unlock()

	u, _ := url.Parse("https://你的服务器地址.example.com/x")
	routes := routesFor(u)
	labels := []string{}
	for _, r := range routes {
		labels = append(labels, r.label())
	}
	want := "环境变量代理 127.0.0.1:1111,系统代理 127.0.0.1:2222,直连"
	if strings.Join(labels, ",") != want {
		t.Fatalf("routes=%v want %s", labels, want)
	}
	// 回环永远直连
	u2, _ := url.Parse("http://127.0.0.1:9999/")
	if r := routesFor(u2); len(r) != 1 || r[0].proxy != nil {
		t.Fatalf("loopback routes=%v", r)
	}
	// NO_PROXY 命中：环境变量代理跳过，系统代理仍在
	t.Setenv("NO_PROXY", "ts.net")
	routes = routesFor(u)
	if len(routes) != 2 || routes[0].name != "系统代理" {
		t.Fatalf("no_proxy routes=%v", routes)
	}
}

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestFallbackProxyFailThenDirect(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		b, _ := io.ReadAll(r.Body)
		fmt.Fprintf(w, "ok:%s", b)
	}))
	defer srv.Close()
	oldRoutes, oldTransport := routesForFunc, transportForFunc
	defer func() { routesForFunc, transportForFunc = oldRoutes, oldTransport }()
	routesForFunc = func(*url.URL) []netRoute {
		return []netRoute{
			{name: "系统代理", proxy: parseProxyValue("127.0.0.1:7890")},
			{name: "直连"},
		}
	}
	transportForFunc = func(r netRoute) http.RoundTripper {
		if r.proxy != nil {
			return &http.Transport{Proxy: http.ProxyURL(parseProxyValue("127.0.0.1:1"))} // 死代理：拒绝
		}
		return &http.Transport{Proxy: nil}
	}
	resp, err := netClient(10*time.Second).Post(srv.URL, "text/plain", strings.NewReader("hello"))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	if string(b) != "ok:hello" { // 请求体在换线路后完整重放
		t.Fatalf("body=%q", b)
	}
}

func TestFallbackAllFailErrorMessage(t *testing.T) {
	oldRoutes, oldTransport := routesForFunc, transportForFunc
	defer func() { routesForFunc, transportForFunc = oldRoutes, oldTransport }()
	routesForFunc = func(*url.URL) []netRoute {
		return []netRoute{{name: "系统代理", proxy: parseProxyValue("127.0.0.1:7890")}, {name: "直连"}}
	}
	transportForFunc = func(r netRoute) http.RoundTripper {
		return &http.Transport{Proxy: http.ProxyURL(parseProxyValue("127.0.0.1:1"))}
	}
	_, err := netClient(10 * time.Second).Get("https://example.invalid/")
	if err == nil || !strings.Contains(err.Error(), "已试 系统代理 127.0.0.1:7890") ||
		!strings.Contains(err.Error(), "直连") || !strings.Contains(err.Error(), "请检查代理软件") {
		t.Fatalf("err=%v", err)
	}
}

func TestSingleRouteTimeoutRetry(t *testing.T) {
	var calls atomic.Int32
	oldRoutes, oldTransport := routesForFunc, transportForFunc
	defer func() { routesForFunc, transportForFunc = oldRoutes, oldTransport }()
	routesForFunc = func(*url.URL) []netRoute { return []netRoute{{name: "直连"}} }
	transportForFunc = func(netRoute) http.RoundTripper {
		return roundTripFunc(func(r *http.Request) (*http.Response, error) {
			if calls.Add(1) == 1 {
				return nil, errors.New("dial tcp: i/o timeout")
			}
			return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader("ok")),
				Header: make(http.Header), Request: r}, nil
		})
	}
	resp, err := netClient(10 * time.Second).Get("https://example.com/")
	if err != nil || resp.StatusCode != 200 || calls.Load() != 2 {
		t.Fatalf("resp=%v err=%v calls=%d", resp, err, calls.Load())
	}
	resp.Body.Close()
	if !isTimeoutErr(errors.New("dial tcp: i/o timeout")) || isTimeoutErr(errors.New("connection refused")) {
		t.Fatal("isTimeoutErr wrong")
	}
}

// GET 竞速：第一条线路卡住时错峰发第二条，先回的胜出，不等第一条超时。
func TestHedgeGETSecondRouteWins(t *testing.T) {
	oldRoutes, oldTransport, oldDelay := routesForFunc, transportForFunc, hedgeDelay
	defer func() { routesForFunc, transportForFunc, hedgeDelay = oldRoutes, oldTransport, oldDelay }()
	hedgeDelay = 50 * time.Millisecond
	routesForFunc = func(*url.URL) []netRoute {
		return []netRoute{{name: "系统代理", proxy: parseProxyValue("127.0.0.1:7890")}, {name: "直连"}}
	}
	transportForFunc = func(r netRoute) http.RoundTripper {
		return roundTripFunc(func(req *http.Request) (*http.Response, error) {
			if r.proxy != nil {
				<-req.Context().Done() // 代理线路卡住直到被竞速取消
				return nil, req.Context().Err()
			}
			return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader("direct-ok")),
				Header: make(http.Header), Request: req}, nil
		})
	}
	start := time.Now()
	resp, err := netClient(10 * time.Second).Get("https://example.com/")
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if string(b) != "direct-ok" || time.Since(start) > 3*time.Second {
		t.Fatalf("hedge wrong: body=%q elapsed=%v", b, time.Since(start))
	}
}

// POST 可能已到服务器却没回复：不换线路重发，防重复发消息/重复建资源；
// 连接阶段失败（代理没开）才换下一条。
func TestPostAmbiguousNoRetry(t *testing.T) {
	oldRoutes, oldTransport := routesForFunc, transportForFunc
	defer func() { routesForFunc, transportForFunc = oldRoutes, oldTransport }()
	routesForFunc = func(*url.URL) []netRoute {
		return []netRoute{{name: "系统代理", proxy: parseProxyValue("127.0.0.1:7890")}, {name: "直连"}}
	}
	var calls atomic.Int32
	transportForFunc = func(r netRoute) http.RoundTripper {
		return roundTripFunc(func(req *http.Request) (*http.Response, error) {
			calls.Add(1)
			return nil, errors.New("read tcp: connection reset by peer")
		})
	}
	_, err := netClient(10*time.Second).Post("https://example.com/send", "application/json", strings.NewReader("{}"))
	if err == nil || !strings.Contains(err.Error(), "防重复执行") || calls.Load() != 1 {
		t.Fatalf("ambiguous POST must not retry: err=%v calls=%d", err, calls.Load())
	}
	if !preSendErr(errors.New("proxyconnect tcp: dial tcp 127.0.0.1:7890: connect: connection refused")) ||
		preSendErr(errors.New("read tcp: connection reset by peer")) {
		t.Fatal("preSendErr wrong")
	}
}

// 已去掉 Cloudflare：任何目标都只有代理/直连线路，没有 workers.dev
// DoH/SNI 直连线路；电脑服务器 Funnel 地址也走同一套代理/直连互切。
func TestNoCloudflareRoutes(t *testing.T) {
	for _, k := range []string{"HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy", "NO_PROXY", "no_proxy"} {
		t.Setenv(k, "")
	}
	old := systemProxy
	systemProxy = func() systemProxyConfig { return systemProxyConfig{} }
	defer func() { systemProxy = old; routeCacheAt = time.Time{} }()
	routeCacheAt = time.Time{}
	routeMu.Lock()
	lastGoodRoute = map[string]goodRoute{}
	routeMu.Unlock()
	for _, raw := range []string{
		"https://你的服务器地址.example.com/taskgroup/api.php?action=members",
		"https://muse.ai/",
	} {
		u, _ := url.Parse(raw)
		routes := routesFor(u)
		if len(routes) != 1 || routes[0].label() != "直连" {
			t.Fatalf("%s routes=%v, want only 直连", raw, routes)
		}
	}
	// 本机电脑服务器回环永远直连（不走代理）
	u, _ := url.Parse("http://127.0.0.1:18767/taskgroup/api.php?action=members")
	if r := routesFor(u); len(r) != 1 || r[0].proxy != nil {
		t.Fatalf("loopback routes=%v", r)
	}
}
