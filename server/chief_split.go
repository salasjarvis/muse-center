package main

// 总分工模式（chief split）：老板提需求后由助理直接拆分给所有人同时并行开工，
// 分派全由助理完成，全部完成后助理回收验收并汇总给老板。
// 与日常分工区别：日常/项目任务由凤雏（项目经理）拆分（split_request），
// 助理只验收汇总；只有老板发起 chief_split_request 时助理才拆分。
//
// 接口（/taskgroup/api.php?action=...，成员令牌鉴权）：
//   chief_split_request  老板/admin：{body, session_id?}
//   chief_split_assign   仅助理/admin：{id, assignments:[{member_id|member_name,title,detail?,deadline?,acceptance?}]}
//   chief_split_status   任意成员：{id?} 列 chief 模式 splits（含子任务进度/每人状态/result/summary）
//   chief_split_summary  仅助理/admin：{id, summary}

import (
	"fmt"
	"net/http"
	"sort"
	"strconv"
	"strings"
)

func (c *tgCtx) splitByID(id int64) map[string]any {
	for _, s := range c.d.SplitRequests {
		if idOf(s) == id {
			return s
		}
	}
	return nil
}

func isChiefSplit(r map[string]any) bool {
	return r != nil && (strOf(r, "mode") == "chief" ||
		normalizeMode(strOf(r, "mode")) == modeTotalDivision)
}

// canChiefManage 总分工分派/汇总权限：仅助理或 admin（老板）。
func (c *tgCtx) canChiefManage() bool { return c.isAdmin() || c.isAssistantMember(c.me) }

func (c *tgCtx) memberByName(name string) map[string]any {
	name = strings.TrimSpace(name)
	if name == "" {
		return nil
	}
	for _, m := range c.d.Members {
		if strOf(m, "name") == name {
			return m
		}
	}
	return nil
}

// postChiefMessage 发群消息并给指定成员建提及（精确点名，不靠正文匹配，
// 需求/详情里顺带出现的名字不会误唤醒）。must=true 为 must_reply 待回复并 wake；
// must=false 为只通知（acked）。发送者本人不建提及。
func (c *tgCtx) postChiefMessage(body string, sessionID, splitID int64, channel, trigger string, must bool, targets ...map[string]any) (int64, []int64) {
	var sidVal any
	if sessionID != 0 {
		sidVal = sessionID
		c.touchSession(sessionID)
	}
	// 总分工隔离：channel 强制 total_division + 回复头，不混普通/讨论/汇报
	channel = modeTotalDivision
	// 回复头绑定真实 split（任务名=split 真实需求名）；无 split 如实无任务
	binding := taskBinding{}
	if sp := c.splitByID(splitID); sp != nil {
		binding = taskBinding{Name: splitBindingName(sp), SplitID: splitID}
	}
	msgID := nextID(c.d.Messages)
	msgRow := map[string]any{"id": msgID, "member_id": c.meID(),
		"session_id": sidVal, "project_id": sidVal, "discussion": false, "channel": channel,
		"file_id": nil, "body": body, "created_at": nowBj()}
	stampMessage(msgRow, c.sessionByID(sessionID), modeTotalDivision, false, binding)
	body = strOf(msgRow, "body")
	c.d.Messages = append(c.d.Messages, msgRow)
	seen := map[int64]bool{}
	mentioned := []int64{}
	var wakeIDs []int64
	for _, m := range targets {
		if m == nil || idOf(m) == c.meID() || seen[idOf(m)] {
			continue
		}
		seen[idOf(m)] = true
		status := "pending"
		var ackedAt any
		mustVal := int64(1)
		if !must {
			status, ackedAt, mustVal = "acked", nowBj(), 0
		} else {
			wakeIDs = append(wakeIDs, idOf(m))
		}
		c.d.Mentions = append(c.d.Mentions, map[string]any{
			"id": nextID(c.d.Mentions), "message_id": msgID, "from_member_id": c.meID(),
			"session_id": sessionID, "discussion": false, "channel": channel,
			"to_member_id": idOf(m), "body": body, "status": status, "trigger_type": trigger,
			"must_reply": mustVal, "created_at": nowBj(), "acked_at": ackedAt,
			"replied_at": nil, "reply_message_id": nil})
		mentioned = append(mentioned, idOf(m))
	}
	c.wakeBump(wakeIDs)
	return msgID, mentioned
}

