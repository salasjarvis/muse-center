package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"math"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"
)

// 额度真实读取：
// 方案一（优先）：每账号独立 WebView2 数据目录打开 muse.ai 登录，
//   go-webview2 高层接口无法读取 Cookie（底层只有 CookieManager 的 vtbl 桩，
//   无 CookieManager/CookieList 类型与封装），因此不读 Cookie，改为在该账号
//   窗口内以同源 fetch 调接口（登录 Cookie 由 WebView2 自动携带，含 HttpOnly），
//   结果经 Bind 回传本机进程。Cookie 不离开该账号的 WebView2 配置目录。
// 方案二（兜底）：用户在本机浏览器登录后粘贴 Cookie，本机保存（0600），
//   只发往 muse.ai，不上传任务群服务器、不写日志、界面不回显。

var museOrigin = "https://muse.ai"

const defaultSubActionID = "40e0249eeae158685b6a8d0c3b203f53dd4f2c7d63"

var discoveredActionID string
var actionMu sync.Mutex

type QuotaResult struct {
	PlanLabel        string   `json:"planLabel"`
	ValueLabel       string   `json:"valueLabel"`
	Subtext          string   `json:"subtext,omitempty"`
	State            string   `json:"state,omitempty"`
	QuotaStatus      string   `json:"quotaStatus,omitempty"`
	PercentUsed      *float64 `json:"percentUsed,omitempty"`
	PercentRemaining *float64 `json:"percentRemaining,omitempty"`
	ResetsAtMs       int64    `json:"resetsAtMs,omitempty"`
	TopupLabel       string   `json:"topupLabel,omitempty"`
	TopupValue       string   `json:"topupValue,omitempty"`
	TopupBalance     *float64 `json:"topupBalance,omitempty"`
	TopupTotal       *float64 `json:"topupTotal,omitempty"`
	TopupUsedPercent *float64 `json:"topupUsedPercent,omitempty"`
	Source           string   `json:"source"` // webview / cookie
	ReadAt           string   `json:"readAt"`
}

type quotaAccount struct {
	ID        string       `json:"id"`
	Name      string       `json:"name"`
	Cookie    string       `json:"cookie,omitempty"` // 只存本机文件，API 永不回传
	CreatedAt string       `json:"createdAt"`
	Last      *QuotaResult `json:"last,omitempty"`
	LastError string       `json:"lastError,omitempty"`
}

type quotaStore struct {
	Accounts []*quotaAccount `json:"accounts"`
}

var (
	quotaMu     sync.Mutex
	quotaData   quotaStore
	quotaJobMu  sync.Mutex
	quotaJob    = quotaJobState{State: "idle"}
	quotaCancel context.CancelFunc
)

type quotaJobState struct {
	State     string `json:"state"` // idle/running/done/cancelled
	Total     int    `json:"total"`
	Done      int    `json:"done"`
	Current   string `json:"current,omitempty"`
	CurrentID string `json:"currentId,omitempty"`
	Attempt   int    `json:"attempt,omitempty"` // 1..3（首次+重试2次）
	Success   int    `json:"success"`
	Failed    int    `json:"failed"`
	Message   string `json:"message,omitempty"`
	StartedAt string `json:"startedAt,omitempty"`
	EndedAt   string `json:"endedAt,omitempty"`
}

func quotaDir() string {
	base, err := os.UserConfigDir()
	if err != nil || base == "" {
		base = dir
	}
	d := filepath.Join(base, "MuseCenterPC")
	_ = os.MkdirAll(d, 0700)
	return d
}
func quotaFilePath() string { return filepath.Join(quotaDir(), "quota-accounts.json") }
func quotaProfileDir(id string) string {
	return filepath.Join(quotaDir(), "profiles", id)
}

func loadQuotaAccounts() {
	quotaMu.Lock()
	defer quotaMu.Unlock()
	b, err := os.ReadFile(quotaFilePath())
	if err == nil {
		_ = json.Unmarshal(b, &quotaData)
	}
	if quotaData.Accounts == nil {
		quotaData.Accounts = []*quotaAccount{}
	}
}

