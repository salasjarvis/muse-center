package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// 叠话（四格账号对话）：与「聊天」（任务群群聊发消息）、「回复」（只看汇总）
// 三页拆清。叠话用额度页同一批账号（每账号独立 WebView2 登录目录），
// 四格并行对话：顶部统一输入一句话四格同时发，每格也可单独输入。
// 发送走该账号自己的 muse.ai 窗口（子进程，登录态不离开其数据目录）；
// 窗口可见，自动填入并发送，回复稳定后回填本格。历史存本机。

type quadMsg struct {
	Role string `json:"role"` // user / assistant / failed
	Text string `json:"text"`
	Ts   string `json:"ts"`
}

type quadCell struct {
	AccountID string    `json:"accountId"`
	Status    string    `json:"status"` // idle / sending / failed
	Note      string    `json:"note,omitempty"`
	History   []quadMsg `json:"history"`
}

type quadStore struct {
	Cells [4]*quadCell `json:"cells"`
}

var (
	quadMu   sync.Mutex
	quadData quadStore
)

func quadFilePath() string { return filepath.Join(quotaDir(), "quad-history.json") }

func loadQuad() {
	quadMu.Lock()
	defer quadMu.Unlock()
	b, err := os.ReadFile(quadFilePath())
	if err == nil {
		_ = json.Unmarshal(b, &quadData)
	}
	for i := 0; i < 4; i++ {
		if quadData.Cells[i] == nil {
			quadData.Cells[i] = &quadCell{Status: "idle", History: []quadMsg{}}
		}
		if quadData.Cells[i].History == nil {
			quadData.Cells[i].History = []quadMsg{}
		}
		if quadData.Cells[i].Status == "sending" {
			quadData.Cells[i].Status = "idle" // 上次关软件时未完成的发送不冒充进行中
			quadData.Cells[i].Note = "上次发送未完成（软件关闭），可重试"
		}
	}
	// 未选账号的格子按额度账号顺序自动填前四个
	quotaMu.Lock()
	used := map[string]bool{}
	for _, c := range quadData.Cells {
		if c.AccountID != "" {
			used[c.AccountID] = true
		}
	}
	next := 0
	for _, c := range quadData.Cells {
		if c.AccountID != "" {
			continue
		}
		for next < len(quotaData.Accounts) && used[quotaData.Accounts[next].ID] {
			next++
		}
		if next < len(quotaData.Accounts) {
			c.AccountID = quotaData.Accounts[next].ID
			used[c.AccountID] = true
		}
	}
	quotaMu.Unlock()
}

func saveQuadLocked() {
	b, err := json.MarshalIndent(quadData, "", "  ")
	if err != nil {
		return
	}
	tmp := quadFilePath() + ".tmp"
	if os.WriteFile(tmp, b, 0600) == nil {
		_ = os.Rename(tmp, quadFilePath())
	}
}

func quadAccountName(id string) string {
	quotaMu.Lock()
	defer quotaMu.Unlock()
	for _, a := range quotaData.Accounts {
		if a.ID == id {
			return a.Name
		}
	}
	return ""
}

func quadPayload() map[string]any {
	quadMu.Lock()
	defer quadMu.Unlock()
	quotaMu.Lock()
	accs := []map[string]any{}
	for _, a := range quotaData.Accounts {
		accs = append(accs, map[string]any{"id": a.ID, "name": a.Name})
	}
	quotaMu.Unlock()
	cells := []map[string]any{}
	for i, c := range quadData.Cells {
		cells = append(cells, map[string]any{
			"index": i, "accountId": c.AccountID,
			"accountName": quadAccountName(c.AccountID),
			"status":      c.Status, "note": c.Note, "history": c.History,
		})
	}
	return map[string]any{"ok": true, "accounts": accs, "cells": cells}
}

func quadWriteJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(v)
}

// quadSendOne 在该账号独立窗口里发送一句话并等回复，子进程执行。
func quadSendOne(cellIdx int, accountID, prompt string) {
	name := quadAccountName(accountID)
	resultPath := filepath.Join(quotaDir(), fmt.Sprintf("quad-result-%d-%d.json", cellIdx, time.Now().UnixNano()))
	exe, err := os.Executable()
	var reply string
	if err == nil {
		cmd := exec.Command(exe, "--quad-webview", accountID, name, prompt, resultPath)
		done := make(chan error, 1)
		if err = cmd.Start(); err == nil {
			go func() { done <- cmd.Wait() }()
			select {
			case err = <-done:
			case <-time.After(240 * time.Second):
				_ = cmd.Process.Kill()
				err = fmt.Errorf("等待回复超时（240 秒），窗口已关闭，可在该格重试")
			}
		}
	}
	if err == nil {
		b, rerr := os.ReadFile(resultPath)
		if rerr != nil {
			err = fmt.Errorf("账号窗口已关闭，未收到回复（未登录完成或窗口被关）")
		} else {
			var p webviewQuadPayload
			if json.Unmarshal(b, &p) != nil || !p.OK {
				msg := p.Msg
				if msg == "" {
					msg = "发送失败，窗口未返回结果"
				}
				err = fmt.Errorf("%s", msg)
			} else {
				reply = p.Text
			}
		}
	}
	_ = os.Remove(resultPath)
	quadMu.Lock()
	defer quadMu.Unlock()
	c := quadData.Cells[cellIdx]
	now := time.Now().Format("2006-01-02 15:04:05")
	if err != nil {
		c.Status = "failed"
		c.Note = err.Error()
		c.History = append(c.History, quadMsg{Role: "failed", Text: "发送失败：" + err.Error(), Ts: now})
	} else {
		c.Status = "idle"
		c.Note = ""
		c.History = append(c.History, quadMsg{Role: "assistant", Text: reply, Ts: now})
	}
	if len(c.History) > 100 {
		c.History = c.History[len(c.History)-100:]
	}
	saveQuadLocked()
}

