package main

// 任务群 SSE 持久事件连接：成员不轮询、不周期 heartbeat，服务器主动推送。
// GET /taskgroup/events 与 /apps/<软件名>/taskgroup/events，成员令牌鉴权。
// 在线状态以真实连接为准；heartbeat 仅作过渡兼容并在 members 中标明 presence_mode。

import (
	"encoding/json"
	"fmt"
	"hash/fnv"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

type sseEvent struct {
	ID   uint64
	Type string
	Data map[string]any
}

type sseClient struct {
	id          uint64
	generation  uint64
	scope       string
	memberID    int64
	ch          chan sseEvent
	done        chan struct{}
	connectedAt time.Time
	closeOnce   sync.Once
	// wm 本连接已下发增量的水位：每条事件 delta 只含水位之后的新 id，不重复下发
	wm sseWatermark
}

func (c *sseClient) close() { c.closeOnce.Do(func() { close(c.done) }) }

// sseWatermark 增量水位（消息/提及/任务/文件最大 id）。
type sseWatermark struct {
	msg, mention, task, file int64
}

type sseMentionRef struct {
	id, to, messageID int64
	must              bool
}

type sseHistoryItem struct {
	id          uint64
	typ         string
	actorID     int64
	scope       string
	presenceFor int64
	// 本事件带来的增量 id（重连重放时合并成 resync delta，客户端免全量拉取）
	deltaMsgIDs   []int64
	deltaMentions []sseMentionRef
	deltaTaskIDs  []int64
	deltaFileIDs  []int64
}

var sseMu sync.Mutex
var sseSeq uint64
var sseClients = map[*sseClient]bool{}
var sseHistory []sseHistoryItem
var sseLastConnected = map[string]time.Time{}
var sseLastDisconnected = map[string]time.Time{}
var sseGenerations = map[string]uint64{}
var sseDisconnectReasons = map[string]string{}

// ssePrevWM 上一次发布时的全局水位，用于算历史事件的增量 id；
// 进程启动后首次发布/连接时以当前最大 id 初始化（历史存量不算增量）。
var ssePrevWM sseWatermark
var ssePrevWMInit bool

func sseGenerationOf(scope string, memberID int64) uint64 {
	sseMu.Lock()
	defer sseMu.Unlock()
	return sseGenerations[sseKey(scope, memberID)]
}
func sseLastDisconnectReason(scope string, memberID int64) any {
	sseMu.Lock()
	defer sseMu.Unlock()
	if r, ok := sseDisconnectReasons[sseKey(scope, memberID)]; ok && r != "" {
		return r
	}
	return nil
}

func sseKey(scope string, memberID int64) string {
	return scope + "|" + strconv.FormatInt(memberID, 10)
}

func sseConnectionCount(scope string, memberID int64) int {
	sseMu.Lock()
	defer sseMu.Unlock()
	n := 0
	for c := range sseClients {
		if c.scope == scope && c.memberID == memberID {
			n++
		}
	}
	return n
}

func sseTotalConnections() int {
	sseMu.Lock()
	defer sseMu.Unlock()
	return len(sseClients)
}

func ssePresence(scope string, m map[string]any) (connected bool, count int, mode string, lastConnected, lastDisconnected any) {
	count = sseConnectionCount(scope, idOf(m))
	connected = count > 0
	heartbeatOnline := isOnline(strOf(m, "last_seen"))
	switch {
	case isForcedOffline(m):
		mode = "forced_offline"
	case connected:
		mode = "sse"
	case heartbeatOnline:
		mode = "heartbeat"
	default:
		mode = "offline"
	}
	sseMu.Lock()
	if t, ok := sseLastConnected[sseKey(scope, idOf(m))]; ok {
		lastConnected = t.Format("2006-01-02 15:04:05")
	}
	if t, ok := sseLastDisconnected[sseKey(scope, idOf(m))]; ok {
		lastDisconnected = t.Format("2006-01-02 15:04:05")
	}
	sseMu.Unlock()
	return
}

func ackFresh(m map[string]any) bool {
	la := strOf(m, "last_ack_at")
	if la == "" {
		return false
	}
	d := time.Since(parseBj(la)).Seconds()
	return d <= 150 && d > -300
}

func sseConnectedAt(scope string, memberID int64) any {
	sseMu.Lock()
	defer sseMu.Unlock()
	var earliest time.Time
	for c := range sseClients {
		if c.scope == scope && c.memberID == memberID && (earliest.IsZero() || c.connectedAt.Before(earliest)) {
			earliest = c.connectedAt
		}
	}
	if earliest.IsZero() {
		return nil
	}
	return earliest.Format("2006-01-02 15:04:05")
}

// presenceOnline 三要素：持久连接 + ack/pong 新鲜（新守护进程）+ 未 forced_offline；
// heartbeat 仅过渡兼容（presence_mode 标明），forced_offline 时 heartbeat 不能复活。
func presenceOnline(scope string, m map[string]any) bool {
	if m == nil || isForcedOffline(m) {
		return false
	}
	if sseConnectionCount(scope, idOf(m)) > 0 {
		if strOf(m, "agent_version") == "" {
			return true // 旧客户端过渡：连接即在线
		}
		if ackFresh(m) {
			return true
		}
		if ca := sseConnectedAt(scope, idOf(m)); ca != nil {
			return time.Since(parseBj(ca.(string))) <= 150*time.Second // 连接宽限期等首次 ack
		}
		return false
	}
	return isOnline(strOf(m, "last_seen"))
}

func closeSSEClientsDelayed(scope string, memberID int64, delay time.Duration) {
	go func() {
		time.Sleep(delay)
		sseMu.Lock()
		var targets []*sseClient
		for c := range sseClients {
			if c.scope == scope && c.memberID == memberID {
				targets = append(targets, c)
			}
		}
		sseMu.Unlock()
		for _, c := range targets {
			removeSSEClientReason(c, "forced_offline")
		}
	}()
}

func maxRowID(rows []map[string]any) int64 {
	var mx int64
	for _, r := range rows {
		if idOf(r) > mx {
			mx = idOf(r)
		}
	}
	return mx
}

// sseSummaryLocked 需在 tgMu 持有时调用（读取 DB）。
func sseSummaryLocked(scope string, d *DB, memberID, actorID int64, typ string, eventID uint64) map[string]any {
	pendingMentions, pendingTasks, pendingSplits := 0, 0, 0
	for _, mn := range d.Mentions {
		if int64(num(mn["to_member_id"])) == memberID {
			st := strOf(mn, "status")
			if st == "pending" || (st == "acked" && num(mn["must_reply"]) != 0) {
				pendingMentions++
			}
		}
	}
	for _, t := range d.Tasks {
		if int64(num(t["assignee_id"])) == memberID && (strOf(t, "status") == "pending" || strOf(t, "status") == "doing") {
			pendingTasks++
		}
	}
	for _, s := range d.SplitRequests {
		if int64(num(s["target_id"])) == memberID && (strOf(s, "status") == "pending" || strOf(s, "status") == "processing") {
			pendingSplits++
		}
	}
	wakePending := wakePendingOf(d, memberID)
	connectedIDs := []int64{}
	sseMu.Lock()
	seen := map[int64]bool{}
	for c := range sseClients {
		if c.scope == scope && !seen[c.memberID] {
			seen[c.memberID] = true
			connectedIDs = append(connectedIDs, c.memberID)
		}
	}
	sseMu.Unlock()
	sort.Slice(connectedIDs, func(i, j int) bool { return connectedIDs[i] < connectedIDs[j] })
	maxMention := maxRowID(d.Mentions)
	return map[string]any{
		"type": typ, "event_id": eventID, "member_id": memberID, "actor_member_id": actorID,
		"summary_only": true,
		"watermark": map[string]any{"event_id": eventID, "max_message_id": maxRowID(d.Messages),
			"max_mention_id": maxMention, "max_task_id": maxRowID(d.Tasks), "max_split_id": maxRowID(d.SplitRequests)},
		"mention_watermark": maxMention,
		"has_work":          pendingMentions+pendingTasks+pendingSplits > 0 || wakePending,
		"wake_pending":      wakePending,
		"pending_commands":  pendingCommandsFor(d, memberID),
		"pending_mentions":  pendingMentions, "pending_tasks": pendingTasks, "pending_splits": pendingSplits,
		"pending_counts": map[string]any{"mentions": pendingMentions, "tasks": pendingTasks, "splits": pendingSplits,
			"total": pendingMentions + pendingTasks + pendingSplits},
		"max_message_id": maxRowID(d.Messages), "max_mention_id": maxRowID(d.Mentions),
		"max_task_id": maxRowID(d.Tasks), "max_split_id": maxRowID(d.SplitRequests),
		"approvals": approvalCounts(d), "max_approval_id": maxRowID(d.Approvals),
		"connected_member_ids": connectedIDs, "sse_connections": sseTotalConnections(),
		"presence_mode": "sse", "server_time": nowBj(), "free_chat_enabled": d.FreeChatEnabled, "free_chat_interval_sec": freeChatIntervalSec,
	}
}

// ---- SSE 增量 delta ----
// 现状（P2 整改前）：事件只有摘要（summary_only+水位），客户端每次都要单次拉
// my_inbox/消息全量确认新活；重放合并 resync 也只有摘要。
// 整改后：每条事件在摘要之外带 delta——本连接水位之后的新消息/任务/文件 id 与
// 本人新提及（id/消息 id/must_reply），客户端可只按 id 增量拉取/去重；
// 重连可用 Last-Event-ID 重放合并 delta，或带 since_message_id/since_mention_id
// 按业务水位补增量（服务器重启、历史淘汰后仍可补）。列表封顶，超限 truncated=true
// 表示须按 after_id/since_mention_id 全量增量拉取，不假装已给全。

const sseDeltaCap = 100

func sseCurrentWatermark(d *DB) sseWatermark {
	return sseWatermark{msg: maxRowID(d.Messages), mention: maxRowID(d.Mentions),
		task: maxRowID(d.Tasks), file: maxRowID(d.Files)}
}

type sseDeltaLists struct {
	msgIDs, taskIDs, fileIDs []int64
	mentions                 []sseMentionRef
}

// collectDeltaLocked 收集水位之后的新 id（需 tgMu 持有）；提及含全部成员，
// 下发时再按收件人过滤，历史重放同理。
func collectDeltaLocked(d *DB, base sseWatermark) sseDeltaLists {
	var out sseDeltaLists
	for _, m := range d.Messages {
		if idOf(m) > base.msg {
			out.msgIDs = append(out.msgIDs, idOf(m))
		}
	}
	for _, mn := range d.Mentions {
		if idOf(mn) > base.mention {
			out.mentions = append(out.mentions, sseMentionRef{id: idOf(mn),
				to: int64(num(mn["to_member_id"])), messageID: int64(num(mn["message_id"])),
				must: num(mn["must_reply"]) != 0})
		}
	}
	for _, t := range d.Tasks {
		if idOf(t) > base.task {
			out.taskIDs = append(out.taskIDs, idOf(t))
		}
	}
	for _, f := range d.Files {
		if idOf(f) > base.file {
			out.fileIDs = append(out.fileIDs, idOf(f))
		}
	}
	sort.Slice(out.msgIDs, func(i, j int) bool { return out.msgIDs[i] < out.msgIDs[j] })
	sort.Slice(out.taskIDs, func(i, j int) bool { return out.taskIDs[i] < out.taskIDs[j] })
	sort.Slice(out.fileIDs, func(i, j int) bool { return out.fileIDs[i] < out.fileIDs[j] })
	sort.Slice(out.mentions, func(i, j int) bool { return out.mentions[i].id < out.mentions[j].id })
	return out
}

// deltaPayload 把增量列表按收件人过滤+封顶成事件 delta 字段。
func deltaPayload(l sseDeltaLists, memberID int64, base sseWatermark) map[string]any {
	capIDs := func(ids []int64) ([]int64, bool) {
		if ids == nil {
			return []int64{}, false
		}
		if len(ids) > sseDeltaCap {
			return ids[:sseDeltaCap], true
		}
		return ids, false
	}
	msgIDs, trunc := capIDs(l.msgIDs)
	taskIDs, t2 := capIDs(l.taskIDs)
	fileIDs, t3 := capIDs(l.fileIDs)
	trunc = trunc || t2 || t3
	mentions := []map[string]any{}
	mentionCount := 0
	for _, mn := range l.mentions {
		if mn.to != memberID {
			continue
		}
		mentionCount++
		if len(mentions) < sseDeltaCap {
			mentions = append(mentions, map[string]any{"id": mn.id, "mention_id": mn.id,
				"message_id": mn.messageID, "must_reply": mn.must})
		} else {
			trunc = true
		}
	}
	return map[string]any{
		"since_message_id": base.msg, "since_mention_id": base.mention,
		"since_task_id": base.task, "since_file_id": base.file,
		"new_message_ids": msgIDs, "new_message_count": len(l.msgIDs),
		"new_mentions": mentions, "new_mention_count": mentionCount,
		"new_task_ids": taskIDs, "new_task_count": len(l.taskIDs),
		"new_file_ids": fileIDs, "new_file_count": len(l.fileIDs),
		"truncated": trunc,
	}
}

func deltaSinceLocked(d *DB, memberID int64, base sseWatermark) map[string]any {
	return deltaPayload(collectDeltaLocked(d, base), memberID, base)
}

// deltaFromHistory 合并重放历史事件的增量 id（去重、升序），按收件人过滤提及。
func deltaFromHistory(items []sseHistoryItem, memberID int64) map[string]any {
	var l sseDeltaLists
	seenMsg, seenTask, seenFile, seenMention := map[int64]bool{}, map[int64]bool{}, map[int64]bool{}, map[int64]bool{}
	for _, h := range items {
		for _, id := range h.deltaMsgIDs {
			if !seenMsg[id] {
				seenMsg[id] = true
				l.msgIDs = append(l.msgIDs, id)
			}
		}
		for _, id := range h.deltaTaskIDs {
			if !seenTask[id] {
				seenTask[id] = true
				l.taskIDs = append(l.taskIDs, id)
			}
		}
		for _, id := range h.deltaFileIDs {
			if !seenFile[id] {
				seenFile[id] = true
				l.fileIDs = append(l.fileIDs, id)
			}
		}
		for _, mn := range h.deltaMentions {
			if !seenMention[mn.id] {
				seenMention[mn.id] = true
				l.mentions = append(l.mentions, mn)
			}
		}
	}
	sort.Slice(l.msgIDs, func(i, j int) bool { return l.msgIDs[i] < l.msgIDs[j] })
	sort.Slice(l.taskIDs, func(i, j int) bool { return l.taskIDs[i] < l.taskIDs[j] })
	sort.Slice(l.fileIDs, func(i, j int) bool { return l.fileIDs[i] < l.fileIDs[j] })
	sort.Slice(l.mentions, func(i, j int) bool { return l.mentions[i].id < l.mentions[j].id })
	return deltaPayload(l, memberID, sseWatermark{})
}

// publishEventLocked 发布事件：摘要 + 本连接增量 delta；cmd 非 nil 时目标成员带命令详情。
// 需在 tgMu 持有时调用；慢客户端队列满即剔除，绝不阻塞写入方。
func publishEventLocked(scope string, d *DB, typ string, actorID int64, cmd map[string]any) uint64 {
	cur := sseCurrentWatermark(d)
	sseMu.Lock()
	sseSeq++
	id := sseSeq
	item := sseHistoryItem{id: id, typ: typ, actorID: actorID, scope: scope}
	if !ssePrevWMInit {
		ssePrevWM, ssePrevWMInit = cur, true // 存量不算增量，下一事件起准确
	}
	base := ssePrevWM
	ssePrevWM = cur
	type target struct {
		c    *sseClient
		base sseWatermark
	}
	var targets []target
	for c := range sseClients {
		if c.scope == scope {
			targets = append(targets, target{c, c.wm})
			c.wm = cur
		}
	}
	sseMu.Unlock()
	if base != cur {
		l := collectDeltaLocked(d, base)
		item.deltaMsgIDs, item.deltaMentions = l.msgIDs, l.mentions
		item.deltaTaskIDs, item.deltaFileIDs = l.taskIDs, l.fileIDs
	}
	sseMu.Lock()
	sseHistory = append(sseHistory, item)
	if len(sseHistory) > 500 {
		sseHistory = append([]sseHistoryItem{}, sseHistory[len(sseHistory)-500:]...)
	}
	sseMu.Unlock()
	for _, tg := range targets {
		data := sseSummaryLocked(scope, d, tg.c.memberID, actorID, typ, id)
		data["incremental"] = true
		data["delta"] = deltaSinceLocked(d, tg.c.memberID, tg.base)
		if cmd != nil && tg.c.memberID == int64(num(cmd["member_id"])) {
			data["command"] = commandRow(cmd)
			data["command_id"] = idOf(cmd)
			data["command_type"] = strOf(cmd, "type")
		}
		ev := sseEvent{ID: id, Type: typ, Data: data}
		select {
		case tg.c.ch <- ev:
		default:
			// 慢客户端：剔除连接，客户端自动重连后用摘要+增量恢复，不拖死服务器
			removeSSEClientReason(tg.c, "slow_client_queue_full")
		}
	}
	return id
}

// publishSSELocked 需在 tgMu 持有时调用。
func publishSSELocked(scope string, d *DB, typ string, actorID int64) uint64 {
	return publishEventLocked(scope, d, typ, actorID, nil)
}

// publishCommandLocked 推送守护命令：目标成员事件带 command 详情并需 ack；其余成员只收摘要+增量
func publishCommandLocked(scope string, d *DB, cmd map[string]any, actorID int64) {
	typ := strOf(cmd, "type")
	if typ != "wake" && typ != "offline" {
		typ = "command"
	}
	publishEventLocked(scope, d, typ, actorID, cmd)
}

func removeSSEClient(c *sseClient) { removeSSEClientReason(c, "client_disconnect") }

func removeSSEClientReason(c *sseClient, reason string) {
	sseMu.Lock()
	if sseClients[c] {
		delete(sseClients, c)
		sseLastDisconnected[sseKey(c.scope, c.memberID)] = time.Now()
		if reason != "" {
			sseDisconnectReasons[sseKey(c.scope, c.memberID)] = reason
		}
	}
	sseMu.Unlock()
	c.close()
}

func isSSEPath(p string) bool {
	return p == "/taskgroup/events" || (strings.HasPrefix(p, "/apps/") && strings.HasSuffix(p, "/taskgroup/events"))
}

// handleSSE 处理持久事件连接；scope 为 main 或 app:<软件名>
func handleSSE(w http.ResponseWriter, r *http.Request, scope string, d *DB, save func()) {
	if r.Method != http.MethodGet {
		w.WriteHeader(http.StatusMethodNotAllowed)
		writeJSON(w, map[string]any{"ok": false, "msg": "只支持 GET"})
		return
	}
	tgMu.Lock()
	me := authMember(r, d)
	if me == nil {
		tgMu.Unlock()
		if !isLoopback(r) {
			authFail(clientIP(r))
		}
		w.WriteHeader(http.StatusUnauthorized)
		writeJSON(w, map[string]any{"ok": false, "msg": "缺少令牌或令牌无效"})
		return
	}
	memberID := idOf(me)
	if isForcedOffline(me) {
		tgMu.Unlock()
		w.WriteHeader(423)
		writeJSON(w, map[string]any{"ok": false, "forced_offline": true,
			"msg": "已被老板强制离线，停止重连，等待一键唤醒后手动/监督进程重连", "server_time": nowBj()})
		return
	}
	// 令牌验证成功即记 verified_at；不刷新 last_seen，避免断线后靠 heartbeat 假在线
	changed := false
	if strOf(me, "verified_at") == "" {
		me["verified_at"] = nowBj()
		changed = true
	}
	if v := r.URL.Query().Get("agent_version"); v != "" {
		me["agent_version"] = truncRunes(v, 64)
		changed = true
	}
	if v := r.URL.Query().Get("agent_started_at"); v != "" {
		me["agent_started_at"] = truncRunes(v, 64)
		changed = true
	}
	me["last_ack_at"] = nowBj()
	if changed {
		save()
	}
	tgMu.Unlock()

	flusher, ok := w.(http.Flusher)
	if !ok {
		w.WriteHeader(http.StatusInternalServerError)
		writeJSON(w, map[string]any{"ok": false, "msg": "不支持流式连接"})
		return
	}
	// 取消服务器 WriteTimeout 对长连接的限制
	rc := http.NewResponseController(w)
	_ = rc.SetWriteDeadline(time.Time{})
	_ = rc.SetReadDeadline(time.Time{})

	// 增量水位初始化为连接时当前最大 id：存量靠 hello 摘要+业务水位补，
	// 连接后的事件 delta 只含真正新增。显式 since_message_id/since_mention_id
	// （或 after_* 别名）表示客户端已处理水位，hello/resync 据此补增量。
	explicitWM := sseWatermark{}
	hasExplicitWM := false
	var explicitSet [4]bool
	for i, kv := range []struct {
		keys []string
		dst  *int64
	}{
		{[]string{"since_message_id", "after_message_id", "after_id"}, &explicitWM.msg},
		{[]string{"since_mention_id", "after_mention_id", "mention_watermark"}, &explicitWM.mention},
		{[]string{"since_task_id", "after_task_id"}, &explicitWM.task},
		{[]string{"since_file_id", "after_file_id"}, &explicitWM.file},
	} {
		for _, k := range kv.keys {
			if v := r.URL.Query().Get(k); v != "" {
				*kv.dst, _ = strconv.ParseInt(v, 10, 64)
				hasExplicitWM, explicitSet[i] = true, true
				break
			}
		}
	}
	tgMu.Lock()
	connectWM := sseCurrentWatermark(d)
	// 未显式给水位的类别不补存量（以连接时水位为基线），只补显式类别
	if !explicitSet[0] {
		explicitWM.msg = connectWM.msg
	}
	if !explicitSet[1] {
		explicitWM.mention = connectWM.mention
	}
	if !explicitSet[2] {
		explicitWM.task = connectWM.task
	}
	if !explicitSet[3] {
		explicitWM.file = connectWM.file
	}
	sseMu.Lock()
	if !ssePrevWMInit {
		ssePrevWM, ssePrevWMInit = connectWM, true
	}
	sseMu.Unlock()
	tgMu.Unlock()
	client := &sseClient{scope: scope, memberID: memberID, ch: make(chan sseEvent, 64),
		done: make(chan struct{}), connectedAt: time.Now(), wm: connectWM}
	// N3⑤ member 去重 + 连接代次 fencing：同成员只认最新连接，旧连接以 superseded 原因关闭
	sseMu.Lock()
	sseSeq++
	client.id = sseSeq
	key := sseKey(scope, memberID)
	sseGenerations[key]++
	client.generation = sseGenerations[key]
	var superseded []*sseClient
	for c := range sseClients {
		if c.scope == scope && c.memberID == memberID {
			superseded = append(superseded, c)
		}
	}
	sseClients[client] = true
	sseLastConnected[key] = client.connectedAt
	sseMu.Unlock()
	for _, old := range superseded {
		removeSSEClientReason(old, "superseded_by_new_connection")
	}

	defer func() {
		removeSSEClientReason(client, "client_disconnect")
		// 通知其余成员 presence 变化
		tgMu.Lock()
		publishSSELocked(scope, d, "presence", memberID)
		tgMu.Unlock()
	}()

	w.Header().Set("Content-Type", "text/event-stream;charset=utf-8")
	w.Header().Set("Cache-Control", "no-cache, no-transform")
	w.Header().Set("Connection", "keep-alive")
	w.Header().Set("X-Accel-Buffering", "no")
	w.WriteHeader(http.StatusOK)

	writeEvent := func(ev sseEvent) bool {
		b, _ := json.Marshal(ev.Data)
		if _, err := fmt.Fprintf(w, "id: %d\nevent: %s\ndata: %s\n\n", ev.ID, ev.Type, b); err != nil {
			return false
		}
		flusher.Flush()
		return true
	}

	// 重连恢复：Last-Event-ID / since 之后的历史事件逐个补发（摘要按当前状态重算），
	// 历史已淘汰或无 since 时先发 hello 当前摘要，客户端据 has_work 单次拉 inbox，不漏活。
	since := uint64(0)
	if v := r.Header.Get("Last-Event-ID"); v != "" {
		since, _ = strconv.ParseUint(v, 10, 64)
	}
	if since == 0 {
		if v := r.URL.Query().Get("since"); v != "" {
			since, _ = strconv.ParseUint(v, 10, 64)
		}
	}
	tgMu.Lock()
	if since > 0 {
		sseMu.Lock()
		var replay []sseHistoryItem
		oldest := uint64(0)
		for _, h := range sseHistory {
			if h.scope != scope {
				continue
			}
			if oldest == 0 {
				oldest = h.id
			}
			if h.id > since {
				replay = append(replay, h)
			}
		}
		sseMu.Unlock()
		if oldest > 0 && since+1 < oldest {
			// 历史缺口：发 resync 摘要；有业务水位按水位补增量，否则 delta 标 truncated 须全量增量拉
			data := sseSummaryLocked(scope, d, memberID, 0, "resync", sseCurrentSeq())
			data["replay_gap"] = true
			data["incremental"] = true
			if hasExplicitWM {
				data["delta"] = deltaSinceLocked(d, memberID, explicitWM)
			} else {
				delta := deltaPayload(sseDeltaLists{}, memberID, sseWatermark{})
				delta["truncated"] = true
				data["delta"] = delta
			}
			tgMu.Unlock()
			if !writeEvent(sseEvent{ID: sseCurrentSeq(), Type: "resync", Data: data}) {
				return
			}
			tgMu.Lock()
		} else if len(replay) > 0 {
			// N3④ 重放合并为一条 resync 摘要+水位，不逐条重发，避免重复 WORK
			last := replay[len(replay)-1]
			data := sseSummaryLocked(scope, d, memberID, last.actorID, "resync", last.id)
			data["replay"] = true
			data["replay_count"] = len(replay)
			data["replay_from_event_id"] = replay[0].id
			data["replay_to_event_id"] = last.id
			data["incremental"] = true
			if hasExplicitWM {
				data["delta"] = deltaSinceLocked(d, memberID, explicitWM)
			} else {
				data["delta"] = deltaFromHistory(replay, memberID)
			}
			tgMu.Unlock()
			if !writeEvent(sseEvent{ID: last.id, Type: "resync", Data: data}) {
				return
			}
			tgMu.Lock()
		}
	}
	helloID := sseCurrentSeq()
	hello := sseSummaryLocked(scope, d, memberID, memberID, "hello", helloID)
	hello["connected"] = true
	hello["connection_generation"] = client.generation
	hello["connection_count"] = sseConnectionCount(scope, memberID)
	hello["keepalive_sec"] = 15
	hello["incremental"] = true
	if hasExplicitWM {
		hello["delta"] = deltaSinceLocked(d, memberID, explicitWM)
	} else {
		hello["delta"] = deltaPayload(sseDeltaLists{}, memberID, connectWM)
	}
	tgMu.Unlock()
	if !writeEvent(sseEvent{ID: helloID, Type: "hello", Data: hello}) {
		return
	}
	// 通知其他成员 presence（自己也会收到一条 presence，客户端可忽略无活事件）
	tgMu.Lock()
	publishSSELocked(scope, d, "presence", memberID)
	tgMu.Unlock()

	keepalive := time.NewTicker(15 * time.Second)
	defer keepalive.Stop()
	ping := time.NewTicker(60 * time.Second)
	defer ping.Stop()
	for {
		select {
		case <-r.Context().Done():
			return
		case <-client.done:
			return
		case ev := <-client.ch:
			if !writeEvent(ev) {
				removeSSEClientReason(client, "write_error")
				return
			}
		case <-ping.C:
			// 服务器主动 ping，守护进程 POST presence_ack pong；不轮询、ack 新鲜度决定真实在线
			data := map[string]any{"type": "ping", "nonce": randHexTG(8), "member_id": memberID, "server_time": nowBj()}
			if !writeEvent(sseEvent{ID: sseCurrentSeq(), Type: "ping", Data: data}) {
				return
			}
		case <-keepalive.C:
			// SSE 注释保活：不计请求、不唤醒成员、不耗 token
			if _, err := fmt.Fprintf(w, ": keepalive %s\n\n", nowBj()); err != nil {
				return
			}
			flusher.Flush()
		}
	}
}

func sseCurrentSeq() uint64 {
	sseMu.Lock()
	defer sseMu.Unlock()
	return sseSeq
}

// tgSignature 关键数据签名：写入后变化即推送事件（排除 last_seen 等心跳字段）
func tgSignature(d *DB) uint64 {
	h := fnv.New64a()
	fmt.Fprintf(h, "fc%v/%s m%d/%d msg%d/%d men%d/%d task%d/%d split%d/%d rule%d/%d mem%d/%d sess%d/%d tpl%d/%d file%d/%d disc%d/%d wake%d/%d appr%d/%d",
		d.FreeChatEnabled, d.FreeChatUpdatedAt, len(d.Members), maxRowID(d.Members), len(d.Messages), maxRowID(d.Messages),
		len(d.Mentions), maxRowID(d.Mentions), len(d.Tasks), maxRowID(d.Tasks),
		len(d.SplitRequests), maxRowID(d.SplitRequests), len(d.CustomRules), maxRowID(d.CustomRules),
		len(d.Memory), maxRowID(d.Memory), len(d.Sessions), maxRowID(d.Sessions),
		len(d.Templates), maxRowID(d.Templates), len(d.Files), maxRowID(d.Files),
		len(d.Discussions), maxRowID(d.Discussions), len(d.WakeChannels), maxRowID(d.WakeChannels),
		len(d.Approvals), maxRowID(d.Approvals))
	for _, m := range d.Members {
		fmt.Fprintf(h, "|u%d:%s:%s:%s:%s:%s:%v", idOf(m), strOf(m, "name"), strOf(m, "duty"), strOf(m, "role"), strOf(m, "verified_at"), strOf(m, "quota"), isForcedOffline(m))
	}
	for _, mn := range d.Mentions {
		fmt.Fprintf(h, "|n%d:%s:%d", idOf(mn), strOf(mn, "status"), int64(num(mn["reply_message_id"])))
	}
	for _, t := range d.Tasks {
		fmt.Fprintf(h, "|t%d:%s:%s", idOf(t), strOf(t, "status"), strOf(t, "updated_at"))
	}
	for _, s := range d.SplitRequests {
		fmt.Fprintf(h, "|s%d:%s:%s:%s:%d", idOf(s), strOf(s, "mode"), strOf(s, "status"), strOf(s, "updated_at"), len(strOf(s, "summary")))
	}
	for _, r := range d.CustomRules {
		fmt.Fprintf(h, "|r%d:%s:%s", idOf(r), strOf(r, "content"), strOf(r, "updated_at"))
	}
	for _, r := range d.RuleOverrides {
		fmt.Fprintf(h, "|o%s:%s:%s:%s", strOf(r, "key"), strOf(r, "title"), strOf(r, "body"), strOf(r, "updated_at"))
	}
	for _, r := range d.Approvals {
		fmt.Fprintf(h, "|a%s:%s:%s:%s:%s", strOf(r, "key"), strOf(r, "status"), strOf(r, "current_level"), strOf(r, "next_level"), strOf(r, "updated_at"))
	}
	return h.Sum64()
}

func sseEventTypeForAction(action string) string {
	switch action {
	case "free_chat_toggle":
		return "free_chat_changed"
	case "messages", "send":
		return "message_created"
	case "mention_reply":
		return "mention_replied"
	case "approvals", "approval_list", "report_approvals", "approval_get", "approval_status",
		"approval_upsert", "report_register", "approval_decide", "approval_approve", "approval_reject",
		"report_approve", "report_reject", "approval_confirm", "report_confirm", "approval_complete",
		"boss_decision_record", "main_chat_decision":
		return "approval_changed"
	case "delete_messages", "clear_messages":
		return "messages_deleted"
	case "tasks", "task_claim", "task_update":
		return "task_changed"
	case "split_request", "split_progress", "split_assign", "chief_split_request", "chief_split_assign", "chief_split_summary":
		return "split_changed"
	case "admin_add_rule", "rule_add", "admin_update_rule", "rule_update", "admin_delete_rule", "rule_delete", "admin_distribute_rules", "rules_distribute", "rules_update", "rules_reset":
		return "rules_changed"
	case "admin_add_member", "rename_member", "admin_rename_member", "admin_update_member", "admin_remove_member", "admin_delete_member", "admin_reset_token", "admin_set_quota", "set_duty", "admin_wake_rotate", "wake_rotate":
		return "member_changed"
	case "memory_add", "remember", "memory_update", "admin_memory_update", "memory_delete", "admin_memory_delete", "memory_clear", "admin_memory_clear":
		return "memory_changed"
	case "upload_file":
		return "file_uploaded"
	case "session_create":
		return "session_changed"
	case "templates", "template_delete":
		return "template_changed"
	case "my_inbox", "my_mentions":
		return "inbox_changed"
	default:
		return "data_changed"
	}
}
