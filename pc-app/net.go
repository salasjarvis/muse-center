package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"strings"
	"sync"
	"time"
)

// 网络线路（只服务电脑服务器与 muse.ai 叠话/额度）：
// 已去掉 Cloudflare：不再有 workers.dev 线路、DoH 解析、SNI 直连 IP。
// Go 默认只认环境变量代理、不认 Windows 系统代理，用户开代理软件
// （系统代理模式）时程序仍直连，muse.ai / 电脑服务器 Funnel 地址连不上。
// 现在每次请求现读线路：环境变量代理 → Windows 系统代理（注册表）→ 直连域名；
// 回环地址（本机电脑服务器）永远直连，不走代理。
// 检测到代理就先走代理；没代理才直连。GET 等只读请求多线路错峰竞速
// （先成功者胜、取消其余），POST 等可能改数据的请求严格串行，且请求
// 可能已到服务器时不换线路重发，防重复发消息/重复建资源。
// 成功线路按域名记 30 分钟，下次优先。代理开关中途切换不用重启程序。
// 已知限制：PAC 自动代理脚本不执行（只在状态页提示）；TUN 模式在网卡层
// 接管，直连线路实际已走隧道。

type netRoute struct {
	name  string   // 环境变量代理 / 系统代理 / 直连
	proxy *url.URL // nil = 直连
}

func (r netRoute) label() string {
	if r.proxy == nil {
		return "直连"
	}
	return r.name + " " + r.proxy.Host // 只显示 host:port，不带账号密码
}

type systemProxyConfig struct {
	proxy    *url.URL
	bypass   []string
	pacURL   string
	rawProxy string
}

// systemProxy 现读操作系统代理设置（Windows 注册表；其他系统为空）。
// 变量形式便于自测注入。
var systemProxy = readSystemProxy

var (
	routeMu       sync.Mutex
	routeCacheAt  time.Time
	routeCacheCfg systemProxyConfig
	transportByID = map[string]*http.Transport{}
	lastGoodRoute = map[string]goodRoute{} // host -> 上次成功线路（30 分钟有效）
	netStatusMu   sync.Mutex
	netLastOK     string
	netLastErr    string
	netLastAt     string
)

func cachedSystemProxy() systemProxyConfig {
	routeMu.Lock()
	defer routeMu.Unlock()
	if time.Since(routeCacheAt) < 5*time.Second {
		return routeCacheCfg
	}
	routeCacheCfg = systemProxy()
	routeCacheAt = time.Now()
	return routeCacheCfg
}

type goodRoute struct {
	label string
	at    time.Time
}

// goodLabel 上次成功线路（30 分钟内）；过期不用，免得代理开关切换后
// 还先等一条已失效的线路超时。
func goodLabel(host string) string {
	routeMu.Lock()
	defer routeMu.Unlock()
	g, ok := lastGoodRoute[host]
	if !ok || time.Since(g.at) > 30*time.Minute {
		return ""
	}
	return g.label
}

func rememberGood(host, label string) {
	routeMu.Lock()
	lastGoodRoute[host] = goodRoute{label: label, at: time.Now()}
	routeMu.Unlock()
	netStatusMu.Lock()
	netLastOK = label + " → " + host
	netLastAt = time.Now().Format("15:04:05")
	netStatusMu.Unlock()
}

// parseProxyValue 把 "127.0.0.1:7890" / "http://…" / "socks5://…" 解析成代理 URL。
func parseProxyValue(v string) *url.URL {
	v = strings.TrimSpace(v)
	if v == "" {
		return nil
	}
	if !strings.Contains(v, "://") {
		v = "http://" + v
	}
	u, err := url.Parse(v)
	if err != nil || u.Host == "" {
		return nil
	}
	switch strings.ToLower(u.Scheme) {
	case "http", "https", "socks5", "socks5h":
		return u
	}
	return nil
}

// envProxyFor 按目标协议读环境变量代理（HTTPS_PROXY/HTTP_PROXY/ALL_PROXY，大小写都认）。
func envProxyFor(scheme string) *url.URL {
	keys := []string{"ALL_PROXY", "all_proxy"}
	if scheme == "https" {
		keys = append([]string{"HTTPS_PROXY", "https_proxy"}, keys...)
	} else {
		keys = append([]string{"HTTP_PROXY", "http_proxy"}, keys...)
	}
	for _, k := range keys {
		if u := parseProxyValue(os.Getenv(k)); u != nil {
			return u
		}
	}
	return nil
}