// 调用方须持有 quotaMu。原子写 + 0600。
func saveQuotaAccountsLocked() error {
	b, err := json.MarshalIndent(quotaData, "", "  ")
	if err != nil {
		return err
	}
	tmp := quotaFilePath() + ".tmp"
	if err := os.WriteFile(tmp, b, 0600); err != nil {
		return err
	}
	_ = os.Chmod(tmp, 0600)
	return os.Rename(tmp, quotaFilePath())
}

func findAccountLocked(id string) *quotaAccount {
	for _, a := range quotaData.Accounts {
		if a.ID == id {
			return a
		}
	}
	return nil
}

func newAccountID() string {
	buf := make([]byte, 6)
	_, _ = rand.Read(buf)
	return fmt.Sprintf("%d-%s", time.Now().Unix(), hex.EncodeToString(buf))
}

// ---------- 接口查询（Cookie 方案） ----------

type quotaError struct {
	msg       string
	retryable bool
}

func (e *quotaError) Error() string { return e.msg }

func museHeaders(req *http.Request, cookie string) {
	req.Header.Set("Cookie", cookie)
	req.Header.Set("Origin", museOrigin)
	req.Header.Set("Referer", museOrigin+"/")
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36")
	req.Header.Set("sec-ch-ua", `"Chromium";v="136", "Google Chrome";v="136", "Not.A/Brand";v="99"`)
	req.Header.Set("sec-ch-ua-mobile", "?0")
	req.Header.Set("sec-ch-ua-platform", `"Windows"`)
	req.Header.Set("sec-fetch-site", "same-origin")
	req.Header.Set("sec-fetch-mode", "cors")
	req.Header.Set("sec-fetch-dest", "empty")
}

func looksLikeWAF(body string) bool {
	t := strings.TrimSpace(body)
	low := strings.ToLower(t)
	return strings.HasPrefix(t, "<") || strings.Contains(low, "just a moment") ||
		strings.Contains(low, "cloudflare") || strings.Contains(low, "attention required")
}

func authCheckHTTP(ctx context.Context, client *http.Client, cookie string) error {
	req, _ := http.NewRequestWithContext(ctx, "POST", museOrigin+"/api/auth/check", strings.NewReader("{}"))
	museHeaders(req, cookie)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json")
	resp, err := client.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return &quotaError{"已取消", false}
		}
		return &quotaError{"鉴权请求失败（网络）：" + netErrText(err), true}
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if resp.StatusCode == 401 {
		return &quotaError{"登录已过期（401），请重新登录或更新 Cookie", false}
	}
	if resp.StatusCode == 403 {
		if looksLikeWAF(string(body)) {
			return &quotaError{"被站点风控拦截（403），请改用窗口登录读取或稍后再试", false}
		}
		return &quotaError{"登录已过期（403），请重新登录或更新 Cookie", false}
	}
	if resp.StatusCode == 429 || resp.StatusCode >= 500 {
		return &quotaError{fmt.Sprintf("鉴权接口暂时不可用（HTTP %d）", resp.StatusCode), true}
	}
	var v struct {
		OK *bool `json:"ok"`
	}
	if json.Unmarshal(body, &v) == nil && v.OK != nil {
		if *v.OK {
			return nil
		}
		return &quotaError{"未登录（会话无效），请重新登录或更新 Cookie", false}
	}
	return &quotaError{"鉴权响应无法解析（HTTP " + fmt.Sprint(resp.StatusCode) + "）", true}
}

func postSubActionHTTP(ctx context.Context, client *http.Client, cookie, actionID string) (string, error) {
	req, _ := http.NewRequestWithContext(ctx, "POST", museOrigin+"/", strings.NewReader(`[{"includeAgreement":true}]`))
	museHeaders(req, cookie)
	req.Header.Set("Accept", "text/x-component")
	req.Header.Set("Content-Type", "text/plain;charset=UTF-8")
	req.Header.Set("next-action", actionID)
	resp, err := client.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return "", &quotaError{"已取消", false}
		}
		return "", &quotaError{"额度接口请求失败（网络）：" + netErrText(err), true}
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if resp.StatusCode == 401 || resp.StatusCode == 403 {
		return "", &quotaError{fmt.Sprintf("登录已过期或被拦截（HTTP %d），请重新登录或更新 Cookie", resp.StatusCode), false}
	}
	if resp.StatusCode == 429 || resp.StatusCode >= 500 {
		return "", &quotaError{fmt.Sprintf("额度接口暂时不可用（HTTP %d）", resp.StatusCode), true}
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", &quotaError{fmt.Sprintf("额度接口返回 HTTP %d", resp.StatusCode), true}
	}
	return string(body), nil
}

