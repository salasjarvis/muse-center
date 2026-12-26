package main

// 一键唤醒/一键离线 + 成员守护进程命令 ack 闭环。
// 通道：SSE 持久下行推送 + HTTPS POST presence_ack 上行（双向控制，不轮询）。
// 完全控制范围仅限任务群守护进程与服务器状态，不能控制成员账号/额度/安全审批。

import (
	"net/http"
	"sort"
	"strings"
	"time"
)

func isForcedOffline(m map[string]any) bool {
	if m == nil {
		return false
	}
	if b, ok := m["forced_offline"].(bool); ok {
		return b
	}
	return num(m["forced_offline"]) != 0
}

func isAssistantMember(c *tgCtx, m map[string]any) bool {
	if m == nil {
		return false
	}
	cmd := c.assistant()
	if cmd != nil && idOf(cmd) == idOf(m) {
		return true
	}
	n := strOf(m, "name")
	return n == "Jarvis" || n == "助理" || n == "小助理"
}

func externalMembers(c *tgCtx) []map[string]any {
	var out []map[string]any
	for _, m := range c.d.Members {
		if strOf(m, "role") == "admin" || isAssistantMember(c, m) {
			continue
		}
		out = append(out, m)
	}
	sortByID(out)
	return out
}

func ensureWakeChannel(d *DB, memberID int64) map[string]any {
	for _, ch := range d.WakeChannels {
		if int64(num(ch["member_id"])) == memberID {
			return ch
		}
	}
	ch := map[string]any{"id": nextID(d.WakeChannels), "member_id": memberID,
		"wake_id_hash": sha256Hex(randHexTG(24)), "wake_version": int64(0), "wake_pending": false,
		"poll_seq": int64(0), "last_polled_at": nil, "created_at": nowBj(), "updated_at": nowBj()}
	d.WakeChannels = append(d.WakeChannels, ch)
	return ch
}

func wakeVersionOf(d *DB, memberID int64) int64 {
	for _, ch := range d.WakeChannels {
		if int64(num(ch["member_id"])) == memberID {
			return int64(num(ch["wake_version"]))
		}
	}
	return 0
}

func wakePendingOf(d *DB, memberID int64) bool {
	for _, ch := range d.WakeChannels {
		if int64(num(ch["member_id"])) == memberID {
			if b, ok := ch["wake_pending"].(bool); ok {
				return b
			}
			return num(ch["wake_pending"]) != 0
		}
	}
	return false
}

func clearWakePending(d *DB, memberID int64) bool {
	changed := false
	for _, ch := range d.WakeChannels {
		if int64(num(ch["member_id"])) == memberID && wakePendingOf(d, memberID) {
			ch["wake_pending"] = false
			ch["updated_at"] = nowBj()
			changed = true
		}
	}
	return changed
}

func newPresenceCommand(c *tgCtx, typ string, target map[string]any) map[string]any {
	cmd := map[string]any{"id": nextID(c.d.PresenceCommands), "type": typ,
		"member_id": idOf(target), "member_name": strOf(target, "name"),
		"created_by": c.meID(), "status": "pending", "created_at": nowBj(),
		"acked_at": nil, "result": nil, "agent_version": nil}
	c.d.PresenceCommands = append(c.d.PresenceCommands, cmd)
	// 审计记录保留最近 500 条
	if len(c.d.PresenceCommands) > 500 {
		c.d.PresenceCommands = append([]map[string]any{}, c.d.PresenceCommands[len(c.d.PresenceCommands)-500:]...)
	}
	return cmd
}

func commandRow(cmd map[string]any) map[string]any {
	return map[string]any{"id": idOf(cmd), "type": strOf(cmd, "type"),
		"member_id": int64(num(cmd["member_id"])), "member_name": cmd["member_name"],
		"created_by": int64(num(cmd["created_by"])), "status": strOf(cmd, "status"),
		"created_at": cmd["created_at"], "acked_at": cmd["acked_at"], "result": cmd["result"],
		"agent_version": cmd["agent_version"]}
}

func pendingCommandsFor(d *DB, memberID int64) []map[string]any {
	out := []map[string]any{}
	for _, cmd := range d.PresenceCommands {
		if int64(num(cmd["member_id"])) == memberID && strOf(cmd, "status") == "pending" {
			out = append(out, commandRow(cmd))
		}
	}
	return out
}

func presenceSummaryRow(scope string, d *DB, m map[string]any) map[string]any {
	connected, connCount, mode, _, _ := ssePresence(scope, m)
	return map[string]any{"id": idOf(m), "name": m["name"],
		"forced_offline": isForcedOffline(m), "connected": connected,
		"connection_count": connCount, "online": presenceOnline(scope, m),
		"presence_mode": mode, "wake_version": wakeVersionOf(d, idOf(m)),
		"agent_version": m["agent_version"], "last_ack_at": m["last_ack_at"], "last_error": m["last_error"]}
}