// parseProxyServerValue 解析 Windows ProxyServer：裸 "127.0.0.1:7890"
// （Clash 等系统代理写法），或分协议
// "http=127.0.0.1:7890;https=127.0.0.1:7890;socks=127.0.0.1:7891"。
// 本程序只发 https，优先 https 项，其次 http，再次 socks。
func parseProxyServerValue(s string) *url.URL {
	s = strings.TrimSpace(s)
	if s == "" {
		return nil
	}
	if !strings.Contains(s, "=") {
		return parseProxyValue(s)
	}
	byScheme := map[string]string{}
	for _, part := range strings.Split(s, ";") {
		k, v, ok := strings.Cut(part, "=")
		if ok {
			byScheme[strings.ToLower(strings.TrimSpace(k))] = strings.TrimSpace(v)
		}
	}
	for _, scheme := range []string{"https", "http"} {
		if v := byScheme[scheme]; v != "" {
			return parseProxyValue(v)
		}
	}
	if v := byScheme["socks"]; v != "" {
		if !strings.Contains(v, "://") {
			v = "socks5://" + v
		}
		return parseProxyValue(v)
	}
	return nil
}

func splitBypass(s string) []string {
	var out []string
	for _, p := range strings.FieldsFunc(s, func(r rune) bool { return r == ',' || r == ';' || r == ' ' }) {
		if p = strings.TrimSpace(strings.ToLower(p)); p != "" {
			out = append(out, p)
		}
	}
	return out
}

// bypassMatch 判断 host 是否命中不走代理名单（NO_PROXY / 系统 ProxyOverride）。
func bypassMatch(host string, list []string) bool {
	host = strings.ToLower(host)
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	for _, p := range list {
		if p == "*" {
			return true
		}
		if p == "<local>" {
			if !strings.Contains(host, ".") {
				return true
			}
			continue
		}
		p = strings.TrimPrefix(p, "*.")
		p = strings.TrimPrefix(p, ".")
		if h, _, err := net.SplitHostPort(p); err == nil {
			p = h
		}
		if host == p || strings.HasSuffix(host, "."+p) {
			return true
		}
	}
	return false
}

