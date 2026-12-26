package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

type testSSE struct {
	resp   *http.Response
	events chan map[string]any
}

func member(id int64, name, role, token string) map[string]any {
	return map[string]any{"id": id, "name": name, "role": role, "duty": "", "token_hash": sha256Hex(token),
		"last_seen": nil, "verified_at": "2026-12-24 16:00:00", "quota": nil}
}

func setupSSETest(t *testing.T) *httptest.Server {
	t.Helper()
	cfg.DataDir = t.TempDir()
	cfg.SoftDir = t.TempDir()
	ctrlToken = "ctrl-test-token"
	db = DB{Members: []map[string]any{
		member(1, "老板", "admin", "boss-token"),
		member(2, "助理", "member", "jarvis-token"),
		member(3, "卧龙", "member", "wolong-token"),
		member(8, "潘凤", "member", "panfeng-token"),
	}}
	normalizeDB(&db)
	appDBs = map[string]*DB{"隔离软件": {Members: []map[string]any{member(1, "隔离老板", "admin", "iso-token")}}}
	normalizeDB(appDBs["隔离软件"])
	sseMu.Lock()
	sseClients = map[*sseClient]bool{}
	sseHistory = nil
	sseSeq = 0
	sseLastConnected = map[string]time.Time{}
	sseLastDisconnected = map[string]time.Time{}
	sseGenerations = map[string]uint64{}
	sseDisconnectReasons = map[string]string{}
	ssePrevWM, ssePrevWMInit = sseWatermark{}, false
	sseMu.Unlock()
	reqMetricsMu.Lock()
	reqMetricsTotal, reqMetricsErrors, reqMetricsActive, reqSamples = 0, 0, 0, nil
	reqMetricsMu.Unlock()
	rateMu.Lock()
	rateMap = map[string][]time.Time{}
	failMap = map[string][]time.Time{}
	rateMu.Unlock()
	srv := httptest.NewServer(http.HandlerFunc(handler))
	t.Cleanup(srv.Close)
	return srv
}

