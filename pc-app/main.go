package main

import (
	"bytes"
	_ "embed"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const version = "1.3.2"

// 只用电脑服务器（已去掉 Cloudflare 线路/限额/令牌入口）：
// 本机回环优先（电脑版与电脑服务器在同一台电脑，端口 18767 起自动避让），
// 本机没开时走电脑服务器的 Funnel 公网地址。
// 在线更新例外：双清单（电脑服务器 + 兜底直链 updates-muse-center-pc.json）
// 都查取最高版，见 update.go；其余业务不走直链。
const funnelBase = "https://你的服务器地址.example.com"

var (
	serverMu     sync.Mutex
	serverBase   string // 当前电脑服务器根地址（无尾斜杠）
	serverBaseAt time.Time
)

// discoverServerBase 探测本机电脑服务器：逐个端口问 /health（只回 ok/score），
// 找到就记 30 秒；都找不到返回 Funnel 地址。
func discoverServerBase() string {
	serverMu.Lock()
	if serverBase != "" && time.Since(serverBaseAt) < 30*time.Second {
		b := serverBase
		serverMu.Unlock()
		return b
	}
	serverMu.Unlock()
	client := &http.Client{Transport: &http.Transport{Proxy: nil}, Timeout: 350 * time.Millisecond}
	for port := 18767; port <= 18785; port++ {
		base := fmt.Sprintf("http://127.0.0.1:%d", port)
		resp, err := client.Get(base + "/health")
		if err != nil {
			continue
		}
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
		resp.Body.Close()
		if resp.StatusCode == 200 && strings.Contains(string(body), `"ok"`) {
			serverMu.Lock()
			serverBase, serverBaseAt = base, time.Now()
			serverMu.Unlock()
			return base
		}
	}
	serverMu.Lock()
	serverBase, serverBaseAt = funnelBase, time.Now()
	serverMu.Unlock()
	return funnelBase
}

func forgetServerBase() {
	serverMu.Lock()
	serverBase, serverBaseAt = "", time.Time{}
	serverMu.Unlock()
}

//go:embed ui.html
var uiHTML string

var dir string
var token string

func tokenPath() string { return filepath.Join(dir, "center-config.json") }
func loadToken() {
	b, err := os.ReadFile(tokenPath())
	if err == nil {
		var c struct {
			Token      string          `json:"token"`
			Authorized map[string]bool `json:"authorized"`
		}
		_ = json.Unmarshal(b, &c)
		token = c.Token
		if c.Authorized != nil {
			authorized = c.Authorized
		}
	}
}
func saveConfig() {
	b, _ := json.Marshal(map[string]any{"token": token, "authorized": authorized})
	_ = os.WriteFile(tokenPath(), b, 0600)
}
func saveToken() { saveConfig() }

func main() {
	applyWebViewProxyEnv() // 额度登录窗口也走代理（见 net.go）
	exe, _ := os.Executable()
	dir = filepath.Dir(exe)
	// 额度窗口子进程：每账号独立 WebView2 数据目录登录并读取，写结果文件后退出。
	if len(os.Args) >= 5 && os.Args[1] == "--quota-webview" {
		runQuotaWebViewChild(os.Args[2], os.Args[3], os.Args[4])
		return
	}
	if len(os.Args) >= 6 && os.Args[1] == "--quad-webview" {
		runQuadWebViewChild(os.Args[2], os.Args[3], os.Args[4], os.Args[5])
		return
	}
	loadToken()
	loadUpdateState()
	loadQuotaAccounts()
	loadQuad()
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		fmt.Fprint(w, uiHTML)
	})
	mux.HandleFunc("/api/update/", updateHandler)
	mux.HandleFunc("/api/net/status", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(netStatusPayload())
	})
	mux.HandleFunc("/api/token", func(w http.ResponseWriter, r *http.Request) {
		if r.Method == "POST" {
			var req struct {
				Token string `json:"token"`
			}
			_ = json.NewDecoder(r.Body).Decode(&req)
			token = strings.TrimSpace(req.Token)
			saveToken()
		}
		w.Header().Set("Content-Type", "application/json")
		fmt.Fprintf(w, `{"ok":true,"hasToken":%v,"version":%q,"server":"电脑服务器","serverBase":%q}`, token != "", version, discoverServerBase())
	})
	mux.HandleFunc("/api/quota/status", quotaHandler)
	mux.HandleFunc("/api/quota/accounts", quotaHandler)
	mux.HandleFunc("/api/quota/update", quotaHandler)
	mux.HandleFunc("/api/quota/cancel", quotaHandler)
	mux.HandleFunc("/api/quad", quadHandler)
	mux.HandleFunc("/api/pc/auth", pcHandler)
	mux.HandleFunc("/api/pc/op", pcHandler)
	mux.HandleFunc("/api/pc/shot.png", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "image/png")
		w.Header().Set("Cache-Control", "no-store")
		http.ServeFile(w, r, shotPath())
	})
	mux.HandleFunc("/api/proxy", func(w http.ResponseWriter, r *http.Request) {
		action := r.URL.Query().Get("action")
		if action == "" || token == "" {
			w.Header().Set("Content-Type", "application/json")
			fmt.Fprint(w, `{"ok":false,"msg":"请先填电脑服务器老板令牌"}`)
			return
		}
		// 请求体先读进内存：本机连不上换 Funnel 时要能重放（上限 64MB）。
		var bodyBytes []byte
		if r.Method == "POST" {
			b, err := io.ReadAll(io.LimitReader(r.Body, 64<<20+1))
			if err != nil || len(b) > 64<<20 {
				w.Header().Set("Content-Type", "application/json")
				fmt.Fprint(w, `{"ok":false,"msg":"请求体读取失败或超过 64MB"}`)
				return
			}
			bodyBytes = b
		}
		qs := url.Values{}
		for k, vs := range r.URL.Query() {
			if k != "action" {
				for _, v := range vs {
					qs.Add(k, v)
				}
			}
		}
		path := "/taskgroup/api.php?action=" + url.QueryEscape(action)
		if action == "server_status" {
			path = "/api/server_status" // 电脑服务器状态看板（请求量/负荷，无云端限额）
		}
		if len(qs) > 0 {
			sep := "&"
			if action == "server_status" {
				sep = "?"
			}
			path += sep + qs.Encode()
		}
		bases := []string{discoverServerBase()}
		if bases[0] != funnelBase {
			bases = append(bases, funnelBase) // 本机没开/刚关时兜底同一台电脑服务器
		}
		var lastErr error
		for i, base := range bases {
			var body io.Reader
			if bodyBytes != nil {
				body = bytes.NewReader(bodyBytes)
			}
			req, _ := http.NewRequest(r.Method, base+path, body)
			req.Header.Set("Authorization", "Bearer "+token)
			if ct := r.Header.Get("Content-Type"); ct != "" {
				req.Header.Set("Content-Type", ct) // 含 upload_file 的 multipart 边界
			} else {
				req.Header.Set("Content-Type", "application/json")
			}
			req.Header.Set("User-Agent", "Mozilla/5.0 MuseCenterPC/"+version)
			client := netClient(40 * time.Second) // 回环直连；Funnel 代理/直连自动互切
			resp, err := client.Do(req)
			if err != nil {
				lastErr = err
				// 只有连接阶段失败（请求没送达）才换下一地址，防重复执行
				if i+1 < len(bases) && preSendErr(err) {
					forgetServerBase()
					continue
				}
				break
			}
			defer resp.Body.Close()
			if ct := resp.Header.Get("Content-Type"); ct != "" {
				w.Header().Set("Content-Type", ct) // download_file 文件预览透传类型
			} else {
				w.Header().Set("Content-Type", "application/json")
			}
			if cd := resp.Header.Get("Content-Disposition"); cd != "" {
				w.Header().Set("Content-Disposition", cd)
			}
			w.WriteHeader(resp.StatusCode)
			io.Copy(w, resp.Body)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		fmt.Fprintf(w, `{"ok":false,"msg":%q}`, "连不上电脑服务器（本机与 Funnel 都试过）："+netErrText(lastErr))
	})
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		fmt.Println(err)
		return
	}
	url := "http://" + ln.Addr().String() + "/"
	go http.Serve(ln, mux)
	startUpdateChecker() // 启动自动检查更新（双清单取最高），之后每小时一次
	if !runDesktopWindow(url) {
		_ = exec.Command("rundll32", "url.dll,FileProtocolHandler", url).Start()
		select {}
	}
}