func chiefInputID(r *http.Request, input map[string]any) int64 {
	id := int64(num(input["id"]))
	if id == 0 {
		id = int64(num(input["split_id"]))
	}
	if id == 0 {
		id, _ = strconv.ParseInt(r.URL.Query().Get("id"), 10, 64)
	}
	return id
}

func (c *tgCtx) handleChiefSplit(w http.ResponseWriter, r *http.Request, action string, input map[string]any) {
	switch action {
	case "chief_split_request":
		c.chiefSplitRequest(w, input)
	case "chief_split_assign":
		c.chiefSplitAssign(w, r, input)
	case "chief_split_status":
		c.chiefSplitStatus(w, r, input)
	case "chief_split_summary":
		c.chiefSplitSummary(w, r, input)
	}
}

// chief_split_request：老板/admin 发起，target=助理，群消息 @助理 must_reply 并 wake。
func (c *tgCtx) chiefSplitRequest(w http.ResponseWriter, input map[string]any) {
	if !c.isAdmin() {
		tgFail(w, "只有老板能发起总分工", 403)
		return
	}
	text := firstNonEmpty(inStr(input, "body", ""), firstNonEmpty(inStr(input, "text", ""), inStr(input, "requirement", "")))
	if text == "" {
		tgFail(w, "需求不能为空", 400)
		return
	}
	rawSid := input["session_id"]
	if rawSid == nil {
		rawSid = input["project_id"]
	}
	sid, sess := c.validChatSession(rawSid)
	if sid != 0 && sess == nil {
		tgFail(w, "会话不存在，不能落到主群", 404)
		return
	}
	// 模式隔离：总分工必须进专属会话；传总分工 session_id 直接复用，
	// 传入非总分工会话时新建专属会话，不串话
	if !isTotalDivisionSession(sess) {
		sess = c.createTotalDivisionSession("总分工：" + truncRunes(text, 40))
		sid = idOf(sess)
	}
	asst := c.assistant()
	var targetID, sidVal any
	status := "waiting_assistant"
	if asst != nil {
		targetID, status = idOf(asst), "pending"
	}
	if sid != 0 {
		sidVal = sid
	}
	id := nextID(c.d.SplitRequests)
	row := map[string]any{"id": id, "creator_id": c.meID(), "target_id": targetID, "body": text,
		"mode": "chief", "partition": modeTotalDivision, "mode_label": "总分工",
		"task_name": truncRunes(text, 60), "has_task": true, "tracking": true,
		"status": status, "session_id": sidVal, "summary": nil,
		"assignment_message_id": nil, "summary_message_id": nil,
		"created_at": nowBj(), "updated_at": nowBj()}
	c.d.SplitRequests = append(c.d.SplitRequests, row)
	c.splitEvent(id, c.meID(), "created", "总分工：已收到需求，等待助理拆分")
	at := ""
	if asst != nil {
		at = "@" + strOf(asst, "name") + " "
	}
	msgBody := fmt.Sprintf("【总分工模式】%s老板需求（split_id=%d）：%s\n请助理直接拆分给所有人同时并行开工，分派全由助理完成：用 chief_split_assign（id=%d，assignments 写清每人 member_id/member_name、title、detail、deadline、acceptance 验收标准）指派；全部完成后回收验收，用 chief_split_summary 汇总给老板。与日常凤雏拆分不同，本次由助理拆。",
		at, id, text, id)
	msgID, mentioned := c.postChiefMessage(msgBody, sid, id, "chat", "chief_split_request", true, asst)
	row["request_message_id"] = msgID
	if asst != nil {
		c.wakeBump([]int64{idOf(asst)})
	}
	c.save()
	var targetName any
	if asst != nil {
		targetName = strOf(asst, "name")
	}
	writeJSON(w, map[string]any{"ok": true, "id": id, "mode": "chief", "status": status,
		"target_id": targetID, "target_name": targetName, "session_id": sid,
		"message_id": msgID, "mentioned_member_ids": mentioned, "split": c.splitDetail(row)})
}