// handlePresenceControl 老板一键唤醒/离线/守护命令；调用时 tgMu 已持有
func handlePresenceControl(w http.ResponseWriter, c *tgCtx, input map[string]any) {
	if !c.isAdmin() {
		tgFail(w, "只有老板能执行一键唤醒/离线", 403)
		return
	}
	mode := inStr(input, "mode", "")
	valid := map[string]bool{"wake_all": true, "offline_all": true, "wake_member": true, "offline_member": true,
		"restart_watch": true, "reconnect": true, "ping": true}
	if !valid[mode] {
		tgFail(w, "mode 不正确", 400)
		return
	}
	var targets []map[string]any
	memberID := int64(num(input["member_id"]))
	if strings.HasSuffix(mode, "_all") || (memberID == 0 && (mode == "restart_watch" || mode == "reconnect" || mode == "ping")) {
		targets = externalMembers(c)
	} else {
		if memberID == 0 {
			tgFail(w, "缺少 member_id", 400)
			return
		}
		m := c.memberByID(memberID)
		if m == nil {
			tgFail(w, "成员不存在", 404)
			return
		}
		if strOf(m, "role") == "admin" || isAssistantMember(c, m) {
			tgFail(w, "不能对老板/Jarvis助理执行该操作，避免锁死控制面", 400)
			return
		}
		targets = []map[string]any{m}
	}
	cmdType := map[string]string{"wake_all": "wake", "wake_member": "wake",
		"offline_all": "offline", "offline_member": "offline",
		"restart_watch": "restart_watch", "reconnect": "reconnect", "ping": "ping"}[mode]
	var commands []map[string]any
	for _, m := range targets {
		switch cmdType {
		case "wake":
			m["forced_offline"] = false
			ch := ensureWakeChannel(c.d, idOf(m))
			ch["wake_version"] = int64(num(ch["wake_version"])) + 1
			ch["wake_pending"] = true
			ch["updated_at"] = nowBj()
		case "offline":
			m["forced_offline"] = true
			clearWakePending(c.d, idOf(m))
		}
		commands = append(commands, newPresenceCommand(c, cmdType, m))
	}
	c.save()
	// SSE 推送命令（已连接立即收到；未连接命令保留 pending，下次 hello 摘要带出）
	for _, cmd := range commands {
		publishCommandLocked(c.scope, c.d, cmd, c.meID())
	}
	if cmdType == "offline" {
		for _, m := range targets {
			closeSSEClientsDelayed(c.scope, idOf(m), 400*time.Millisecond)
		}
	}
	affected := []map[string]any{}
	for _, m := range targets {
		affected = append(affected, presenceSummaryRow(c.scope, c.d, m))
	}
	cmdRows := []map[string]any{}
	for _, cmd := range commands {
		cmdRows = append(cmdRows, commandRow(cmd))
	}
	note := ""
	if cmdType == "wake" {
		note = "已连接成员立即收到 wake；已完全断开的进程不能隔空送达，wake 状态保留，下次连接/wake_state 可见，需其监督进程/人工重连"
	}
	writeJSON(w, map[string]any{"ok": true, "mode": mode, "affected": affected, "commands": cmdRows, "note": note})
}

// handlePresenceAck 守护进程命令 ack / ping pong / 状态上报；tgMu 已持有
func handlePresenceAck(w http.ResponseWriter, c *tgCtx, input map[string]any) {
	me := c.me
	if v := inStr(input, "agent_version", ""); v != "" {
		me["agent_version"] = truncRunes(v, 64)
	}
	if v := inStr(input, "agent_started_at", ""); v != "" {
		me["agent_started_at"] = truncRunes(v, 64)
	}
	if v, has := input["last_error"]; has {
		if v == nil {
			me["last_error"] = nil
		} else {
			me["last_error"] = truncRunes(inStr(input, "last_error", ""), 255)
		}
	}
	me["last_ack_at"] = nowBj()
	cmdID := int64(num(input["command_id"]))
	if cmdID == 0 {
		// hello/ping pong：只更新 ack 新鲜度
		c.save()
		writeJSON(w, map[string]any{"ok": true, "ack": "pong", "server_time": nowBj()})
		return
	}
	var cmd map[string]any
	for _, x := range c.d.PresenceCommands {
		if idOf(x) == cmdID {
			cmd = x
		}
	}
	if cmd == nil {
		tgFail(w, "命令不存在", 404)
		return
	}
	if int64(num(cmd["member_id"])) != c.meID() {
		tgFail(w, "不是你的命令", 403)
		return
	}
	if strOf(cmd, "status") == "acked" {
		// 防重放：重复 ack 幂等返回，不重复执行/不改审计结果
		c.save()
		writeJSON(w, map[string]any{"ok": true, "duplicate": true, "command": commandRow(cmd)})
		return
	}
	cmd["status"] = "acked"
	cmd["acked_at"] = nowBj()
	cmd["result"] = truncRunes(inStr(input, "result", "ok"), 255)
	cmd["agent_version"] = me["agent_version"]
	c.save()
	writeJSON(w, map[string]any{"ok": true, "duplicate": false, "command": commandRow(cmd)})
}

func handlePresenceCommands(w http.ResponseWriter, c *tgCtx) {
	if !c.isAdmin() {
		tgFail(w, "只有老板能查看控制命令审计", 403)
		return
	}
	rows := append([]map[string]any{}, c.d.PresenceCommands...)
	sort.SliceStable(rows, func(i, j int) bool { return idOf(rows[i]) > idOf(rows[j]) })
	if len(rows) > 100 {
		rows = rows[:100]
	}
	out := []map[string]any{}
	for _, r := range rows {
		out = append(out, commandRow(r))
	}
	writeJSON(w, map[string]any{"ok": true, "commands": out})
}