func quadHandler(w http.ResponseWriter, r *http.Request) {
	if r.Method == "GET" {
		quadWriteJSON(w, quadPayload())
		return
	}
	var req struct {
		Op        string `json:"op"` // select / send / send_all / clear
		Cell      int    `json:"cell"`
		AccountID string `json:"accountId"`
		Prompt    string `json:"prompt"`
	}
	_ = json.NewDecoder(r.Body).Decode(&req)
	req.Prompt = strings.TrimSpace(req.Prompt)
	switch req.Op {
	case "select":
		if req.Cell < 0 || req.Cell > 3 {
			quadWriteJSON(w, map[string]any{"ok": false, "msg": "格子编号不对"})
			return
		}
		quadMu.Lock()
		quadData.Cells[req.Cell].AccountID = req.AccountID
		saveQuadLocked()
		quadMu.Unlock()
		quadWriteJSON(w, quadPayload())
	case "clear":
		if req.Cell < 0 || req.Cell > 3 {
			quadWriteJSON(w, map[string]any{"ok": false, "msg": "格子编号不对"})
			return
		}
		quadMu.Lock()
		quadData.Cells[req.Cell].History = []quadMsg{}
		quadData.Cells[req.Cell].Note = ""
		saveQuadLocked()
		quadMu.Unlock()
		quadWriteJSON(w, quadPayload())
	case "send", "send_all":
		if req.Prompt == "" {
			quadWriteJSON(w, map[string]any{"ok": false, "msg": "先输入要说的话"})
			return
		}
		var targets []int
		if req.Op == "send_all" {
			targets = []int{0, 1, 2, 3}
		} else if req.Cell >= 0 && req.Cell <= 3 {
			targets = []int{req.Cell}
		} else {
			quadWriteJSON(w, map[string]any{"ok": false, "msg": "格子编号不对"})
			return
		}
		started := 0
		var skipped []string
		for _, idx := range targets {
			quadMu.Lock()
			c := quadData.Cells[idx]
			if c.AccountID == "" {
				skipped = append(skipped, fmt.Sprintf("第%d格未选账号", idx+1))
				quadMu.Unlock()
				continue
			}
			if c.Status == "sending" {
				skipped = append(skipped, fmt.Sprintf("第%d格正在发送", idx+1))
				quadMu.Unlock()
				continue
			}
			c.Status = "sending"
			c.Note = "已打开该账号窗口发送中，回复好了自动回填本格"
			c.History = append(c.History, quadMsg{Role: "user", Text: req.Prompt,
				Ts: time.Now().Format("2006-01-02 15:04:05")})
			accID := c.AccountID
			saveQuadLocked()
			quadMu.Unlock()
			started++
			go quadSendOne(idx, accID, req.Prompt)
		}
		p := quadPayload()
		p["started"] = started
		if len(skipped) > 0 {
			p["msg"] = strings.Join(skipped, "；")
			if started == 0 {
				p["ok"] = false
			}
		}
		quadWriteJSON(w, p)
	default:
		quadWriteJSON(w, map[string]any{"ok": false, "msg": "未知操作"})
	}
}

type webviewQuadPayload struct {
	OK   bool   `json:"ok"`
	Text string `json:"text,omitempty"`
	Msg  string `json:"msg,omitempty"`
}

// runQuadWebViewChild 子进程入口：打开该账号窗口发送并等回复，写结果文件。
func runQuadWebViewChild(accountID, name, prompt, resultPath string) {
	p, err := openQuadWindow(accountID, name, quotaProfileDir(accountID), prompt)
	out := webviewQuadPayload{}
	if err != nil {
		out.Msg = err.Error()
	} else if p != nil {
		out = *p
	} else {
		out.Msg = "账号窗口已关闭，未收到回复"
	}
	b, _ := json.Marshal(out)
	_ = os.WriteFile(resultPath, b, 0600)
}