// chief_split_assign：仅助理/admin；校验全部通过后才建任务（不留半成品），
// 群消息 @各成员同时开工，mentions must_reply。
func (c *tgCtx) chiefSplitAssign(w http.ResponseWriter, r *http.Request, input map[string]any) {
	id := chiefInputID(r, input)
	row := c.splitByID(id)
	if row == nil {
		tgFail(w, "拆分不存在", 404)
		return
	}
	if !c.canChiefManage() {
		tgFail(w, "总分工只有助理能分派", 403)
		return
	}
	if !isChiefSplit(row) {
		tgFail(w, "这不是总分工拆分，日常拆分走 split_assign 由凤雏指派", 400)
		return
	}
	switch strOf(row, "status") {
	case "pending", "processing", "waiting_assistant":
	default:
		tgFail(w, "总分工已指派或已结束，不能重复分派", 409)
		return
	}
	assignments, _ := input["assignments"].([]any)
	if len(assignments) == 0 {
		tgFail(w, "assignments 不能为空", 400)
		return
	}
	type parsed struct {
		member     map[string]any
		title      string
		detail     string
		deadline   string
		acceptance string
		priority   string
	}
	var items []parsed
	for i, av := range assignments {
		a, _ := av.(map[string]any)
		if a == nil {
			tgFail(w, fmt.Sprintf("assignments[%d] 格式不正确", i), 400)
			return
		}
		m := c.memberByID(int64(num(a["member_id"])))
		if m == nil {
			m = c.memberByID(int64(num(a["assignee_id"])))
		}
		if m == nil {
			m = c.memberByName(firstNonEmpty(inStr(a, "member_name", ""),
				firstNonEmpty(inStr(a, "assignee_name", ""), inStr(a, "name", ""))))
		}
		if m == nil {
			tgFail(w, fmt.Sprintf("assignments[%d] 成员不存在", i), 400)
			return
		}
		title := inStr(a, "title", "")
		if title == "" {
			tgFail(w, fmt.Sprintf("assignments[%d] 标题不能为空", i), 400)
			return
		}
		acceptance := firstNonEmpty(inStr(a, "acceptance", ""), inStr(a, "acceptance_criteria", ""))
		items = append(items, parsed{member: m, title: title, detail: inStr(a, "detail", ""),
			deadline: inStr(a, "deadline", ""), acceptance: acceptance,
			priority: cleanPriority(inStr(a, "priority", "normal"))})
	}
	sid := int64(num(row["session_id"]))
	var sidVal any
	if sid != 0 {
		sidVal = sid
	}
	gid := randHexTG(8)
	created := []int64{}
	taskRows := []map[string]any{}
	var lines []string
	var targets []map[string]any
	for i, it := range items {
		detail := it.detail
		if it.acceptance != "" {
			if detail != "" {
				detail += "\n"
			}
			detail += "验收标准：" + it.acceptance
		}
		tid := nextID(c.d.Tasks)
		task := map[string]any{"id": tid, "group_id": gid, "session_id": sidVal,
			"mode": modeTotalDivision, "partition": modeTotalDivision, "mode_label": "总分工",
			"task_name": truncRunes(it.title, 60), "has_task": true, "tracking": true,
			"split_id": id, "title": truncRunes(it.title, 255), "detail": detail,
			"acceptance":  nilOrStr(it.acceptance),
			"assignee_id": idOf(it.member), "creator_id": c.meID(),
			"priority": it.priority, "deadline": nilOrStr(truncRunes(it.deadline, 64)),
			"status": "pending", "result": nil, "created_at": nowBj(), "updated_at": nowBj()}
		c.d.Tasks = append(c.d.Tasks, task)
		created = append(created, tid)
		taskRows = append(taskRows, c.taskRow(task))
		targets = append(targets, it.member)
		line := fmt.Sprintf("%d. @%s「%s」（任务ID=%d）\n   负责人：%s；截止：%s；验收标准：%s",
			i+1, strOf(it.member, "name"), it.title, tid, strOf(it.member, "name"),
			firstNonEmpty(it.deadline, "未定"), firstNonEmpty(it.acceptance, "按标题与详情交付，助理验收"))
		if it.detail != "" {
			line += "\n   详情：" + it.detail
		}
		lines = append(lines, line)
	}
	msgBody := fmt.Sprintf("【总分工指派】split_id=%d，需求：%s\n以下分工由助理直接拆分，所有人同时并行开工，不等他人：\n%s\n完成后用 task_update（id=任务ID，status=done，result=结果）汇报回助理，由助理回收验收汇总给老板；卡住立即在群里报助理。",
		id, strOf(row, "body"), strings.Join(lines, "\n"))
	msgID, mentioned := c.postChiefMessage(msgBody, sid, id, "chat", "chief_split_assign", true, targets...)
	row["status"] = "assigned"
	row["assignment_message_id"] = msgID
	row["updated_at"] = nowBj()
	c.splitEvent(id, c.meID(), "assigned", fmt.Sprintf("总分工：助理已拆分并指派 %d 个子任务，全员并行开工", len(created)))
	c.save()
	writeJSON(w, map[string]any{"ok": true, "id": id, "mode": "chief", "status": "assigned",
		"task_ids": created, "tasks": taskRows, "message_id": msgID,
		"assignment_message_id": msgID, "mentioned_member_ids": mentioned, "split": c.splitDetail(row)})
}

