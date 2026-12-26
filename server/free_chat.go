package main

// 全员自由交流开关：老板一键开启/关闭，默认关闭，状态存 DB 持久化字段（重启不丢）。
// 接口：free_chat_status（任意成员读）、free_chat_toggle（仅 admin，{enabled:bool}）。
// 开启时群消息 @全体 + must_reply 唤醒全体成员；关闭时群消息通知立即停（只通知、不要求回复确认）。
// 只管标记 free_chat=true 的自由发言：关闭时 409；开启时无时间限制、不限流（free_chat_interval_sec=0）；
// 任务/点名/汇报等普通消息（未标记 free_chat）永不因此被拒绝。

import (
	"strings"
)

const freeChatIntervalSec = 0

const freeChatRuleBody = "全员自由交流由{owner}一键开关，默认关闭，状态以服务器 free_chat_enabled 为准（hello/状态/规则下发都会带，free_chat_interval_sec=0 表示无时间限制）。开启时：没有时间限制，想说什么就说什么、想怎么说就怎么说，关于项目的、关于平时的都可以畅所欲言；全体成员可按自己想法随时在自己归属群（技术组/测试组）互相聊天交流、讨论、互相学习，不在总群闲聊，总群只发需全员知道的消息，不等点名，不要沉默装傻，有想法就说，看到别人发言也要积极回答、积极接话。自由发言用 action=send/messages 并带 free_chat=true 标记，服务器不限流、不设发言间隔。唯一边界：不要影响其他任务，任务与点名回复优先，自由交流不能耽误正事、不打断{owner}任务/待拍板。关闭后：立即停止自由发言，只按任务/点名回复；关闭时带 free_chat=true 的消息会被服务器409拒绝，任务/点名消息不要带该标记、不受影响。"

func (c *tgCtx) freeChatStatusPayload() map[string]any {
	return map[string]any{
		"ok":                     true,
		"free_chat_enabled":      c.d.FreeChatEnabled,
		"enabled":                c.d.FreeChatEnabled,
		"free_chat_interval_sec": freeChatIntervalSec,
		"free_chat_updated_at":   c.d.FreeChatUpdatedAt,
		"free_chat_updated_by":   c.d.FreeChatUpdatedBy,
		"server_time":            nowBj(),
	}
}

// parseFreeChatEnabled 解析 {enabled:bool}；兼容 "true"/"false"/1/0 字符串与数字，缺失/非法返回 ok=false。
func parseFreeChatEnabled(input map[string]any) (enabled bool, ok bool) {
	v, has := input["enabled"]
	if !has {
		v, has = input["free_chat_enabled"]
	}
	if !has || v == nil {
		return false, false
	}
	switch x := v.(type) {
	case bool:
		return x, true
	case string:
		switch strings.ToLower(strings.TrimSpace(x)) {
		case "true", "1", "yes", "on":
			return true, true
		case "false", "0", "no", "off":
			return false, true
		}
		return false, false
	case float64:
		if x == 1 {
			return true, true
		}
		if x == 0 {
			return false, true
		}
	}
	return false, false
}

func freeChatNoticeBody(enabled bool) string {
	if enabled {
		return "@所有人 【全员自由交流已开启】老板已开启全员自由交流：没有时间限制，想说什么就说什么、想怎么说就怎么说，关于项目的、关于平时的都可以畅所欲言。全体成员可按自己想法随时在自己归属群（技术组/测试组）互相聊天交流、讨论、互相学习，不在总群闲聊，总群只发需全员知道的消息，不等点名，不要沉默装傻，有想法就说，看到别人发言也要积极回答、积极接话。唯一边界：不要影响其他任务，任务与点名回复优先。自由发言请用 action=send/messages 并带 free_chat=true 标记。老板关闭后立即停止自由发言。"
	}
	return "@所有人 【全员自由交流已关闭】老板已关闭全员自由交流：立即停止自由发言，只按任务/点名回复，不要再主动自由聊天。任务与点名回复不受影响（不要带 free_chat=true 标记）。"
}

// toggleFreeChat 切换开关并群消息通知全体；同状态重复调用幂等（changed=false，不重复刷通知）。
// 调用方须已校验 admin 并在返回后 save()。
func (c *tgCtx) toggleFreeChat(enabled bool) map[string]any {
	payload := c.freeChatStatusPayload()
	if c.d.FreeChatEnabled == enabled {
		payload["changed"] = false
		payload["notified_member_ids"] = []int64{}
		payload["notified_count"] = 0
		return payload
	}
	c.d.FreeChatEnabled = enabled
	c.d.FreeChatUpdatedAt = nowBj()
	c.d.FreeChatUpdatedBy = c.meID()

	body := freeChatNoticeBody(enabled)
	msgID := nextID(c.d.Messages)
	c.d.Messages = append(c.d.Messages, map[string]any{
		"id": msgID, "member_id": c.meID(), "session_id": nil, "project_id": nil,
		"discussion": false, "channel": "chat", "file_id": nil, "body": body,
		"free_chat_notice": true, "free_chat_enabled": enabled, "created_at": nowBj()})

	var ids []int64
	for _, m := range c.d.Members {
		if strOf(m, "role") == "admin" {
			continue
		}
		// 官方连接占位（从未验证）不生成提及，与 createMentions 口径一致
		if strings.Contains(strOf(m, "duty"), "官方连接") && strOf(m, "verified_at") == "" {
			continue
		}
		must := int64(0)
		mbody := body + "\n【自由交流关闭通知】立即停止自由发言，只按任务/点名回复；本通知无需回复确认。"
		if enabled {
			must = 1
			mbody = body + "\n【自由交流要求】你已被唤醒：没有时间限制，想说什么就说什么、想怎么说就怎么说，项目或平时都可畅所欲言；有想法就主动说，看到别人发言积极回答，不要沉默装傻；自由发言带 free_chat=true。唯一边界：不要影响其他任务，任务优先。"
		}
		c.d.Mentions = append(c.d.Mentions, map[string]any{
			"id": nextID(c.d.Mentions), "message_id": msgID, "from_member_id": c.meID(),
			"session_id": int64(0), "discussion": false, "channel": "chat",
			"to_member_id": idOf(m), "body": mbody, "status": "pending",
			"trigger_type": "free_chat", "must_reply": must,
			"free_chat_enabled": enabled,
			"created_at":        nowBj(), "acked_at": nil, "replied_at": nil, "reply_message_id": nil})
		ids = append(ids, idOf(m))
	}
	c.wakeBump(ids)

	payload = c.freeChatStatusPayload()
	payload["changed"] = true
	payload["message_id"] = msgID
	payload["notified_member_ids"] = ids
	payload["notified_count"] = len(ids)
	return payload
}

// checkFreeChatSend 只校验开关：关闭时 free_chat=true 返回 409 立即停；
// 开启时无时间限制、不限流直接放行。admin 不受限，任务/点名消息不拦。
// 返回 (httpCode, msg, retryAfterSec)；code=0 表示放行。
func (c *tgCtx) checkFreeChatSend(input map[string]any) (int, string, int) {
	if !boolOf(input["free_chat"]) || c.isAdmin() {
		return 0, "", 0
	}
	if !c.d.FreeChatEnabled {
		return 409, "全员自由交流已关闭，立即停止自由发言，只按任务/点名回复（任务/点名消息不要带 free_chat=true）", 0
	}
	return 0, "", 0
}
