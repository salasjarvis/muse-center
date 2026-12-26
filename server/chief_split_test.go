package main

import (
	"fmt"
	"strings"
	"testing"
)

func chiefMentions(trigger string) []map[string]any {
	var out []map[string]any
	for _, mn := range db.Mentions {
		if strOf(mn, "trigger_type") == trigger {
			out = append(out, mn)
		}
	}
	return out
}

func TestChiefSplitModeFlow(t *testing.T) {
	srv := setupSSETest(t)
	db.Members = append(db.Members,
		member(4, "凤雏", "member", "fengchu-token"),
		member(5, "颜良", "member", "yanliang-token"))
	db.WakeChannels = append(db.WakeChannels, map[string]any{
		"id": int64(1), "member_id": int64(2), "wake_id_hash": sha256Hex("wake-jarvis"),
		"wake_version": int64(0)})
	normalizeDB(&db)

	// 规则：chief-split-mode 说明与日常凤雏拆分的区别
	rules := apiCall(t, srv, "rules", "boss-token", "")
	entry := builtinEntry(t, rules, "chief-split-mode")
	if body := strOf(entry, "body"); !strings.Contains(body, "凤雏拆分") ||
		!strings.Contains(body, "助理直接拆分") || !strings.Contains(body, "chief_split_summary") {
		t.Fatalf("chief rule body missing distinction: %s", body)
	}

	// 非老板不能发起总分工
	if code, _ := apiStatus(t, srv.URL, "chief_split_request", "wolong-token", `{"body":"x"}`); code != 403 {
		t.Fatalf("member chief request code=%d want 403", code)
	}

	// 老板建总分工：mode=chief、target=助理、pending、@助理 must_reply、wake 助理
	req := apiCall(t, srv, "chief_split_request", "boss-token",
		`{"body":"总分工做个大功能，参考卧龙意见"}`)
	if req["mode"] != "chief" || req["status"] != "pending" || req["target_name"] != "助理" {
		t.Fatalf("chief request = %+v", req)
	}
	splitID := int64(req["id"].(float64))
	split, _ := req["split"].(map[string]any)
	if split["mode"] != "chief" || split["status"] != "pending" || split["summary"] != nil {
		t.Fatalf("chief split detail = %+v", split)
	}
	ms := chiefMentions("chief_split_request")
	if len(ms) != 1 || int64(num(ms[0]["to_member_id"])) != 2 || num(ms[0]["must_reply"]) != 1 {
		t.Fatalf("chief request mentions = %+v, want only assistant must_reply", ms)
	}
	if v := int64(num(db.WakeChannels[0]["wake_version"])); v < 1 {
		t.Fatalf("assistant wake_version=%d, want bumped", v)
	}

	assignBody := fmt.Sprintf(`{"id":%d,"assignments":[
		{"member_id":3,"title":"后端接口","detail":"写接口","deadline":"2026-12-25 18:00","acceptance":"接口测试全过"},
		{"member_name":"潘凤","title":"测试验证","detail":"真测","deadline":"2026-12-25 20:00","acceptance":"出测试报告"}]}`, splitID)

	// 非助理（卧龙/凤雏）分派 403
	for _, tok := range []string{"wolong-token", "fengchu-token"} {
		if code, _ := apiStatus(t, srv.URL, "chief_split_assign", tok, assignBody); code != 403 {
			t.Fatalf("non-assistant assign (%s) code=%d want 403", tok, code)
		}
	}
	// 校验：成员不存在/标题为空 400 且不留半成品任务
	badAssign := fmt.Sprintf(`{"id":%d,"assignments":[{"member_id":999,"title":"x"}]}`, splitID)
	if code, _ := apiStatus(t, srv.URL, "chief_split_assign", "jarvis-token", badAssign); code != 400 {
		t.Fatalf("bad member assign code=%d want 400", code)
	}
	badTitle := fmt.Sprintf(`{"id":%d,"assignments":[{"member_id":3,"title":"  "}]}`, splitID)
	if code, _ := apiStatus(t, srv.URL, "chief_split_assign", "jarvis-token", badTitle); code != 400 {
		t.Fatalf("empty title assign code=%d want 400", code)
	}
	if len(db.Tasks) != 0 {
		t.Fatalf("failed assign must not create tasks: %+v", db.Tasks)
	}

	// 助理分派：建 tasks、群消息 @各成员并行开工、mentions must_reply、assigned
	asg := apiCall(t, srv, "chief_split_assign", "jarvis-token", assignBody)
	if asg["status"] != "assigned" || asg["assignment_message_id"] == nil {
		t.Fatalf("chief assign = %+v", asg)
	}
	taskIDs, _ := asg["task_ids"].([]any)
	if len(taskIDs) != 2 {
		t.Fatalf("task_ids = %v want 2", asg["task_ids"])
	}
	mentioned := map[int64]bool{}
	for _, mn := range chiefMentions("chief_split_assign") {
		if num(mn["must_reply"]) != 1 {
			t.Fatalf("assign mention not must_reply: %+v", mn)
		}
		mentioned[int64(num(mn["to_member_id"]))] = true
	}
	if !mentioned[3] || !mentioned[8] {
		t.Fatalf("assign mentions = %v want wolong+panfeng", mentioned)
	}
	var assignMsg string
	for _, m := range db.Messages {
		if idOf(m) == int64(num(asg["assignment_message_id"])) {
			assignMsg = strOf(m, "body")
		}
	}
	for _, want := range []string{"@卧龙", "@潘凤", "同时并行开工", "负责人：卧龙",
		"截止：2026-12-25 18:00", "验收标准：接口测试全过", "汇报回助理"} {
		if !strings.Contains(assignMsg, want) {
			t.Fatalf("assign message missing %q:\n%s", want, assignMsg)
		}
	}
	for _, task := range db.Tasks {
		if int64(num(task["split_id"])) != splitID || strOf(task, "deadline") == "" ||
			!strings.Contains(strOf(task, "detail"), "验收标准：") {
			t.Fatalf("chief task missing split/deadline/acceptance: %+v", task)
		}
	}
	// 重复分派 409
	if code, _ := apiStatus(t, srv.URL, "chief_split_assign", "jarvis-token", assignBody); code != 409 {
		t.Fatalf("re-assign code=%d want 409", code)
	}

	// chief_split_status：进度 counts、每人状态/result、summary
	st := apiCall(t, srv, "chief_split_status", "wolong-token", "")
	rows, _ := st["chief_splits"].([]any)
	if len(rows) != 1 {
		t.Fatalf("chief status rows=%v want 1", st)
	}
	row0, _ := rows[0].(map[string]any)
	counts, _ := row0["progress_counts"].(map[string]any)
	if counts["total"] != float64(2) || counts["done"] != float64(0) || row0["summary"] != nil {
		t.Fatalf("chief status counts/summary = %+v / %v", counts, row0["summary"])
	}
	// split_status 也能看到 chief（老板与被指派成员）
	for _, tok := range []string{"boss-token", "wolong-token"} {
		ss := apiCall(t, srv, "split_status", tok, "")
		found := false
		for _, x := range ss["split_requests"].([]any) {
			if x.(map[string]any)["mode"] == "chief" {
				found = true
			}
		}
		if !found {
			t.Fatalf("split_status (%s) missing chief: %+v", tok, ss)
		}
	}

	// 子任务逐个 done：未全完不触发，全完触发 awaiting_summary 且不自动冒充汇总
	t1 := int64(taskIDs[0].(float64))
	t2 := int64(taskIDs[1].(float64))
	upd := apiCall(t, srv, "task_update", "wolong-token",
		fmt.Sprintf(`{"id":%d,"status":"done","result":"接口完成，测试全过"}`, t1))
	if upd["awaiting_summary"] != false || upd["split_status"] != "assigned" {
		t.Fatalf("first done update = %+v", upd)
	}
	upd = apiCall(t, srv, "task_update", "panfeng-token",
		fmt.Sprintf(`{"id":%d,"status":"done","result":"测试通过，报告已发"}`, t2))
	if upd["awaiting_summary"] != true || upd["split_status"] != "awaiting_summary" {
		t.Fatalf("all done update = %+v, want awaiting_summary", upd)
	}
	st = apiCall(t, srv, "chief_split_status", "boss-token", fmt.Sprintf(`{"id":%d}`, splitID))
	row0 = st["chief_splits"].([]any)[0].(map[string]any)
	counts = row0["progress_counts"].(map[string]any)
	if row0["status"] != "awaiting_summary" || row0["display_status"] != "awaiting_summary" ||
		counts["done"] != float64(2) || row0["summary"] != nil {
		t.Fatalf("awaiting chief status = %+v counts=%+v", row0, counts)
	}
	results := map[string]bool{}
	for _, x := range row0["tasks"].([]any) {
		tk := x.(map[string]any)
		if tk["status"] == "done" && tk["result"] != nil && tk["result"] != "" {
			results[tk["assignee_name"].(string)] = true
		}
	}
	if !results["卧龙"] || !results["潘凤"] {
		t.Fatalf("per-member results missing: %+v", row0["tasks"])
	}
	ms = chiefMentions("chief_awaiting_summary")
	if len(ms) != 1 || int64(num(ms[0]["to_member_id"])) != 2 || num(ms[0]["must_reply"]) != 1 ||
		!strings.Contains(strOf(ms[0], "body"), "回收验收") {
		t.Fatalf("awaiting mentions = %+v, want assistant must_reply", ms)
	}

	// 非助理汇总 403；助理汇总完成：status=done、存 summary、群消息 @老板
	sumBody := fmt.Sprintf(`{"id":%d,"summary":"后端与测试均完成，验收通过"}`, splitID)
	if code, _ := apiStatus(t, srv.URL, "chief_split_summary", "wolong-token", sumBody); code != 403 {
		t.Fatalf("non-assistant summary code=%d want 403", code)
	}
	sum := apiCall(t, srv, "chief_split_summary", "jarvis-token", sumBody)
	if sum["status"] != "done" || sum["summary"] != "后端与测试均完成，验收通过" {
		t.Fatalf("chief summary = %+v", sum)
	}
	ms = chiefMentions("chief_split_summary")
	if len(ms) != 1 || int64(num(ms[0]["to_member_id"])) != 1 ||
		!strings.Contains(strOf(ms[0], "body"), "@老板") {
		t.Fatalf("summary mentions = %+v, want @boss", ms)
	}
	st = apiCall(t, srv, "chief_split_status", "boss-token", "")
	row0 = st["chief_splits"].([]any)[0].(map[string]any)
	if row0["status"] != "done" || row0["display_status"] != "done" ||
		row0["summary"] != "后端与测试均完成，验收通过" {
		t.Fatalf("summarized chief status = %+v", row0)
	}

	// 日常 split 仍走凤雏，chief 列表不混入日常
	daily := apiCall(t, srv, "split_request", "boss-token", `{"body":"日常项目"}`)
	if daily["target_name"] != "凤雏" {
		t.Fatalf("daily split target = %v want 凤雏", daily["target_name"])
	}
	if ds, _ := daily["split"].(map[string]any); ds["mode"] != "daily" {
		t.Fatalf("daily split mode = %+v", ds)
	}
	st = apiCall(t, srv, "chief_split_status", "boss-token", "")
	if rows := st["chief_splits"].([]any); len(rows) != 1 {
		t.Fatalf("chief status must exclude daily, rows=%d", len(rows))
	}
	// 助理不能用 chief_assign 指派日常拆分
	dailyAssign := fmt.Sprintf(`{"id":%d,"assignments":[{"member_id":3,"title":"x"}]}`,
		int64(daily["id"].(float64)))
	if code, _ := apiStatus(t, srv.URL, "chief_split_assign", "jarvis-token", dailyAssign); code != 400 {
		t.Fatalf("chief assign on daily code=%d want 400", code)
	}
}