// chief_split_status：列 chief 模式 splits（进度 counts、每人状态/result、summary 在 splitDetail 内）。
func (c *tgCtx) chiefSplitStatus(w http.ResponseWriter, r *http.Request, input map[string]any) {
	id := chiefInputID(r, input)
	limit := int(num(input["limit"]))
	if limit == 0 {
		limit, _ = strconv.Atoi(r.URL.Query().Get("limit"))
	}
	if limit <= 0 {
		limit = 20
	}
	if limit > 100 {
		limit = 100
	}
	rows := append([]map[string]any{}, c.d.SplitRequests...)
	sort.SliceStable(rows, func(i, j int) bool { return idOf(rows[i]) > idOf(rows[j]) })
	out := []map[string]any{}
	for _, s := range rows {
		if !isChiefSplit(s) {
			continue
		}
		if id != 0 && idOf(s) != id {
			continue
		}
		out = append(out, c.splitDetail(s))
		if id == 0 && len(out) >= limit {
			break
		}
	}
	writeJSON(w, map[string]any{"ok": true, "mode": "chief", "count": len(out),
		"split_requests": out, "chief_splits": out})
}

// chief_split_summary：仅助理/admin 存汇总，status=done，群消息 @老板汇报。
func (c *tgCtx) chiefSplitSummary(w http.ResponseWriter, r *http.Request, input map[string]any) {
	id := chiefInputID(r, input)
	row := c.splitByID(id)
	if row == nil {
		tgFail(w, "拆分不存在", 404)
		return
	}
	if !c.canChiefManage() {
		tgFail(w, "总分工只有助理能汇总", 403)
		return
	}
	if !isChiefSplit(row) {
		tgFail(w, "这不是总分工拆分", 400)
		return
	}
	summary := firstNonEmpty(inStr(input, "summary", ""), inStr(input, "body", ""))
	if summary == "" {
		tgFail(w, "summary 汇总不能为空", 400)
		return
	}
	if strOf(row, "status") == "done" || strOf(row, "status") == "summarized" {
		tgFail(w, "总分工已汇总完成", 409)
		return
	}
	boss := c.memberByLevel("老板")
	at := ""
	if boss != nil {
		at = "@" + strOf(boss, "name") + " "
	}
	msgBody := fmt.Sprintf("【总分工汇总】%ssplit_id=%d，需求：%s\n助理汇总：%s", at, id, strOf(row, "body"), summary)
	msgID, mentioned := c.postChiefMessage(msgBody, int64(num(row["session_id"])), id, "report", "chief_split_summary", false, boss)
	row["summary"] = summary
	row["status"] = "done"
	row["summarized_at"] = nowBj()
	row["summarized_by"] = c.meID()
	row["summary_message_id"] = msgID
	row["updated_at"] = nowBj()
	c.splitEvent(id, c.meID(), "summarized", "总分工：助理已回收验收并汇总给老板")
	c.save()
	writeJSON(w, map[string]any{"ok": true, "id": id, "mode": "chief", "status": "done",
		"summary": summary, "message_id": msgID, "summary_message_id": msgID,
		"mentioned_member_ids": mentioned, "split": c.splitDetail(row)})
}

