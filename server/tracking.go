package main

import (
	"fmt"
	"sort"
	"strings"
	"time"
)

// 消息任务跟踪：消息-任务-mention-回复-批准全链派生，acked不等于已处理。
func (c *tgCtx) trackingForMessage(msg map[string]any) map[string]any {
	mid := idOf(msg)
	tid := int64(num(msg["task_id"]))
	var task map[string]any
	for _, t := range c.d.Tasks {
		if idOf(t) == tid {
			task = t
		}
	}
	timeline := []map[string]any{{"stage": "sent", "label": "已发送", "at": msg["created_at"]}}
	wakeNames := []string{}
	counts := map[string]int{"woken": 0, "acked": 0, "processing": 0, "replied": 0, "completed": 0, "timeout_escalated": 0}
	status := "sent"
	for _, mn := range c.d.Mentions {
		if int64(num(mn["message_id"])) != mid {
			continue
		}
		name := ""
		if u := c.memberByID(int64(num(mn["to_member_id"]))); u != nil {
			name = strOf(u, "name")
		}
		if num(mn["must_reply"]) != 0 {
			counts["woken"]++
			wakeNames = append(wakeNames, name)
			timeline = append(timeline, map[string]any{"stage": "woken", "label": "已唤醒" + name, "at": mn["created_at"], "mention_id": idOf(mn), "member_id": mn["to_member_id"], "name": name})
		}
		if mn["acked_at"] != nil && strOf(mn, "acked_at") != "" {
			counts["acked"]++
			timeline = append(timeline, map[string]any{"stage": "acked", "label": name + "已收到", "at": mn["acked_at"], "mention_id": idOf(mn), "name": name})
		}
		// acked 只表示已收到，处理中必须成员结构化上报 work_status=processing
		if strOf(mn, "work_status") == "processing" {
			counts["processing"]++
			timeline = append(timeline, map[string]any{"stage": "processing", "label": name + "处理中", "at": mn["work_status_at"], "mention_id": idOf(mn), "name": name})
		}
		if strOf(mn, "work_status") == "completed" {
			counts["completed"]++
			timeline = append(timeline, map[string]any{"stage": "completed", "label": name + "已完成", "at": mn["work_status_at"], "mention_id": idOf(mn), "name": name})
		}
		if strOf(mn, "status") == "replied" {
			counts["replied"]++
			timeline = append(timeline, map[string]any{"stage": "replied", "label": name + "已回复", "at": mn["replied_at"], "mention_id": idOf(mn), "reply_message_id": mn["reply_message_id"], "name": name})
		}
		if strOf(mn, "escalated_at") != "" {
			counts["timeout_escalated"]++
			timeline = append(timeline, map[string]any{"stage": "timeout_escalated", "label": name + "超时已转派助理", "at": mn["escalated_at"], "mention_id": idOf(mn), "name": name})
		}
	}
	if task != nil {
		timeline = append(timeline, map[string]any{"stage": "task", "label": "任务：" + strOf(task, "title") + "（" + strOf(task, "status") + "）", "at": task["updated_at"], "task_id": tid})
		if strOf(task, "status") == "done" || strOf(task, "status") == "completed" {
			counts["completed"]++
		}
	}
	// 批准回执绑定
	for _, a := range c.d.Approvals {
		if tid != 0 && int64(num(a["task_id"])) == tid || strOf(a, "key") == strOf(msg, "approval_key") && strOf(msg, "approval_key") != "" {
			timeline = append(timeline, map[string]any{"stage": "approval", "label": "批准状态：" + strOf(a, "status"), "at": a["updated_at"], "approval_key": a["key"], "receipt_stage": a["receipt_stage"]})
			if strOf(a, "status") == "completed" {
				counts["completed"]++
			}
		}
	}
	sort.SliceStable(timeline, func(i, j int) bool { return strOf(timeline[i], "at") < strOf(timeline[j], "at") })
	switch {
	case counts["completed"] > 0:
		status = "completed"
	case counts["woken"] > 0 && counts["replied"] >= counts["woken"]:
		status = "replied"
	case counts["timeout_escalated"] > 0:
		status = "timeout_escalated"
	case counts["processing"] > 0:
		status = "processing"
	case counts["acked"] > 0:
		status = "acked"
	case counts["woken"] > 0:
		status = "woken"
	}
	labels := map[string]string{"sent": "已发送", "woken": "已唤醒", "acked": "已收到", "processing": "处理中", "replied": "已回复", "completed": "已完成", "timeout_escalated": "超时转派"}
	// 任何一环断了明示卡点，不许假0/假完成
	blockedStage, blockedReason := "", ""
	switch status {
	case "sent":
		if tid != 0 && counts["woken"] == 0 {
			blockedStage, blockedReason = "wake", "已建任务但无唤醒名单，卡在唤醒判定"
		}
	case "woken":
		blockedStage, blockedReason = "acked", "已唤醒但未收到 acked，卡在成员接收"
	case "acked":
		blockedStage, blockedReason = "processing", "已收到但未上报处理中/未回复，acked不等于已处理"
	case "processing":
		blockedStage, blockedReason = "replied", "处理中，尚未回复"
	case "timeout_escalated":
		blockedStage, blockedReason = "timeout", "超时2分钟已转派助理，等待接手"
	}
	return map[string]any{"group_label": c.groupLabelForSession(int64(num(msg["session_id"]))), "session_id": int64(num(msg["session_id"])), "message_id": mid, "task_id": tid, "status": status, "status_label": labels[status], "wake_names": wakeNames, "counts": counts, "timeline": timeline, "blocked_stage": blockedStage, "blocked_reason": blockedReason}
}

