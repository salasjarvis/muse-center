package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func apiCallStatus(t *testing.T, srv *httptest.Server, action, token, body string) (int, map[string]any) {
	t.Helper()
	method := "GET"
	if body != "" {
		method = "POST"
	}
	req, _ := http.NewRequest(method, srv.URL+"/taskgroup/api.php?action="+action, strings.NewReader(body))
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var m map[string]any
	json.NewDecoder(resp.Body).Decode(&m)
	return resp.StatusCode, m
}

func memberRow(t *testing.T, srv *httptest.Server, id float64) map[string]any {
	t.Helper()
	m := apiCall(t, srv, "members", "boss-token", "")
	for _, x := range m["members"].([]any) {
		mm := x.(map[string]any)
		if mm["id"].(float64) == id {
			return mm
		}
	}
	t.Fatalf("member %v not found", id)
	return nil
}

func TestPresenceControlWakeOfflineAck(t *testing.T) {
	srv := setupSSETest(t)
	// 权限：普通成员403，无/错令牌401
	if code, _ := apiCallStatus(t, srv, "admin_presence_control", "wolong-token", `{"mode":"wake_all"}`); code != 403 {
		t.Fatalf("member control code=%d want 403", code)
	}
	if code, _ := apiCallStatus(t, srv, "admin_presence_control", "", `{"mode":"wake_all"}`); code != 401 {
		t.Fatalf("no token code=%d want 401", code)
	}
	if code, _ := apiCallStatus(t, srv, "admin_presence_control", "wrong", `{"mode":"wake_all"}`); code != 401 {
		t.Fatalf("wrong token code=%d want 401", code)
	}
	// 单成员指定老板/助理拒绝
	if code, _ := apiCallStatus(t, srv, "admin_presence_control", "boss-token", `{"mode":"offline_member","member_id":1}`); code != 400 {
		t.Fatalf("offline boss code=%d want 400", code)
	}
	if code, _ := apiCallStatus(t, srv, "admin_presence_control", "boss-token", `{"mode":"offline_member","member_id":2}`); code != 400 {
		t.Fatalf("offline assistant code=%d want 400", code)
	}
	// 卧龙连接后 ping 命令 ack + 防重放
	wolong := connectSSE(t, srv.URL+"/taskgroup/events?agent_version=1.4.8", "wolong-token", 0)
	waitEvent(t, wolong, "hello")
	_, res := apiCallStatus(t, srv, "admin_presence_control", "boss-token", `{"mode":"ping","member_id":3}`)
	cmdID := int64(res["commands"].([]any)[0].(map[string]any)["id"].(float64))
	ev := waitEvent(t, wolong, "command")
	if ev["command_type"] != "ping" {
		t.Fatalf("ping event %+v", ev)
	}
	ackBody := map[string]any{"command_id": cmdID, "result": "pong", "agent_version": "1.4.8"}
	b, _ := json.Marshal(ackBody)
	_, ackRes := apiCallStatus(t, srv, "presence_ack", "wolong-token", string(b))
	if ackRes["duplicate"] != false {
		t.Fatalf("ack %+v", ackRes)
	}
	_, ackRes2 := apiCallStatus(t, srv, "presence_ack", "wolong-token", string(b))
	if ackRes2["duplicate"] != true {
		t.Fatalf("replay ack should duplicate %+v", ackRes2)
	}
	if r := memberRow(t, srv, 3); r["agent_version"] != "1.4.8" || r["ack_fresh"] != true || r["online"] != true {
		t.Fatalf("wolong presence %+v", r)
	}
	// 一键离线单人：连接被关、状态 forced_offline、heartbeat 不复活、重连423
	apiCallStatus(t, srv, "admin_presence_control", "boss-token", `{"mode":"offline_member","member_id":3}`)
	waitEvent(t, wolong, "offline")
	deadline := time.Now().Add(3 * time.Second)
	for {
		r := memberRow(t, srv, 3)
		if r["forced_offline"] == true && r["connected"] == false && r["online"] == false && r["presence_mode"] == "forced_offline" {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("not forced offline %+v", r)
		}
		time.Sleep(50 * time.Millisecond)
	}
	_, hb := apiCallStatus(t, srv, "heartbeat", "wolong-token", `{}`)
	if hb["forced_offline"] != true || memberRow(t, srv, 3)["online"] != false {
		t.Fatalf("heartbeat revived %+v", hb)
	}
	req, _ := http.NewRequest("GET", srv.URL+"/taskgroup/events", nil)
	req.Header.Set("Authorization", "Bearer wolong-token")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != 423 {
		t.Fatalf("forced connect code=%d want 423", resp.StatusCode)
	}
	// 重启持久化模拟：DB JSON 往返后 forced_offline 保留
	raw, _ := json.Marshal(db)
	var db2 DB
	json.Unmarshal(raw, &db2)
	found := false
	for _, m := range db2.Members {
		if idOf(m) == 3 && isForcedOffline(m) {
			found = true
		}
	}
	if !found || len(db2.PresenceCommands) == 0 {
		t.Fatal("forced_offline/commands not persisted in DB JSON")
	}
	// 一键唤醒：清除 forced、wake_version 递增、可重连、hello has_work
	_, wakeRes := apiCallStatus(t, srv, "admin_presence_control", "boss-token", `{"mode":"wake_member","member_id":3}`)
	aff := wakeRes["affected"].([]any)[0].(map[string]any)
	if aff["forced_offline"] != false || aff["wake_version"].(float64) < 1 {
		t.Fatalf("wake affected %+v", aff)
	}
	wolong2 := connectSSE(t, srv.URL+"/taskgroup/events?agent_version=1.4.8", "wolong-token", 0)
	hello := waitEvent(t, wolong2, "hello")
	if hello["has_work"] != true || hello["wake_pending"] != true {
		t.Fatalf("wake hello %+v", hello)
	}
	wolong2.resp.Body.Close()
	// 全部离线/唤醒只作用外部成员（卧龙3/潘凤8），老板1/助理2不受影响
	_, allRes := apiCallStatus(t, srv, "admin_presence_control", "boss-token", `{"mode":"offline_all"}`)
	if len(allRes["affected"].([]any)) != 2 {
		t.Fatalf("offline_all affected %+v", allRes["affected"])
	}
	if memberRow(t, srv, 1)["forced_offline"] != false || memberRow(t, srv, 2)["forced_offline"] != false {
		t.Fatal("boss/assistant forced offline")
	}
	apiCallStatus(t, srv, "admin_presence_control", "boss-token", `{"mode":"wake_all"}`)
	if memberRow(t, srv, 3)["forced_offline"] != false || memberRow(t, srv, 8)["forced_offline"] != false {
		t.Fatal("wake_all did not clear")
	}
	// 审计查询老板可读、成员403
	if code, _ := apiCallStatus(t, srv, "admin_presence_commands", "wolong-token", ""); code != 403 {
		t.Fatalf("commands member code=%d", code)
	}
	_, cmds := apiCallStatus(t, srv, "admin_presence_commands", "boss-token", "")
	if len(cmds["commands"].([]any)) == 0 {
		t.Fatal("no audit commands")
	}
}