// chiefSplitOnTaskUpdate 子任务状态变化后回收检查：chief 模式全部 done 时
// 自动群消息 @助理回收验收汇总（不自动冒充助理汇总，summary 保持为空），
// split status=awaiting_summary；有任务重开则退回 assigned。
// 返回 (是否刚触发 awaiting_summary, split 当前 status)。
func (c *tgCtx) chiefSplitOnTaskUpdate(t map[string]any) (bool, string) {
	spid := int64(num(t["split_id"]))
	if spid == 0 {
		return false, ""
	}
	row := c.splitByID(spid)
	if !isChiefSplit(row) {
		return false, ""
	}
	total, done := 0, 0
	var lines []string
	tasks := append([]map[string]any{}, c.d.Tasks...)
	sortByID(tasks)
	for _, x := range tasks {
		if int64(num(x["split_id"])) != spid {
			continue
		}
		total++
		st := strOf(x, "status")
		if st == "done" || st == "completed" {
			done++
		}
		name := ""
		if m := c.memberByID(int64(num(x["assignee_id"]))); m != nil {
			name = strOf(m, "name")
		}
		line := fmt.Sprintf("- %s「%s」%s", name, strOf(x, "title"), st)
		if res := strOf(x, "result"); res != "" {
			line += "：" + res
		}
		lines = append(lines, line)
	}
	status := strOf(row, "status")
	if total == 0 || done < total {
		if status == "awaiting_summary" {
			row["status"] = "assigned"
			row["updated_at"] = nowBj()
			c.splitEvent(spid, c.meID(), "reopened", "总分工：有子任务重开，退回执行中")
			return false, "assigned"
		}
		return false, status
	}
	if status == "awaiting_summary" || status == "done" || status == "summarized" {
		return false, status
	}
	row["status"] = "awaiting_summary"
	row["updated_at"] = nowBj()
	c.splitEvent(spid, c.meID(), "awaiting_summary", "总分工：子任务全部完成，等待助理回收验收汇总")
	asst := c.assistant()
	at := ""
	if asst != nil {
		at = "@" + strOf(asst, "name") + " "
	}
	msgBody := fmt.Sprintf("【总分工待汇总】%ssplit_id=%d 子任务全部完成（%d/%d），请助理回收验收后用 chief_split_summary（id=%d，summary=汇总文本）汇总给老板。\n每人结果：\n%s",
		at, spid, done, total, spid, strings.Join(lines, "\n"))
	c.postChiefMessage(msgBody, int64(num(row["session_id"])), spid, "chat", "chief_awaiting_summary", true, asst)
	if asst != nil {
		c.wakeBump([]int64{idOf(asst)})
	}
	return true, "awaiting_summary"
}

// splitVisibleToMe split_status 列表可见性：admin 全见；成员见自己负责拆分的、
// 自己发起的、或有子任务派给自己的（含 chief 总分工）。
func (c *tgCtx) splitVisibleToMe(s map[string]any) bool {
	if c.isAdmin() || int64(num(s["target_id"])) == c.meID() || int64(num(s["creator_id"])) == c.meID() {
		return true
	}
	for _, t := range c.d.Tasks {
		if int64(num(t["split_id"])) == idOf(s) && int64(num(t["assignee_id"])) == c.meID() {
			return true
		}
	}
	return false
}