// 老板 must_reply 超2分钟未回复：自动转派助理（must）并标记原提及，只转一次。
func (c *tgCtx) applyBossRoles() {
	for _, m := range c.d.Members {
		if strOf(m, "name") == "子龙" {
			m["title"] = "技术组成员"
			m["supervisor"] = "卧龙"
			m["performance_supervisor"] = "卧龙"
			m["responsibility"] = "技术组执行，归卧龙管理"
		}
		if strOf(m, "name") == "马超" {
			m["title"] = "测试验证成员"
			m["supervisor"] = "凤雏"
			m["performance_supervisor"] = "凤雏"
			m["responsibility"] = "与凤雏一起执行测试验证"
		}
	}
}
func (c *tgCtx) checkMentionTimeoutEscalations() int {
	c.applyBossRoles()
	now := time.Now()
	changed := 0
	assistant := c.assistant()
	if assistant == nil {
		return 0
	}
	for _, mn := range c.d.Mentions {
		if num(mn["must_reply"]) == 0 || strOf(mn, "escalated_at") != "" {
			continue
		}
		st := strOf(mn, "status")
		if st != "pending" && st != "acked" {
			continue
		}
		from := c.memberByID(int64(num(mn["from_member_id"])))
		if from == nil || strOf(from, "role") != "admin" {
			continue
		}
		created, err := time.ParseInLocation("2006-01-02 15:04:05", strOf(mn, "created_at"), time.Local)
		if err != nil || now.Sub(created) < 2*time.Minute {
			continue
		}
		mn["escalated_at"] = nowBj()
		mn["escalated_to"] = idOf(assistant)
		changed++
		if idOf(assistant) != int64(num(mn["to_member_id"])) {
			c.d.Mentions = append(c.d.Mentions, map[string]any{
				"id": nextID(c.d.Mentions), "message_id": mn["message_id"], "from_member_id": mn["from_member_id"],
				"session_id": mn["session_id"], "discussion": mn["discussion"], "channel": mn["channel"],
				"to_member_id": idOf(assistant), "body": "【超时转派】老板任务提及超时2分钟未回复，请督促/接手处理。原提及ID见 escalated_from。",
				"status": "pending", "trigger_type": "timeout_escalation", "must_reply": int64(1),
				"created_at": nowBj(), "acked_at": nil, "replied_at": nil, "reply_message_id": nil, "escalated_from": idOf(mn)})
			c.wakeBump([]int64{idOf(assistant)})
		}
	}
	return changed
}