var scriptPathRe = regexp.MustCompile(`/_next/static/[^"']+\.js`)

func extractActionID(js string) string {
	pos := strings.Index(js, "fetchSubscriptionAction")
	if pos < 0 {
		return ""
	}
	start := pos - 220
	if start < 0 {
		start = 0
	}
	slice := js[start:pos]
	if idx := strings.LastIndex(slice, "createServerReference"); idx >= 0 {
		slice = slice[idx:]
	}
	parts := strings.Split(slice, `"`)
	for i := len(parts) - 1; i >= 0; i-- {
		p := parts[i]
		if len(p) >= 32 && len(p) <= 64 && isHex(p) {
			return p
		}
	}
	return ""
}
func isHex(s string) bool {
	for _, c := range s {
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F') {
			return false
		}
	}
	return len(s) > 0
}

// 接口改版时从首页脚本重新发现 next-action id（与参考实现一致）。
func discoverActionID(ctx context.Context, client *http.Client, cookie string) string {
	req, _ := http.NewRequestWithContext(ctx, "GET", museOrigin+"/", nil)
	museHeaders(req, cookie)
	resp, err := client.Do(req)
	if err != nil {
		return ""
	}
	html, _ := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	resp.Body.Close()
	seen := map[string]bool{}
	count := 0
	for _, p := range scriptPathRe.FindAllString(string(html), -1) {
		if seen[p] || count >= 12 {
			continue
		}
		seen[p] = true
		count++
		r2, _ := http.NewRequestWithContext(ctx, "GET", museOrigin+p, nil)
		museHeaders(r2, cookie)
		resp2, err := client.Do(r2)
		if err != nil {
			continue
		}
		js, _ := io.ReadAll(io.LimitReader(resp2.Body, 8<<20))
		resp2.Body.Close()
		if id := extractActionID(string(js)); id != "" {
			return id
		}
	}
	return ""
}

func currentActionID() string {
	actionMu.Lock()
	defer actionMu.Unlock()
	if discoveredActionID != "" {
		return discoveredActionID
	}
	return defaultSubActionID
}

func fetchQuotaByCookie(ctx context.Context, cookie string) (*QuotaResult, error) {
	client := netClient(30 * time.Second) // 代理/直连自动互切，见 net.go
	if err := authCheckHTTP(ctx, client, cookie); err != nil {
		return nil, err
	}
	actionID := currentActionID()
	body, err := postSubActionHTTP(ctx, client, cookie, actionID)
	if err != nil {
		return nil, err
	}
	if res := parseSubscriptionResponse(body); res != nil {
		res.Source = "cookie"
		res.ReadAt = time.Now().Format("2006-01-02 15:04:05")
		return res, nil
	}
	// 解析不到：可能 next-action 已改版，重新发现后重试一次。
	if fresh := discoverActionID(ctx, client, cookie); fresh != "" && fresh != actionID {
		actionMu.Lock()
		discoveredActionID = fresh
		actionMu.Unlock()
		body, err = postSubActionHTTP(ctx, client, cookie, fresh)
		if err != nil {
			return nil, err
		}
		if res := parseSubscriptionResponse(body); res != nil {
			res.Source = "cookie"
			res.ReadAt = time.Now().Format("2006-01-02 15:04:05")
			return res, nil
		}
	}
	return nil, &quotaError{"已登录，但额度响应里没找到 subscription.usage（接口可能已改版）", true}
}

// ---------- WebView2 窗口方案（子进程） ----------

type webviewQuotaPayload struct {
	OK           bool   `json:"ok"`
	Code         string `json:"code,omitempty"` // auth/network/action/user_closed
	Msg          string `json:"msg,omitempty"`
	ActionStatus int    `json:"actionStatus,omitempty"`
	Body         string `json:"body,omitempty"`
}