func connectSSE(t *testing.T, url, token string, since uint64) *testSSE {
	t.Helper()
	req, _ := http.NewRequest("GET", url, nil)
	req.Header.Set("Authorization", "Bearer "+token)
	if since > 0 {
		req.Header.Set("Last-Event-ID", fmt.Sprint(since))
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	if resp.StatusCode != 200 {
		t.Fatalf("sse status %d", resp.StatusCode)
	}
	c := &testSSE{resp: resp, events: make(chan map[string]any, 100)}
	go func() {
		sc := bufio.NewScanner(resp.Body)
		sc.Buffer(make([]byte, 1024*1024), 1024*1024)
		for sc.Scan() {
			line := sc.Text()
			if strings.HasPrefix(line, "data: ") {
				var m map[string]any
				if json.Unmarshal([]byte(line[6:]), &m) == nil {
					c.events <- m
				}
			}
		}
	}()
	return c
}

func waitEvent(t *testing.T, c *testSSE, typ string) map[string]any {
	t.Helper()
	deadline := time.After(5 * time.Second)
	for {
		select {
		case ev := <-c.events:
			if ev["type"] == typ {
				return ev
			}
		case <-deadline:
			t.Fatalf("timeout waiting event %s", typ)
		}
	}
}

func apiCall(t *testing.T, srv *httptest.Server, action, token, body string) map[string]any {
	t.Helper()
	method := "GET"
	var rd *strings.Reader
	if body != "" {
		method = "POST"
		rd = strings.NewReader(body)
	} else {
		rd = strings.NewReader("")
	}
	req, _ := http.NewRequest(method, srv.URL+"/taskgroup/api.php?action="+action, rd)
	req.Header.Set("Authorization", "Bearer "+token)
	req.Header.Set("Content-Type", "application/json")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var m map[string]any
	json.NewDecoder(resp.Body).Decode(&m)
	if resp.StatusCode != 200 {
		t.Fatalf("%s status %d body %v", action, resp.StatusCode, m)
	}
	return m
}

func TestSSEAuthPresencePushDisconnectReplayIsolation(t *testing.T) {
	srv := setupSSETest(t)
	// 鉴权：无/错令牌 401
	for _, tok := range []string{"", "wrong"} {
		req, _ := http.NewRequest("GET", srv.URL+"/taskgroup/events", nil)
		if tok != "" {
			req.Header.Set("Authorization", "Bearer "+tok)
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if resp.StatusCode != 401 {
			t.Fatalf("auth tok=%q status=%d want 401", tok, resp.StatusCode)
		}
	}
	before := snapshotRequestMetrics().Total
	wolong := connectSSE(t, srv.URL+"/taskgroup/events", "wolong-token", 0)
	hello := waitEvent(t, wolong, "hello")
	if hello["connected"] != true || hello["presence_mode"] != "sse" {
		t.Fatalf("hello %+v", hello)
	}
	pan := connectSSE(t, srv.URL+"/taskgroup/events", "panfeng-token", 0)
	waitEvent(t, pan, "hello")
	// SSE 连接不计普通请求（401 两次会计，连接本身不计）
	if got := snapshotRequestMetrics().Total; got != before {
		t.Fatalf("sse counted as request: before=%d after=%d", before, got)
	}
	// members 真实连接状态
	m := apiCall(t, srv, "members", "boss-token", "")
	byID := map[float64]map[string]any{}
	for _, x := range m["members"].([]any) {
		mm := x.(map[string]any)
		byID[mm["id"].(float64)] = mm
	}
	for _, id := range []float64{3, 8} {
		if byID[id]["connected"] != true || byID[id]["presence_mode"] != "sse" || byID[id]["online"] != true {
			t.Fatalf("member %v presence %+v", id, byID[id])
		}
	}
	if byID[2]["connected"] != false || byID[2]["presence_mode"] != "offline" {
		t.Fatalf("assistant should offline %+v", byID[2])
	}
	// 消息推送：老板 @卧龙，卧龙立即收到且 pending=1；顺序 id 递增
	apiCall(t, srv, "messages", "boss-token", `{"body":"@卧龙 测试推送"}`)
	ev := waitEvent(t, wolong, "message_created")
	if ev["has_work"] != true || ev["pending_mentions"].(float64) < 1 {
		t.Fatalf("message event %+v", ev)
	}
	firstID := uint64(ev["event_id"].(float64))
	// 任务推送
	apiCall(t, srv, "tasks", "boss-token", `{"title":"测试任务","assignees":[8]}`)
	ev2 := waitEvent(t, pan, "task_changed")
	if ev2["pending_tasks"].(float64) < 1 || uint64(ev2["event_id"].(float64)) <= firstID {
		t.Fatalf("task event %+v first=%d", ev2, firstID)
	}
	// 规则推送
	apiCall(t, srv, "admin_add_rule", "boss-token", `{"content":"SSE测试规则"}`)
	waitEvent(t, wolong, "rules_changed")
	// 隔离：隔离空间连接收不到主空间事件
	iso := connectSSE(t, srv.URL+"/apps/隔离软件/taskgroup/events", "iso-token", 0)
	waitEvent(t, iso, "hello")
	apiCall(t, srv, "messages", "boss-token", `{"body":"主空间消息"}`)
	waitEvent(t, wolong, "message_created")
	select {
	case e := <-iso.events:
		if e["type"] == "message_created" {
			t.Fatalf("isolation leak %+v", e)
		}
	case <-time.After(300 * time.Millisecond):
	}
	iso.resp.Body.Close()
	// 断线及时离线 + presence 通知
	pan.resp.Body.Close()
	waitEvent(t, wolong, "presence")
	deadline := time.Now().Add(3 * time.Second)
	for {
		m = apiCall(t, srv, "members", "boss-token", "")
		for _, x := range m["members"].([]any) {
			mm := x.(map[string]any)
			if mm["id"].(float64) == 8 {
				if mm["connected"] == false && mm["presence_mode"] == "offline" && mm["online"] == false {
					goto disconnected
				}
			}
		}
		if time.Now().After(deadline) {
			t.Fatal("panfeng not offline after disconnect")
		}
		time.Sleep(50 * time.Millisecond)
	}
disconnected:
	// 重连恢复：since=firstID 应补发后续事件并给 hello 摘要
	pan2 := connectSSE(t, srv.URL+"/taskgroup/events", "panfeng-token", firstID)
	gotReplay := false
	deadlineCh := time.After(5 * time.Second)
	for !gotReplay {
		select {
		case e := <-pan2.events:
			if e["replay"] == true {
				gotReplay = true
			}
			if e["type"] == "hello" && !gotReplay {
				// hello 在补发之后，说明没补发
				t.Fatalf("hello before replay: %+v", e)
			}
		case <-deadlineCh:
			t.Fatal("no replay event")
		}
	}
	waitEvent(t, pan2, "hello")
	pan2.resp.Body.Close()
	wolong.resp.Body.Close()
}

func TestSSESlowClientRemoved(t *testing.T) {
	setupSSETest(t)
	slow := &sseClient{scope: "main", memberID: 3, ch: make(chan sseEvent, 1), done: make(chan struct{}), connectedAt: time.Now()}
	sseMu.Lock()
	sseClients[slow] = true
	sseMu.Unlock()
	tgMu.Lock()
	publishSSELocked("main", &db, "message_created", 1) // 填满队列
	publishSSELocked("main", &db, "message_created", 1) // 队列满 -> 剔除，不阻塞
	tgMu.Unlock()
	if sseConnectionCount("main", 3) != 0 {
		t.Fatal("slow client not removed")
	}
	select {
	case <-slow.done:
	default:
		t.Fatal("slow client done not closed")
	}
	_ = os.Getenv
}