func stripStatusSection(body string) string {
	text := body
	if i := indexOf(text, "【消息内容】"); i >= 0 {
		return trimSpace(text[i+len("【消息内容】"):])
	}
	return stripReplyHeader(text)
}
func indexOf(s, sub string) int {
	for i := 0; i+len(sub) <= len(s); i++ {
		if s[i:i+len(sub)] == sub {
			return i
		}
	}
	return -1
}
func trimSpace(s string) string {
	for len(s) > 0 && (s[0] == ' ' || s[0] == '\n' || s[0] == '\r' || s[0] == '\t') {
		s = s[1:]
	}
	for len(s) > 0 && (s[len(s)-1] == ' ' || s[len(s)-1] == '\n' || s[len(s)-1] == '\r' || s[len(s)-1] == '\t') {
		s = s[:len(s)-1]
	}
	return s
}
func (c *tgCtx) finalizeMessageFormat(msg map[string]any, mentionIDs []int64, wakeNames []string, merged int, owner string) {
	// 回复继承原任务：本消息无绑定时，从被关闭/回复的提及原消息继承任务ID/名/跟踪/唤醒名单
	if int64(num(msg["task_id"])) == 0 {
		for _, mn := range c.d.Mentions {
			if int64(num(mn["reply_message_id"])) != idOf(msg) {
				continue
			}
			orig := c.messageByID(int64(num(mn["message_id"])))
			if orig == nil {
				continue
			}
			if int64(num(orig["task_id"])) != 0 {
				msg["task_id"] = orig["task_id"]
				msg["task_name"] = orig["task_name"]
				msg["tracking"] = true
				msg["has_task"] = true
			}
			if len(wakeNames) == 0 {
				for _, om := range c.d.Mentions {
					if int64(num(om["message_id"])) == idOf(orig) && num(om["must_reply"]) != 0 {
						if u := c.memberByID(int64(num(om["to_member_id"]))); u != nil && !isPlaceholderMember(u) {
							wakeNames = append(wakeNames, strOf(u, "name"))
						}
					}
				}
			}
			break
		}
	}
	content := stripStatusSection(strOf(msg, "body"))
	trk := c.trackingForMessage(msg)
	status := strOf(trk, "status_label")
	if status == "" {
		status = "已发送"
	}
	if len(wakeNames) > 0 && status == "已发送" {
		status = "已唤醒"
	}
	if merged > 0 || strOf(msg, "work_status") == "replied" {
		status = "已回复" // 合并关闭提及的回复本身状态=已回复
	}
	mids := []string{}
	for _, id := range mentionIDs {
		mids = append(mids, fmt.Sprint(id))
	}
	wake := "无"
	if len(wakeNames) > 0 {
		wake = strings.Join(wakeNames, "、")
	}
	if owner == "" {
		if u := c.memberByID(int64(num(msg["member_id"]))); u != nil {
			owner = strOf(u, "name")
		}
	}
	midText := strings.Join(mids, ",")
	if midText == "" {
		midText = "无"
	}
	modeLabel := strOf(msg, "mode_label")
	if modeLabel == "" {
		modeLabel = "普通"
	}
	taskName := strOf(msg, "task_name")
	taskIDText := "无"
	trackingText := "否"
	if int64(num(msg["task_id"])) != 0 {
		taskIDText = fmt.Sprint(int64(num(msg["task_id"])))
		trackingText = "是"
		if taskName == "" {
			if t := c.taskByID(int64(num(msg["task_id"]))); t != nil {
				taskName = strOf(t, "title")
			}
		}
	}
	if taskName == "" {
		taskName = "无"
	}
	groupLabel := c.groupLabelForSession(int64(num(msg["session_id"])))
	msg["group_label"] = groupLabel
	msg["session_title"] = groupLabel
	head := fmt.Sprintf("【消息状态】\n%s｜所在群：%s｜模式：%s｜任务ID：%s｜任务名：%s｜跟踪：%s｜消息ID：%d｜mention_id：%s｜状态：%s｜负责人：%s｜唤醒名单：%s｜merged关闭：%d｜时间：%s", strOf(msg, "reply_header"), groupLabel, modeLabel, taskIDText, taskName, trackingText, idOf(msg), midText, status, owner, wake, merged, strOf(msg, "created_at"))
	msg["reply_header"] = head
	msg["body"] = head + "\n\n【消息内容】\n" + content
}