// 在子进程里运行：打开该账号独立数据目录的窗口，登录后同源查询，结果写文件。
func runQuotaWebViewChild(accountID, name, resultPath string) {
	payload := webviewQuotaPayload{OK: false, Code: "user_closed", Msg: "窗口已关闭，未完成登录或读取"}
	if runtime.GOOS == "windows" {
		if p, err := openQuotaWindow(accountID, name, quotaProfileDir(accountID)); err == nil && p != nil {
			payload = *p
		} else if err != nil {
			payload = webviewQuotaPayload{OK: false, Code: "webview", Msg: err.Error()}
		}
	} else {
		payload = webviewQuotaPayload{OK: false, Code: "webview", Msg: "窗口登录只在 Windows 电脑版可用，请改用粘贴 Cookie"}
	}
	b, _ := json.Marshal(payload)
	tmp := resultPath + ".tmp"
	if os.WriteFile(tmp, b, 0600) == nil {
		_ = os.Rename(tmp, resultPath)
	}
}

func fetchQuotaByWebView(ctx context.Context, acc *quotaAccount) (*QuotaResult, error) {
	if runtime.GOOS != "windows" {
		return nil, &quotaError{"窗口登录只在 Windows 电脑版可用，请为该账号粘贴 Cookie", false}
	}
	exe, err := os.Executable()
	if err != nil {
		return nil, &quotaError{"找不到程序自身路径：" + err.Error(), false}
	}
	f, err := os.CreateTemp(quotaDir(), "quota-result-*.json")
	if err != nil {
		return nil, &quotaError{"创建临时结果文件失败：" + err.Error(), false}
	}
	resultPath := f.Name()
	f.Close()
	os.Remove(resultPath)
	defer os.Remove(resultPath)

	// 已登录时几秒内自动关闭；未登录给足登录时间，取消按钮可随时终止。
	runCtx, cancel := context.WithTimeout(ctx, 240*time.Second)
	defer cancel()
	cmd := exec.CommandContext(runCtx, exe, "--quota-webview", acc.ID, acc.Name, resultPath)
	cmd.Dir = dir
	if p := webViewProxyArg(); p != "" {
		cmd.Env = append(os.Environ(), "WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS=--proxy-server="+p)
	}
	if err := cmd.Run(); err != nil {
		if ctx.Err() != nil {
			return nil, &quotaError{"已取消", false}
		}
		if runCtx.Err() == context.DeadlineExceeded {
			return nil, &quotaError{"窗口等待超时（4 分钟未完成登录/读取），可单个重试或改用粘贴 Cookie", false}
		}
		// 子进程异常退出但可能已写结果文件，继续尝试读。
	}
	b, err := os.ReadFile(resultPath)
	if err != nil {
		if ctx.Err() != nil {
			return nil, &quotaError{"已取消", false}
		}
		return nil, &quotaError{"登录窗口已关闭，未读到额度（未登录完成或 WebView2 不可用），可重试或改用粘贴 Cookie", false}
	}
	var p webviewQuotaPayload
	if json.Unmarshal(b, &p) != nil {
		return nil, &quotaError{"登录窗口返回结果无法解析", true}
	}
	if !p.OK {
		retryable := p.Code == "network" || p.Code == "action"
		msg := p.Msg
		if msg == "" {
			msg = "窗口读取失败"
		}
		return nil, &quotaError{msg, retryable}
	}
	res := parseSubscriptionResponse(p.Body)
	if res == nil {
		return nil, &quotaError{"窗口已登录，但额度响应里没找到 subscription.usage（接口可能已改版）", true}
	}
	res.Source = "webview"
	res.ReadAt = time.Now().Format("2006-01-02 15:04:05")
	return res, nil
}

// ---------- 响应解析（与参考实现 map_muse_subscription_value 对齐） ----------

func parseSubscriptionResponse(body string) *QuotaResult {
	for _, line := range strings.Split(body, "\n") {
		line = strings.TrimSpace(line)
		idx := strings.IndexAny(line, "{[")
		if idx < 0 {
			continue
		}
		var v any
		if json.Unmarshal([]byte(line[idx:]), &v) == nil {
			if res := findSubscription(v, 0); res != nil {
				return res
			}
		}
	}
	return nil
}

func findSubscription(v any, depth int) *QuotaResult {
	if depth > 4 {
		return nil
	}
	if res := mapSubscription(v); res != nil {
		return res
	}
	switch t := v.(type) {
	case map[string]any:
		for _, child := range t {
			if res := findSubscription(child, depth+1); res != nil {
				return res
			}
		}
	case []any:
		for _, child := range t {
			if res := findSubscription(child, depth+1); res != nil {
				return res
			}
		}
	}
	return nil
}

