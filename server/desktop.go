package main

// 桌面端数据接口：只认 Jarvis 控制令牌（本机界面注入），普通成员/公网无令牌一律拒绝。
// 给桌面可视化界面提供成员状态、任务、批准、会话、卡密等真实数据，不含任何令牌字段。

import (
	"net/http"
	"sort"
	"strings"
	"time"
)

func handleDesktop(w http.ResponseWriter, r *http.Request) {
	if !tokenOK(r) {
		w.WriteHeader(401)
		writeJSON(w, map[string]any{"ok": false, "msg": "需控制令牌"})
		return
	}
	pendingBy := map[int64]int{}
	pendingTotal := 0
	for _, mn := range db.Mentions {
		st := strOf(mn, "status")
		if (st == "pending" || st == "acked") && num(mn["must_reply"]) != 0 {
			pendingBy[int64(num(mn["to_member_id"]))]++
			pendingTotal++
		}
	}
	doingBy := map[int64]int{}
	taskByStatus := map[string]int{}
	doingTasks := []map[string]any{}
	nameByID := map[int64]string{}
	for _, m := range db.Members {
		nameByID[idOf(m)] = strOf(m, "name")
	}
	for _, t := range db.Tasks {
		st := strOf(t, "status")
		if st == "" {
			st = "todo"
		}
		taskByStatus[st]++
		if st == "doing" {
			aid := int64(num(t["assignee_id"]))
			doingBy[aid]++
			if len(doingTasks) < 20 {
				title := strOf(t, "title")
				if title == "" {
					title = strOf(t, "name")
				}
				doingTasks = append(doingTasks, map[string]any{
					"id": idOf(t), "title": title, "assignee": nameByID[aid],
					"updated_at": strOf(t, "updated_at"),
				})
			}
		}
	}
	members := []map[string]any{}
	for _, m := range db.Members {
		name := strOf(m, "name")
		if name == "" || name == "1" { // 占位成员不显示
			continue
		}
		online := presenceOnline("main", m)
		state := "offline"
		if online && (doingBy[idOf(m)] > 0 || pendingBy[idOf(m)] > 0) {
			state = "busy"
		} else if online {
			state = "online"
		}
		members = append(members, map[string]any{
			"id": idOf(m), "name": name, "role": strOf(m, "role"),
			"title": strOf(m, "title"), "state": state,
			"pending": pendingBy[idOf(m)], "doing": doingBy[idOf(m)],
			"sse": sseConnectionCount("main", idOf(m)), "last_seen": strOf(m, "last_seen"),
		})
	}
	sort.Slice(members, func(i, j int) bool {
		order := map[string]int{"busy": 0, "online": 1, "offline": 2}
		a, b := order[members[i]["state"].(string)], order[members[j]["state"].(string)]
		if a != b {
			return a < b
		}
		return members[i]["id"].(int64) < members[j]["id"].(int64)
	})
	// 会话消息量（总聊天/技术组/测试组/项目）
	msgBySession := map[int64]int{}
	todayMsgs := 0
	today := time.Now().Format("2006-01-02")
	for _, msg := range db.Messages {
		msgBySession[int64(num(msg["session_id"]))]++
		if strings.HasPrefix(strOf(msg, "created_at"), today) {
			todayMsgs++
		}
	}
	sessions := []map[string]any{}
	for _, s := range db.Sessions {
		title := strOf(s, "title")
		if title == "" {
			title = strOf(s, "name")
		}
		if title == "" {
			continue
		}
		sessions = append(sessions, map[string]any{
			"id": idOf(s), "title": title, "messages": msgBySession[idOf(s)],
			"kind": strOf(s, "kind"),
		})
	}
	sort.Slice(sessions, func(i, j int) bool {
		return sessions[i]["messages"].(int) > sessions[j]["messages"].(int)
	})
	if len(sessions) > 12 {
		sessions = sessions[:12]
	}
	// 批准队列
	apprByStatus := map[string]int{}
	for _, a := range db.Approvals {
		st := strOf(a, "status")
		if st == "" {
			st = "pending"
		}
		apprByStatus[st]++
	}
	// 卡密
	cardsActive, cardsUsed := 0, 0
	for _, c := range db.Cards {
		if strOf(c, "status") == "active" || num(c["enabled"]) != 0 {
			cardsActive++
		}
		if strOf(c, "device_hash") != "" || strOf(c, "bound_device") != "" {
			cardsUsed++
		}
	}
	writeJSON(w, map[string]any{
		"ok": true, "members": members, "pending_total": pendingTotal,
		"tasks_by_status": taskByStatus, "doing_tasks": doingTasks,
		"sessions": sessions, "today_messages": todayMsgs,
		"approvals_by_status": apprByStatus,
		"cards_total":         len(db.Cards), "cards_active": cardsActive, "cards_bound": cardsUsed,
		"files_total": len(db.Files), "free_chat": db.FreeChatEnabled,
	})
}
