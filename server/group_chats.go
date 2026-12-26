package main

// 分组群聊（2026-12-25 老板定）：总群(id0)只任务/结果不闲聊；
// 技术组卧龙组长带颜良/文丑/子龙；测试组潘凤组长带马超；
// 凤雏项目经理每群监督；老板/助理每群都在。平时在自己归属群聊天。
// 隔离口径：只有本组成员、老板、助理、凤雏可读/发言/上传/被唤醒，跨组不可见不可达。
var groupChatDefs = []struct {
	Scope, Title, Leader string
	Pin                  int64
	Members              []string
	Roles                map[string]string
}{
	{"tech", "技术组", "卧龙", 1, []string{"卧龙", "颜良", "文丑", "子龙", "凤雏"},
		map[string]string{"老板": "老板", "助理": "助理·总负责", "卧龙": "组长·技术部长", "颜良": "技术组员", "文丑": "技术组员", "子龙": "技术组员", "凤雏": "项目经理·监督"}},
	{"test", "测试组", "潘凤", 2, []string{"潘凤", "马超", "凤雏"},
		map[string]string{"老板": "老板", "助理": "助理·总负责", "潘凤": "组长·测试验证", "马超": "测试验证", "凤雏": "项目经理·监督"}},
}

// groupLabelForSession 所在群统一口径：0=总群，tech=技术组，test=测试组；
// 其他会话显示会话标题，消息状态/提及/接口同源，防串群看错。
func (c *tgCtx) groupLabelForSession(sessionID int64) string {
	if sessionID == 0 {
		return "总群"
	}
	sess := c.sessionByID(sessionID)
	if sess == nil {
		return "总群"
	}
	switch strOf(sess, "group_scope") {
	case "tech":
		return "技术组"
	case "test":
		return "测试组"
	}
	if t := strOf(sess, "title"); t != "" {
		return t
	}
	return "项目会话"
}
func groupDefOf(sess map[string]any) (scope string, ok bool) {
	if sess == nil {
		return "", false
	}
	scope = strOf(sess, "group_scope")
	return scope, scope != ""
}

func isGroupSession(sess map[string]any) bool {
	_, ok := groupDefOf(sess)
	return ok
}

// memberCanAccessGroup 老板(admin)/助理/凤雏每组可达；其余仅本组成员。
func memberCanAccessGroup(m map[string]any, sess map[string]any) bool {
	scope, ok := groupDefOf(sess)
	if !ok {
		return true
	}
	if m == nil {
		return false
	}
	if strOf(m, "role") == "admin" {
		return true
	}
	name := strOf(m, "name")
	if name == "老板" || name == "助理" || name == "凤雏" {
		return true
	}
	for _, def := range groupChatDefs {
		if def.Scope == scope {
			for _, n := range def.Members {
				if n == name {
					return true
				}
			}
		}
	}
	return false
}

func (c *tgCtx) canAccessGroup(sess map[string]any) bool {
	if !isGroupSession(sess) {
		return true
	}
	if c.isAdmin() {
		return true
	}
	return memberCanAccessGroup(c.me, sess)
}

func (c *tgCtx) canReadGroup(sess map[string]any) bool { return c.canAccessGroup(sess) }

// canPostGroup 非分组会话放行；分组会话仅本组成员+老板+助理+凤雏可发。
func (c *tgCtx) canPostGroup(sess map[string]any) bool { return c.canAccessGroup(sess) }

func (c *tgCtx) inaccessibleGroupSessionIDs() map[int64]bool {
	out := map[int64]bool{}
	for _, s := range c.d.Sessions {
		if isGroupSession(s) && !c.canAccessGroup(s) {
			out[idOf(s)] = true
		}
	}
	return out
}

// approvalSessionFor 上报/批准/回执等结构化消息落点：
// 发送人不在该分组时改落总聊天(0)，批准链照常流转，但不串进分组群
// （2026-12-25 颜良回执落测试组、卧龙批准落测试组即此漏洞）。
func (c *tgCtx) approvalSessionFor(sender map[string]any, sessionID int64) int64 {
	if sessionID == 0 {
		return 0
	}
	sess := c.sessionByID(sessionID)
	if isGroupSession(sess) && !memberCanAccessGroup(sender, sess) {
		return 0
	}
	return sessionID
}