func getStr(m map[string]any, keys ...string) string {
	for _, k := range keys {
		if s, ok := m[k].(string); ok && strings.TrimSpace(s) != "" {
			return strings.TrimSpace(s)
		}
	}
	return ""
}
func getNum(m map[string]any, keys ...string) *float64 {
	for _, k := range keys {
		if f, ok := m[k].(float64); ok && !math.IsNaN(f) && !math.IsInf(f, 0) {
			v := f
			return &v
		}
	}
	return nil
}

func mapSubscription(v any) *QuotaResult {
	node, ok := v.(map[string]any)
	if !ok {
		return nil
	}
	s := node
	if sub, ok := node["subscription"].(map[string]any); ok {
		if _, has := sub["usage"]; has {
			s = sub
		}
	}
	u, ok := s["usage"].(map[string]any)
	if !ok {
		return nil
	}
	hasKey := false
	for _, k := range []string{"state", "percentUsed", "percent_used", "quotaStatus", "quota_status"} {
		if _, has := u[k]; has {
			hasKey = true
		}
	}
	if !hasKey {
		return nil
	}
	res := &QuotaResult{
		State:       getStr(u, "state"),
		QuotaStatus: getStr(u, "quotaStatus", "quota_status"),
	}
	subType := getStr(s, "subscriptionType", "subscription_type")
	tierName := ""
	if tier, ok := s["tier"].(map[string]any); ok {
		tierName = getStr(tier, "name")
	}
	res.PlanLabel = getStr(s, "usageRowLabel", "usage_row_label")
	if res.PlanLabel == "" {
		res.PlanLabel = tierName
	}
	if res.PlanLabel == "" {
		switch subType {
		case "PAID":
			res.PlanLabel = "订阅版"
		case "COMPLIMENTARY":
			res.PlanLabel = "赠送版"
		case "FREE":
			res.PlanLabel = "免费版"
		default:
			res.PlanLabel = "基础额度"
		}
	}
	if res.State != "UNLIMITED" {
		if p := getNum(u, "percentUsed", "percent_used"); p != nil {
			used := math.Round(math.Max(0, math.Min(100, *p))*10) / 10
			rem := math.Round((100-used)*10) / 10
			res.PercentUsed = &used
			res.PercentRemaining = &rem
		} else if res.QuotaStatus == "DEPLETED" {
			used, rem := 100.0, 0.0
			res.PercentUsed = &used
			res.PercentRemaining = &rem
		}
	}
	res.ValueLabel = getStr(s, "usageRowValueLabel", "usage_row_value_label")
	if res.ValueLabel == "" {
		switch {
		case res.State == "UNLIMITED":
			res.ValueLabel = "无限额度"
		case res.PercentUsed != nil:
			res.ValueLabel = fmt.Sprintf("已使用 %s%%", trimNum(*res.PercentUsed))
		case res.QuotaStatus == "DEPLETED":
			res.ValueLabel = "已用尽"
		case res.QuotaStatus == "LOW":
			res.ValueLabel = "额度偏低"
		default:
			res.ValueLabel = "额度充足"
		}
	}
	res.Subtext = getStr(s, "statusSubtitle", "status_subtitle", "usageRowFooter", "usage_row_footer")
	if ts := getNum(u, "resetsAt", "resets_at"); ts != nil && *ts > 1e9 {
		if *ts > 1e11 {
			res.ResetsAtMs = int64(*ts)
		} else {
			res.ResetsAtMs = int64(*ts * 1000)
		}
	}
	res.TopupBalance = getNum(s, "topupBalance", "topup_balance")
	res.TopupTotal = getNum(s, "topupTotal", "topup_total")
	topupVal := getStr(s, "topupRowValueLabel", "topup_row_value_label")
	if topupVal != "" || (res.TopupTotal != nil && *res.TopupTotal > 0) {
		res.TopupLabel = getStr(s, "topupRowLabel", "topup_row_label")
		if res.TopupLabel == "" {
			res.TopupLabel = "额外的使用额度"
		}
		if res.TopupTotal != nil && *res.TopupTotal > 0 && res.TopupBalance != nil {
			pct := math.Round(math.Max(0, math.Min(100, (*res.TopupTotal-*res.TopupBalance) / *res.TopupTotal * 100))*10) / 10
			res.TopupUsedPercent = &pct
		}
		res.TopupValue = topupVal
		if res.TopupValue == "" && res.TopupUsedPercent != nil {
			res.TopupValue = fmt.Sprintf("已使用 %s%%", trimNum(*res.TopupUsedPercent))
		}
	}
	return res
}