func isLoopbackHost(host string) bool {
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	host = strings.ToLower(strings.Trim(host, "[]"))
	if host == "localhost" {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

// routesFor 给目标 URL 排出要依次尝试的线路：代理在前、直连兜底；
// 上次成功的线路排最前（少等一次失败超时）。
func routesFor(target *url.URL) []netRoute {
	if isLoopbackHost(target.Host) {
		return []netRoute{{name: "直连"}}
	}
	noProxy := splitBypass(os.Getenv("NO_PROXY") + "," + os.Getenv("no_proxy"))
	sys := cachedSystemProxy()
	var routes []netRoute
	seen := map[string]bool{}
	add := func(name string, u *url.URL) {
		if u == nil || seen[u.String()] {
			return
		}
		seen[u.String()] = true
		routes = append(routes, netRoute{name: name, proxy: u})
	}
	if !bypassMatch(target.Host, noProxy) {
		add("环境变量代理", envProxyFor(target.Scheme))
	}
	if !bypassMatch(target.Host, sys.bypass) {
		add("系统代理", sys.proxy)
	}
	routes = append(routes, netRoute{name: "直连"})
	good := goodLabel(target.Host)
	if good != "" {
		for i, r := range routes {
			if r.label() == good && i > 0 {
				routes = append([]netRoute{r}, append(routes[:i:i], routes[i+1:]...)...)
				break
			}
		}
	}
	return routes
}

func transportFor(r netRoute) *http.Transport {
	id := "direct"
	if r.proxy != nil {
		id = r.proxy.String()
	}
	routeMu.Lock()
	defer routeMu.Unlock()
	if t, ok := transportByID[id]; ok {
		return t
	}
	t := &http.Transport{
		Proxy: nil, // 默认明确不走代理；代理线路下面单独设
		DialContext: (&net.Dialer{
			Timeout:   4 * time.Second, // 代理没开/直连被墙时快速失败换线路，不干等
			KeepAlive: 30 * time.Second,
		}).DialContext,
		TLSHandshakeTimeout:   4 * time.Second,
		ResponseHeaderTimeout: 8 * time.Second,
		ExpectContinueTimeout: 1 * time.Second,
		MaxIdleConnsPerHost:   4,
		IdleConnTimeout:       90 * time.Second,
		ForceAttemptHTTP2:     true,
	}
	if r.proxy != nil {
		t.Proxy = http.ProxyURL(r.proxy)
	}
	transportByID[id] = t
	return t
}

// shortNetErr 把底层网络错误翻成一句人话，错误明示用。
func shortNetErr(err error) string {
	if err == nil {
		return ""
	}
	var dnsErr *net.DNSError
	switch {
	case errors.Is(err, context.DeadlineExceeded):
		return "超时"
	case errors.As(err, &dnsErr):
		return "域名解析失败"
	}
	s := err.Error()
	switch {
	case strings.Contains(s, "connection refused"):
		return "连接被拒绝（代理软件可能没开）"
	case strings.Contains(s, "i/o timeout"), strings.Contains(s, "deadline exceeded"),
		strings.Contains(s, "TLS handshake timeout"), strings.Contains(s, "timeout awaiting response headers"):
		return "超时"
	case strings.Contains(s, "no such host"):
		return "域名解析失败"
	case strings.Contains(s, "connection reset"), strings.Contains(s, "EOF"):
		return "连接被中断"
	case strings.Contains(s, "first record does not look like a TLS handshake"):
		return "TLS 握手失败（连接可能被拦截）"
	case strings.Contains(s, "certificate"):
		return "TLS 证书校验失败"
	case strings.Contains(s, "proxyconnect"), strings.Contains(s, "proxy"):
		return "代理连接失败"
	}
	if len(s) > 120 {
		s = s[:120] + "…"
	}
	return s
}

func isTimeoutErr(err error) bool {
	if errors.Is(err, context.DeadlineExceeded) {
		return true
	}
	var ne net.Error
	if errors.As(err, &ne) && ne.Timeout() {
		return true
	}
	s := err.Error()
	return strings.Contains(s, "timeout") || strings.Contains(s, "deadline exceeded")
}

// preSendErr 请求还没发出去就失败（DNS/拨号/TLS 握手/代理连接）：
// 服务器不可能已执行，换线路重发安全。其余错误请求可能已到服务器。
func preSendErr(err error) bool {
	var dnsErr *net.DNSError
	if errors.As(err, &dnsErr) {
		return true
	}
	var opErr *net.OpError
	if errors.As(err, &opErr) && opErr.Op == "dial" {
		return true
	}
	str := err.Error()
	for _, mark := range []string{
		"proxyconnect", "no such host", "connection refused",
		"first record does not look like a TLS handshake",
		"tls: handshake failure", "tls: failed to verify certificate",
		"x509:", "TLS handshake timeout", "dial tcp", "dial udp",
	} {
		if strings.Contains(str, mark) {
			return true
		}
	}
	return false
}

func idempotentMethod(m string) bool {
	switch m {
	case http.MethodGet, http.MethodHead, http.MethodOptions, http.MethodPut, http.MethodDelete:
		return true
	}
	return false
}

// fallbackTransport 多线路出口：代理优先、直连域名兜底。
// 只读请求错峰竞速，写请求串行且不重发可能已送达的请求。
type fallbackTransport struct{}

// 变量形式便于自测注入假线路/假传输。
var (
	routesForFunc    = routesFor
	transportForFunc = func(r netRoute) http.RoundTripper { return transportFor(r) }
	hedgeDelay       = 1200 * time.Millisecond // 竞速错峰：先发线路 1.2 秒没回才发下一条
)

type routeResult struct {
	route netRoute
	resp  *http.Response
	err   error
}

func cloneForRoute(req *http.Request, ctx context.Context) (*http.Request, bool) {
	clone := req.Clone(ctx)
	if req.GetBody != nil {
		body, err := req.GetBody()
		if err != nil {
			return nil, false
		}
		clone.Body = body
	} else if req.Body != nil && req.Body != http.NoBody {
		// 请求体无法重放：只能用原请求发一次（调用方保证只发一条线路时才走这里）
		clone.Body = req.Body
	}
	return clone, true
}

func bodyReplayable(req *http.Request) bool {
	return req.GetBody != nil || req.Body == nil || req.Body == http.NoBody
}

// hedgeWave 只读请求错峰竞速：每隔 hedgeDelay 发下一条线路，先拿到
// 非 502/504 回复的胜出并取消其余；全部失败返回每条原因与最后一个 502/504。
func hedgeWave(req *http.Request, routes []netRoute) (*http.Response, []string, *http.Response) {
	ctx, cancel := context.WithCancel(req.Context())
	defer cancel()
	results := make(chan routeResult, len(routes))
	launched := 0
	launch := func(r netRoute) {
		clone, ok := cloneForRoute(req, ctx)
		if !ok {
			results <- routeResult{route: r, err: errors.New("请求体无法重放")}
			launched++
			return
		}
		launched++
		go func() {
			resp, err := transportForFunc(r).RoundTrip(clone)
			results <- routeResult{route: r, resp: resp, err: err}
		}()
	}
	launch(routes[0])
	timer := time.NewTimer(hedgeDelay)
	defer timer.Stop()
	triedByLabel := map[string]string{}
	var lastResp *http.Response
	received := 0
	for received < len(routes) {
		select {
		case <-timer.C:
			if launched < len(routes) {
				launch(routes[launched])
				timer.Reset(hedgeDelay)
			}
		case res := <-results:
			received++
			if res.err == nil && res.resp.StatusCode != 502 && res.resp.StatusCode != 504 {
				rememberGood(req.URL.Host, res.route.label())
				// 其余在途请求已被 cancel；迟到回复在后台关掉防连接泄漏
				go func(pending int) {
					for i := 0; i < pending; i++ {
						r := <-results
						if r.resp != nil {
							io.Copy(io.Discard, io.LimitReader(r.resp.Body, 1<<20))
							r.resp.Body.Close()
						}
					}
				}(launched - received)
				return res.resp, nil, nil
			}
			if res.err == nil {
				triedByLabel[res.route.label()] = fmt.Sprintf("%s（HTTP %d）", res.route.label(), res.resp.StatusCode)
				if lastResp != nil {
					io.Copy(io.Discard, io.LimitReader(lastResp.Body, 1<<20))
					lastResp.Body.Close()
				}
				lastResp = res.resp
			} else {
				triedByLabel[res.route.label()] = fmt.Sprintf("%s（%s）", res.route.label(), shortNetErr(res.err))
			}
			if received == launched && launched < len(routes) {
				// 已发的都失败了，不等错峰立即发下一条
				launch(routes[launched])
				timer.Reset(hedgeDelay)
			}
		case <-req.Context().Done():
			if lastResp != nil {
				lastResp.Body.Close()
			}
			go func(pending int) {
				for i := 0; i < pending; i++ {
					r := <-results
					if r.resp != nil {
						r.resp.Body.Close()
					}
				}
			}(launched - received)
			return nil, []string{"请求已取消/总超时"}, nil
		}
	}
	var tried []string
	for _, r := range routes {
		if t, ok := triedByLabel[r.label()]; ok {
			tried = append(tried, t)
		}
	}
	return nil, tried, lastResp
}

func (fallbackTransport) RoundTrip(req *http.Request) (*http.Response, error) {
	routes := routesForFunc(req.URL)
	idem := idempotentMethod(req.Method)
	var tried []string
	var lastResp *http.Response
	if idem && len(routes) > 1 && bodyReplayable(req) {
		resp, waveTried, waveResp := hedgeWave(req, routes)
		if resp != nil {
			return resp, nil
		}
		tried = append(tried, waveTried...)
		lastResp = waveResp
	} else {
		// 串行：写请求，或只有一条线路（单线路超时重试一次）
		attempts := len(routes)
		if attempts == 1 {
			attempts = 2
		}
		for i := 0; i < attempts; i++ {
			r := routes[min(i, len(routes)-1)]
			if i > 0 {
				select {
				case <-req.Context().Done():
					return nil, req.Context().Err()
				case <-time.After(400 * time.Millisecond):
				}
				if !bodyReplayable(req) {
					break // 请求体无法重放，不能换线路重试
				}
			}
			clone, _ := cloneForRoute(req, req.Context())
			resp, err := transportForFunc(r).RoundTrip(clone)
			if err == nil && resp.StatusCode != 502 && resp.StatusCode != 504 {
				rememberGood(req.URL.Host, r.label())
				if lastResp != nil {
					lastResp.Body.Close()
				}
				return resp, nil
			}
			if err == nil { // 502/504
				if !idem {
					// 写请求拿到网关错误：可能已在上游执行，不换线路重发防重复
					if lastResp != nil {
						lastResp.Body.Close()
					}
					return resp, nil
				}
				tried = append(tried, fmt.Sprintf("%s（HTTP %d）", r.label(), resp.StatusCode))
				if lastResp != nil {
					io.Copy(io.Discard, io.LimitReader(lastResp.Body, 1<<20))
					lastResp.Body.Close()
				}
				lastResp = resp
				continue
			}
			if req.Context().Err() != nil {
				return nil, err // 用户取消/总超时，不再换线路
			}
			tried = append(tried, fmt.Sprintf("%s（%s）", r.label(), shortNetErr(err)))
			if !idem && !preSendErr(err) {
				msg := "请求可能已到达服务器但没收到回复（线路：" + r.label() + "，" +
					shortNetErr(err) + "），为防重复执行已停止自动换线路，请先刷新核对结果再重试。"
				netStatusMu.Lock()
				netLastErr = msg
				netLastAt = time.Now().Format("15:04:05")
				netStatusMu.Unlock()
				if lastResp != nil {
					lastResp.Body.Close()
				}
				return nil, errors.New(msg)
			}
			if len(routes) == 1 && !isTimeoutErr(err) {
				break // 单线路非超时错误（如拒绝）重试无意义
			}
		}
	}
	if lastResp != nil {
		return lastResp, nil
	}
	msg := "连不上 " + req.URL.Host + "：已试 " + strings.Join(tried, "、") +
		"。请检查代理软件是否开着；开代理就确认系统代理已打开，关代理就确认直连网络正常。"
	netStatusMu.Lock()
	netLastErr = msg
	netLastAt = time.Now().Format("15:04:05")
	netStatusMu.Unlock()
	return nil, errors.New(msg)
}

// netErrText 去掉 Go 自动加的 Get "url": 前缀，界面只看人话。
func netErrText(err error) string {
	var ue *url.Error
	if errors.As(err, &ue) && ue.Err != nil {
		return ue.Err.Error()
	}
	return err.Error()
}

// netClient 全程序统一出口：任务群接口、额度 Cookie 读取都走它。
func netClient(timeout time.Duration) *http.Client {
	return &http.Client{Transport: fallbackTransport{}, Timeout: timeout}
}

// webViewProxyArg 给 WebView2 窗口（额度登录 muse.ai）用的 --proxy-server 值。
// go-webview2 不支持传浏览器参数，靠 WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS 环境变量；
// WebView2 未必自动读系统代理，显式传才稳。无代理时返回空（直连）。
func webViewProxyArg() string {
	if u := envProxyFor("https"); u != nil {
		return u.Scheme + "://" + u.Host // 带协议：socks5 只传 host 会被当 http
	}
	if sys := cachedSystemProxy(); sys.proxy != nil {
		return sys.proxy.Scheme + "://" + sys.proxy.Host
	}
	return ""
}

func applyWebViewProxyEnv() {
	if os.Getenv("WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS") != "" {
		return // 用户自己设过，不覆盖
	}
	if p := webViewProxyArg(); p != "" {
		// 回环地址 Chromium 默认不走代理，本地界面不受影响。
		_ = os.Setenv("WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS", "--proxy-server="+p)
	}
}

// netStatusPayload 给「更多」页看：当前检测到的线路、上次成功/失败。
func netStatusPayload() map[string]any {
	sys := cachedSystemProxy()
	var lines []string
	if u := envProxyFor("https"); u != nil {
		lines = append(lines, "环境变量代理 "+u.Host)
	}
	if sys.proxy != nil {
		lines = append(lines, "系统代理 "+sys.proxy.Host)
	}
	if sys.pacURL != "" && sys.proxy == nil {
		lines = append(lines, "系统 PAC 自动代理（程序不执行 PAC 脚本，按直连多线路走；如连不上请在代理软件里开系统代理）")
	}
	lines = append(lines, "直连域名（电脑服务器本机回环永远直连）")
	netStatusMu.Lock()
	defer netStatusMu.Unlock()
	return map[string]any{
		"ok": true, "routes": lines,
		"lastOk": netLastOK, "lastErr": netLastErr, "lastAt": netLastAt,
	}
}