// mentionSessionFor 提及落点：收件人不在该分组时改落总聊天，避免跨组待回复。
func (c *tgCtx) mentionSessionFor(to map[string]any, sessionID int64) int64 {
	if sessionID == 0 {
		return 0
	}
	sess := c.sessionByID(sessionID)
	if isGroupSession(sess) && !memberCanAccessGroup(to, sess) {
		return 0
	}
	return sessionID
}

func (c *tgCtx) ensureGroupSessions() bool {
	changed := false
	set := func(s map[string]any, k string, v any) {
		if !deepEqualAny(s[k], v) {
			s[k] = v
			changed = true
		}
	}
	for _, def := range groupChatDefs {
		var found map[string]any
		for _, s := range c.d.Sessions {
			if strOf(s, "group_scope") == def.Scope {
				found = s
				break
			}
		}
		if found == nil {
			found = map[string]any{"id": nextID(c.d.Sessions), "kind": "chat",
				"title": def.Title, "status": "active", "creator_id": c.meID(),
				"created_at": nowBj(), "updated_at": nowBj()}
			found["project_id"] = found["id"]
			c.d.Sessions = append(c.d.Sessions, found)
			changed = true
		}
		names := []any{"老板", "助理"}
		for _, n := range def.Members {
			names = append(names, n)
		}
		roles := map[string]any{}
		for k, v := range def.Roles {
			roles[k] = v
		}
		set(found, "group_scope", def.Scope)
		set(found, "chat_scope", "group")
		set(found, "scope", "group")
		set(found, "is_group_chat", true)
		set(found, "leader", def.Leader)
		set(found, "member_names", names)
		set(found, "member_roles", roles)
		set(found, "title", def.Title)
		set(found, "kind", "chat")
		set(found, "status", "active")
		set(found, "supervisors", []any{"老板", "助理", "凤雏"})
		set(found, "pinned", true)
		set(found, "pin_order", float64(def.Pin))
		set(found, "sort_order", float64(def.Pin))
		set(found, "protected", true)
		set(found, "deletable", false)
		set(found, "fixed", true)
	}
	// 历史跨组清理：隔离生效前/回执绕过落进分组群的跨组成员消息迁回总聊天，
	// 跨组待回复提及改落总聊天；内容不删，只换会话归属。
	groupSess := map[int64]map[string]any{}
	for _, s := range c.d.Sessions {
		if isGroupSession(s) {
			groupSess[idOf(s)] = s
		}
	}
	if len(groupSess) > 0 {
		for _, m := range c.d.Messages {
			sess := groupSess[int64(num(m["session_id"]))]
			if sess == nil {
				continue
			}
			sender := c.memberByID(int64(num(m["member_id"])))
			if sender != nil && !memberCanAccessGroup(sender, sess) {
				m["session_id"] = nil
				m["project_id"] = nil
				changed = true
			}
		}
		for _, mn := range c.d.Mentions {
			sess := groupSess[int64(num(mn["session_id"]))]
			if sess == nil {
				continue
			}
			to := c.memberByID(int64(num(mn["to_member_id"])))
			if to != nil && !memberCanAccessGroup(to, sess) {
				mn["session_id"] = nil
				changed = true
			}
		}
	}
	return changed
}

func deepEqualAny(a, b any) bool {
	switch bv := b.(type) {
	case []any:
		av, ok := a.([]any)
		if !ok || len(av) != len(bv) {
			return false
		}
		for i := range bv {
			if !deepEqualAny(av[i], bv[i]) {
				return false
			}
		}
		return true
	case map[string]any:
		av, ok := a.(map[string]any)
		if !ok || len(av) != len(bv) {
			return false
		}
		for k, v := range bv {
			if !deepEqualAny(av[k], v) {
				return false
			}
		}
		return true
	default:
		return a == b
	}
}