func trimNum(f float64) string {
	if f == math.Trunc(f) {
		return fmt.Sprintf("%.0f", f)
	}
	return fmt.Sprintf("%.1f", f)
}

// ---------- Cookie 输入清洗 ----------

func normalizeCookie(raw string) (string, error) {
	s := strings.TrimSpace(raw)
	if s == "" {
		return "", fmt.Errorf("Cookie 为空")
	}
	// 支持直接粘贴整段请求头：只取 Cookie: 那一行。
	if strings.Contains(s, "\n") {
		for _, line := range strings.Split(s, "\n") {
			t := strings.TrimSpace(line)
			if strings.HasPrefix(strings.ToLower(t), "cookie:") {
				s = strings.TrimSpace(t[len("cookie:"):])
				break
			}
		}
	}
	if strings.HasPrefix(strings.ToLower(s), "cookie:") {
		s = strings.TrimSpace(s[len("cookie:"):])
	}
	s = strings.ReplaceAll(s, "\r", " ")
	s = strings.ReplaceAll(s, "\n", " ")
	parts := []string{}
	for _, p := range strings.Split(s, ";") {
		p = strings.TrimSpace(p)
		if p == "" {
			continue
		}
		if !strings.Contains(p, "=") {
			continue
		}
		parts = append(parts, p)
	}
	joined := strings.Join(parts, "; ")
	if len(joined) < 20 || len(parts) == 0 {
		return "", fmt.Errorf("不像有效的 Cookie（应为 name=value; name2=value2 形式），请复制请求头里的整行 Cookie")
	}
	if strings.ContainsAny(joined, "\r\n") {
		return "", fmt.Errorf("Cookie 含换行，已拒绝")
	}
	return joined, nil
}

// ---------- 一键更新任务（串行 / 进度 / 取消 / 重试2次） ----------

func quotaJobSnapshot() quotaJobState {
	quotaJobMu.Lock()
	defer quotaJobMu.Unlock()
	return quotaJob
}
func setQuotaJob(fn func(*quotaJobState)) {
	quotaJobMu.Lock()
	fn(&quotaJob)
	quotaJobMu.Unlock()
}

func startQuotaUpdate(ids []string, forceSource string) error {
	quotaJobMu.Lock()
	if quotaJob.State == "running" {
		quotaJobMu.Unlock()
		return fmt.Errorf("正在更新中，请等完成或先取消")
	}
	ctx, cancel := context.WithCancel(context.Background())
	quotaCancel = cancel
	quotaJob = quotaJobState{State: "running", StartedAt: time.Now().Format("15:04:05"), Message: "准备中"}
	quotaJobMu.Unlock()

	quotaMu.Lock()
	targets := []*quotaAccount{}
	if len(ids) == 0 {
		targets = append(targets, quotaData.Accounts...)
	} else {
		for _, id := range ids {
			if a := findAccountLocked(id); a != nil {
				targets = append(targets, a)
			}
		}
	}
	// 复制快照，任务期间账号管理被锁定，不会并发改。
	snap := make([]quotaAccount, len(targets))
	for i, a := range targets {
		snap[i] = *a
	}
	quotaMu.Unlock()

	if len(snap) == 0 {
		cancel()
		setQuotaJob(func(j *quotaJobState) {
			j.State = "done"
			j.Message = "还没有账号，请先添加账号"
			j.EndedAt = time.Now().Format("15:04:05")
		})
		return fmt.Errorf("还没有账号，请先添加账号")
	}
	setQuotaJob(func(j *quotaJobState) { j.Total = len(snap) })
	go runQuotaUpdate(ctx, snap, forceSource)
	return nil
}

func runQuotaUpdate(ctx context.Context, targets []quotaAccount, forceSource string) {
	success, failed := 0, 0
	for i := range targets {
		acc := targets[i]
		if ctx.Err() != nil {
			break
		}
		var res *QuotaResult
		var lastErr error
		for attempt := 1; attempt <= 3; attempt++ { // 首次 + 重试2次
			setQuotaJob(func(j *quotaJobState) {
				j.Current = acc.Name
				j.CurrentID = acc.ID
				j.Attempt = attempt
				j.Done = i
				if attempt == 1 {
					j.Message = fmt.Sprintf("正在读取 %s（%d/%d）", acc.Name, i+1, len(targets))
				} else {
					j.Message = fmt.Sprintf("%s 读取失败，正在重试 %d/2", acc.Name, attempt-1)
				}
			})
			res, lastErr = fetchOneQuota(ctx, &acc, forceSource)
			if lastErr == nil {
				break
			}
			if ctx.Err() != nil {
				break
			}
			qe, ok := lastErr.(*quotaError)
			if !ok || !qe.retryable || attempt == 3 {
				break
			}
			select {
			case <-ctx.Done():
			case <-time.After(time.Duration(attempt) * 1200 * time.Millisecond):
			}
		}
		quotaMu.Lock()
		if a := findAccountLocked(acc.ID); a != nil {
			if lastErr == nil && res != nil {
				a.Last = res
				a.LastError = ""
			} else if lastErr != nil {
				a.LastError = lastErr.Error() // 保留上次真实读数，失败原因单独明示
			}
			_ = saveQuotaAccountsLocked()
		}
		quotaMu.Unlock()
		if lastErr == nil {
			success++
		} else if ctx.Err() == nil {
			failed++
		}
		setQuotaJob(func(j *quotaJobState) {
			j.Done = i + 1
			j.Success = success
			j.Failed = failed
		})
	}
	cancelled := ctx.Err() != nil
	setQuotaJob(func(j *quotaJobState) {
		j.Current = ""
		j.CurrentID = ""
		j.Attempt = 0
		j.EndedAt = time.Now().Format("15:04:05")
		if cancelled {
			j.State = "cancelled"
			j.Message = fmt.Sprintf("已取消：成功 %d 个，失败 %d 个，未读的账号不计入总额", success, failed)
		} else {
			j.State = "done"
			j.Message = fmt.Sprintf("更新完成：成功 %d 个，失败 %d 个（总额只算真实读到的）", success, failed)
		}
	})
}

func fetchOneQuota(ctx context.Context, acc *quotaAccount, forceSource string) (*QuotaResult, error) {
	useCookie := acc.Cookie != ""
	if forceSource == "cookie" {
		useCookie = true
	} else if forceSource == "webview" {
		useCookie = false
	}
	if useCookie {
		if acc.Cookie == "" {
			return nil, &quotaError{"该账号还没保存 Cookie，请先粘贴 Cookie 或用窗口登录", false}
		}
		return fetchQuotaByCookie(ctx, acc.Cookie)
	}
	return fetchQuotaByWebView(ctx, acc)
}

// ---------- HTTP 接口（只在本机 127.0.0.1 服务上） ----------

type quotaAccountView struct {
	ID         string       `json:"id"`
	Name       string       `json:"name"`
	HasCookie  bool         `json:"hasCookie"`
	HasProfile bool         `json:"hasProfile"`
	Last       *QuotaResult `json:"last,omitempty"`
	LastError  string       `json:"lastError,omitempty"`
}

func quotaStatusPayload() map[string]any {
	quotaMu.Lock()
	views := []quotaAccountView{}
	readCount := 0
	remainingSum := 0.0
	percentCount := 0
	unlimitedCount := 0
	for _, a := range quotaData.Accounts {
		_, statErr := os.Stat(quotaProfileDir(a.ID))
		views = append(views, quotaAccountView{
			ID: a.ID, Name: a.Name, HasCookie: a.Cookie != "",
			HasProfile: statErr == nil, Last: a.Last, LastError: a.LastError,
		})
		if a.Last != nil {
			readCount++
			if a.Last.State == "UNLIMITED" {
				unlimitedCount++
			} else if a.Last.PercentRemaining != nil {
				remainingSum += *a.Last.PercentRemaining
				percentCount++
			}
		}
	}
	total := len(quotaData.Accounts)
	quotaMu.Unlock()
	avg := 0.0
	if percentCount > 0 {
		avg = math.Round(remainingSum/float64(percentCount)*10) / 10
	}
	return map[string]any{
		"ok": true, "accounts": views, "job": quotaJobSnapshot(),
		"totals": map[string]any{
			"accounts": total, "read": readCount, "percentCount": percentCount,
			"unlimited":    unlimitedCount,
			"remainingSum": math.Round(remainingSum*10) / 10, "remainingAvg": avg,
		},
		"storePath": quotaFilePath(),
		"windows":   runtime.GOOS == "windows",
	}
}

func quotaHandler(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	enc := json.NewEncoder(w)
	running := quotaJobSnapshot().State == "running"

	switch r.URL.Path {
	case "/api/quota/status":
		enc.Encode(quotaStatusPayload())
	case "/api/quota/accounts":
		if r.Method != "POST" {
			enc.Encode(map[string]any{"ok": false, "msg": "只支持 POST"})
			return
		}
		if running {
			enc.Encode(map[string]any{"ok": false, "msg": "正在更新额度，账号管理暂时锁定，请等完成或取消"})
			return
		}
		var req struct {
			Op     string `json:"op"` // add/delete/set_cookie/clear_cookie
			ID     string `json:"id"`
			Name   string `json:"name"`
			Cookie string `json:"cookie"`
		}
		_ = json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&req)
		quotaMu.Lock()
		defer quotaMu.Unlock()
		switch req.Op {
		case "add":
			name := strings.TrimSpace(req.Name)
			if name == "" {
				enc.Encode(map[string]any{"ok": false, "msg": "请填账号名（如 Jarvis / 颜良 / 小号1）"})
				return
			}
			for _, a := range quotaData.Accounts {
				if a.Name == name {
					enc.Encode(map[string]any{"ok": false, "msg": "已有同名账号"})
					return
				}
			}
			quotaData.Accounts = append(quotaData.Accounts, &quotaAccount{
				ID: newAccountID(), Name: name,
				CreatedAt: time.Now().Format("2006-01-02 15:04:05"),
			})
		case "delete":
			idx := -1
			for i, a := range quotaData.Accounts {
				if a.ID == req.ID {
					idx = i
				}
			}
			if idx < 0 {
				enc.Encode(map[string]any{"ok": false, "msg": "账号不存在"})
				return
			}
			quotaData.Accounts = append(quotaData.Accounts[:idx], quotaData.Accounts[idx+1:]...)
			// 同步删除该账号独立登录目录与 Cookie（Cookie 随账号记录一起删）。
			_ = os.RemoveAll(quotaProfileDir(req.ID))
		case "set_cookie":
			a := findAccountLocked(req.ID)
			if a == nil {
				enc.Encode(map[string]any{"ok": false, "msg": "账号不存在"})
				return
			}
			ck, err := normalizeCookie(req.Cookie)
			if err != nil {
				enc.Encode(map[string]any{"ok": false, "msg": err.Error()})
				return
			}
			a.Cookie = ck // 不记日志、不回显
		case "clear_cookie":
			a := findAccountLocked(req.ID)
			if a == nil {
				enc.Encode(map[string]any{"ok": false, "msg": "账号不存在"})
				return
			}
			a.Cookie = ""
		default:
			enc.Encode(map[string]any{"ok": false, "msg": "未知操作"})
			return
		}
		sort.SliceStable(quotaData.Accounts, func(i, j int) bool {
			return quotaData.Accounts[i].CreatedAt < quotaData.Accounts[j].CreatedAt
		})
		if err := saveQuotaAccountsLocked(); err != nil {
			enc.Encode(map[string]any{"ok": false, "msg": "保存失败：" + err.Error()})
			return
		}
		enc.Encode(map[string]any{"ok": true})
	case "/api/quota/update":
		var req struct {
			IDs    []string `json:"ids"`
			Source string   `json:"source"` // ""/cookie/webview
		}
		_ = json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&req)
		if err := startQuotaUpdate(req.IDs, req.Source); err != nil {
			enc.Encode(map[string]any{"ok": false, "msg": err.Error()})
			return
		}
		enc.Encode(map[string]any{"ok": true})
	case "/api/quota/cancel":
		quotaJobMu.Lock()
		cancel := quotaCancel
		quotaJobMu.Unlock()
		if cancel != nil {
			cancel()
		}
		enc.Encode(map[string]any{"ok": true})
	default:
		enc.Encode(map[string]any{"ok": false, "msg": "未知接口"})
	}
}
