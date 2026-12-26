package main

import (
	"encoding/json"
	"net/http"
	"strings"
	"testing"
)

func TestDivisionRulesAndSplitTarget(t *testing.T) {
	srv := setupSSETest(t)
	db.Members = append(db.Members, member(4, "凤雏", "member", "fengchu-token"))
	db.CustomRules = []map[string]any{
		{"id": int64(1), "content": "【分工内容】助理：只负责验收项目。凤雏（项目经理）：拆分。潘凤（测试兼检验员）：测试。", "enabled": int64(1)},
		{"id": int64(2), "content": "保留的自定义规则", "enabled": int64(1)},
	}
	normalizeDB(&db)
	if len(db.CustomRules) != 1 || strOf(db.CustomRules[0], "content") != "保留的自定义规则" {
		t.Fatalf("duplicate division custom rule not cleaned: %+v", db.CustomRules)
	}

	rules := apiCall(t, srv, "rules", "boss-token", "")
	rule, _ := rules["rule"].(string)
	for _, want := range []string{
		"【分工与汇报】", "助理（Jarvis）只负责验收项目", "不拆分项目、不安排日常任务",
		"凤雏是项目经理", "卧龙是技术部部长", "颜良、文丑是技术组成员",
		"潘凤是测试兼检验员", "未通过测试或助理验收，不得报完成",
	} {
		if !strings.Contains(rule, want) {
			t.Fatalf("rules missing %q", want)
		}
	}
	for _, banned := range []string{"总指挥拆分", "主动拆分安排成员", "拆分需求只私发总指挥"} {
		if strings.Contains(rule, banned) {
			t.Fatalf("rules still contain old division %q", banned)
		}
	}

	split := apiCall(t, srv, "split_request", "boss-token", `{"body":"测试项目"}`)
	if split["target_name"] != "凤雏" {
		t.Fatalf("split target = %v, want 凤雏", split["target_name"])
	}
}

func apiStatus(t *testing.T, srvURL, action, token, body string) (int, map[string]any) {
	t.Helper()
	method := "GET"
	if body != "" {
		method = "POST"
	}
	req, _ := http.NewRequest(method, srvURL+"/taskgroup/api.php?action="+action, strings.NewReader(body))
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

func builtinEntry(t *testing.T, payload map[string]any, key string) map[string]any {
	t.Helper()
	for _, x := range payload["builtin"].([]any) {
		e := x.(map[string]any)
		if e["key"] == key {
			return e
		}
	}
	t.Fatalf("builtin key %q not found", key)
	return nil
}

func TestRuleOverridesUpdateResetPermissionsValidation(t *testing.T) {
	srv := setupSSETest(t)
	db.WakeChannels = []map[string]any{{"id": int64(1), "member_id": int64(3), "wake_id_hash": sha256Hex("wake-wolong"), "wake_version": int64(7)}}
	normalizeDB(&db)

	// GET rules：稳定 key、editable、default 字段齐全且 key 不重复
	rules := apiCall(t, srv, "rules", "boss-token", "")
	seen := map[string]bool{}
	for _, x := range rules["builtin"].([]any) {
		e := x.(map[string]any)
		k, _ := e["key"].(string)
		if k == "" || seen[k] || e["editable"] != true || e["overridden"] != false ||
			e["title"] != e["default_title"] || e["body"] != e["default_body"] {
			t.Fatalf("bad builtin entry %+v", e)
		}
		seen[k] = true
	}
	if len(seen) != len(builtinRules) {
		t.Fatalf("builtin count %d want %d", len(seen), len(builtinRules))
	}
	orig := builtinEntry(t, rules, "tone")

	// 权限：普通成员 403，无/错令牌 401（update 与 reset 都验）
	for _, action := range []string{"rules_update", "rules_reset"} {
		body := `{"key":"tone","title":"x","body":"y"}`
		if code, _ := apiStatus(t, srv.URL, action, "wolong-token", body); code != 403 {
			t.Fatalf("%s member code=%d want 403", action, code)
		}
		for _, tok := range []string{"", "wrong-token"} {
			if code, _ := apiStatus(t, srv.URL, action, tok, body); code != 401 {
				t.Fatalf("%s tok=%q code=%d want 401", action, tok, code)
			}
		}
	}
	// 校验：key 不存在 404，空/超长标题正文 400
	bad := []struct {
		action, body string
		code         int
	}{
		{"rules_update", `{"key":"no-such","title":"x","body":"y"}`, 404},
		{"rules_reset", `{"key":"no-such"}`, 404},
		{"rules_update", `{"key":"tone","title":"  ","body":"y"}`, 400},
		{"rules_update", `{"key":"tone","title":"x","body":""}`, 400},
		{"rules_update", `{"key":"tone","title":"` + strings.Repeat("题", 81) + `","body":"y"}`, 400},
		{"rules_update", `{"key":"tone","title":"x","body":"` + strings.Repeat("文", 4001) + `"}`, 400},
	}
	for _, b := range bad {
		if code, m := apiStatus(t, srv.URL, b.action, "boss-token", b.body); code != b.code {
			t.Fatalf("%s %s code=%d want %d (%v)", b.action, b.body[:40], code, b.code, m)
		}
	}
	if len(db.RuleOverrides) != 0 {
		t.Fatalf("failed validation must not save override: %+v", db.RuleOverrides)
	}

	// override 生效 + SSE rules_changed + wake 递增 + rule mention
	wolong := connectSSE(t, srv.URL+"/taskgroup/events", "wolong-token", 0)
	waitEvent(t, wolong, "hello")
	upd := apiCall(t, srv, "rules_update", "boss-token",
		`{"key":"tone","title":"语气·{owner}定","body":"按{owner}的新语气规则回复，温柔专业。"}`)
	waitEvent(t, wolong, "rules_changed")
	if upd["overridden"] != true {
		t.Fatalf("update payload %+v", upd)
	}
	e := builtinEntry(t, upd, "tone")
	if e["overridden"] != true || e["title"] != "语气·群主「老板」定" ||
		e["body"] != "按群主「老板」的新语气规则回复，温柔专业。" ||
		e["default_title"] != orig["default_title"] || e["default_body"] != orig["default_body"] {
		t.Fatalf("overridden entry %+v orig %+v", e, orig)
	}
	if !strings.Contains(upd["rule"].(string), "【语气·群主「老板」定】按群主「老板」的新语气规则回复") {
		t.Fatalf("groupRule not overridden: %s", upd["rule"])
	}
	inbox := apiCall(t, srv, "my_inbox", "wolong-token", "")
	if !strings.Contains(inbox["rule"].(string), "新语气规则") {
		t.Fatalf("my_inbox rule not overridden")
	}
	if got := int64(num(db.WakeChannels[0]["wake_version"])); got != 8 {
		t.Fatalf("wake_version=%d want 8", got)
	}
	ruleMentions := 0
	for _, mn := range db.Mentions {
		if strOf(mn, "trigger_type") == "rule" && int64(num(mn["to_member_id"])) == 3 {
			ruleMentions++
		}
	}
	if ruleMentions != 1 {
		t.Fatalf("rule mentions for wolong=%d want 1", ruleMentions)
	}

	// 边界值 80/4000 可存，再 reset 恢复默认原文一致
	apiCall(t, srv, "rules_update", "boss-token",
		`{"key":"tone","title":"`+strings.Repeat("题", 80)+`","body":"`+strings.Repeat("文", 4000)+`"}`)
	if len(db.RuleOverrides) != 1 {
		t.Fatalf("upsert must keep one override per key: %d", len(db.RuleOverrides))
	}
	rst := apiCall(t, srv, "rules_reset", "boss-token", `{"key":"tone"}`)
	waitEvent(t, wolong, "rules_changed")
	if rst["overridden"] != false || rst["was_overridden"] != true || len(db.RuleOverrides) != 0 {
		t.Fatalf("reset payload %+v overrides=%v", rst, db.RuleOverrides)
	}
	after := builtinEntry(t, apiCall(t, srv, "rules", "boss-token", ""), "tone")
	if after["title"] != orig["title"] || after["body"] != orig["body"] || after["overridden"] != false {
		t.Fatalf("reset not back to original: %+v vs %+v", after, orig)
	}
	// 无覆盖 reset 幂等
	rst2 := apiCall(t, srv, "rules_reset", "boss-token", `{"key":"tone"}`)
	if rst2["was_overridden"] != false {
		t.Fatalf("idempotent reset %+v", rst2)
	}
	wolong.resp.Body.Close()
}

func TestRuleOverridesPersistenceImportExportIsolation(t *testing.T) {
	srv := setupSSETest(t)
	apiCall(t, srv, "rules_update", "boss-token", `{"key":"keepalive","title":"保活·新","body":"新保活规则 {owner}"}`)

	// JSON 持久化：saveDB 后清空内存再 loadDB，override 仍在
	saveDB()
	saved := db.RuleOverrides
	db.RuleOverrides = nil
	loadDB()
	if len(db.RuleOverrides) != 1 || strOf(db.RuleOverrides[0], "key") != "keepalive" {
		t.Fatalf("JSON persistence lost override: %+v (saved %+v)", db.RuleOverrides, saved)
	}

	// 主导出含 rule_overrides，导入去重（一 key 一条、后导入胜）
	bundle := exportBundle()
	tables := bundle["tables"].(map[string]any)
	if rows, ok := tables["rule_overrides"].([]map[string]any); !ok || len(rows) != 1 {
		t.Fatalf("export missing rule_overrides: %v", tables["rule_overrides"])
	}
	if counts()["rule_overrides"] != 1 {
		t.Fatalf("counts rule_overrides=%d", counts()["rule_overrides"])
	}
	raw, _ := json.Marshal(bundle)
	if _, err := importBundle(raw); err != nil {
		t.Fatal(err)
	}
	if _, err := importBundle(raw); err != nil {
		t.Fatal(err)
	}
	if len(db.RuleOverrides) != 1 {
		t.Fatalf("import must dedupe by key, got %d", len(db.RuleOverrides))
	}

	// 隔离空间：exportOf/importInto 同样带 rule_overrides 且互不串
	iso := &DB{Members: []map[string]any{member(1, "隔离老板", "admin", "iso-token")}}
	normalizeDB(iso)
	if err := importInto(iso, raw); err != nil {
		t.Fatal(err)
	}
	if len(iso.RuleOverrides) != 1 || strOf(iso.RuleOverrides[0], "title") != "保活·新" {
		t.Fatalf("isolation import lost override: %+v", iso.RuleOverrides)
	}
	isoBundle := exportOf(iso)
	if rows := isoBundle["tables"].(map[string]any)["rule_overrides"].([]map[string]any); len(rows) != 1 {
		t.Fatalf("isolation export missing rule_overrides")
	}
	if countsOf(iso)["rule_overrides"] != 1 {
		t.Fatalf("isolation counts wrong")
	}
	// 直接 DB 格式导入也带
	direct, _ := json.Marshal(DB{RuleOverrides: []map[string]any{{"key": "tone", "title": "直", "body": "直导"}}})
	iso2 := &DB{}
	normalizeDB(iso2)
	if err := importInto(iso2, direct); err != nil || len(iso2.RuleOverrides) != 1 {
		t.Fatalf("direct DB import: err=%v rows=%+v", err, iso2.RuleOverrides)
	}
}

func TestDiscussWakesAllExternalMembers(t *testing.T) {
	srv := setupSSETest(t)
	// 五名外部成员 + 已验证官方连接文丑 + 未验证占位成员
	wenchou := member(6, "文丑", "member", "wenchou-token")
	wenchou["duty"] = "官方连接·Jarvis转发"
	placeholder := member(10, "1", "member", "placeholder-token")
	placeholder["duty"] = "官方连接·Jarvis转发"
	placeholder["verified_at"] = nil
	db.Members = append(db.Members,
		member(4, "凤雏", "member", "fengchu-token"),
		member(5, "颜良", "member", "yanliang-token"),
		wenchou, placeholder)
	db.WakeChannels = []map[string]any{{"id": int64(1), "member_id": int64(8), "wake_id_hash": sha256Hex("wake-pan"), "wake_version": int64(3)}}
	normalizeDB(&db)

	wolong := connectSSE(t, srv.URL+"/taskgroup/events", "wolong-token", 0)
	waitEvent(t, wolong, "hello")

	// 老板 /discuss：助理+五名外部全员 must_reply pending，不给老板/占位
	res := apiCall(t, srv, "messages", "boss-token", `{"body":"/discuss 本地模拟安卓测试吗"}`)
	ev := waitEvent(t, wolong, "message_created")
	if ev["has_work"] != true || ev["pending_mentions"].(float64) < 1 {
		t.Fatalf("discuss SSE event %+v", ev)
	}
	got := map[int64]map[string]any{}
	for _, mn := range db.Mentions {
		if int64(num(mn["message_id"])) == int64(num(res["id"])) {
			got[int64(num(mn["to_member_id"]))] = mn
		}
	}
	for _, id := range []int64{2, 3, 4, 5, 6, 8} {
		mn := got[id]
		if mn == nil || strOf(mn, "trigger_type") != "discussion" || num(mn["must_reply"]) != 1 ||
			strOf(mn, "status") != "pending" || !strings.Contains(strOf(mn, "body"), "必须结合你的分工回复一次") {
			t.Fatalf("discuss mention for %d: %+v", id, mn)
		}
	}
	if got[1] != nil || got[10] != nil || len(got) != 6 {
		t.Fatalf("discuss targets wrong: %v", got)
	}
	if v := int64(num(db.WakeChannels[0]["wake_version"])); v != 4 {
		t.Fatalf("offline panfeng wake_version=%d want 4 (pending retained)", v)
	}
	// 离线潘凤 inbox 仍有待回复
	inbox := apiCall(t, srv, "my_inbox", "panfeng-token", "")
	if inbox["has_work"] != true || !strings.Contains(inbox["reply_hint"].(string), "讨论提及必须回复") {
		t.Fatalf("panfeng inbox %+v", inbox)
	}

	// 成员发起 /discuss：不给发送者自己，其余全员唤醒
	res2 := apiCall(t, srv, "messages", "wolong-token", `{"body":"/discuss 成员发起的话题"}`)
	ids := map[int64]bool{}
	for _, mn := range db.Mentions {
		if int64(num(mn["message_id"])) == int64(num(res2["id"])) {
			ids[int64(num(mn["to_member_id"]))] = true
			if num(mn["must_reply"]) != 1 {
				t.Fatalf("member discuss must_reply %+v", mn)
			}
		}
	}
	if ids[3] || ids[1] || ids[10] || !ids[2] || !ids[4] || !ids[5] || !ids[6] || !ids[8] {
		t.Fatalf("member discuss targets %v", ids)
	}

	// 批准/停止不唤醒：must_reply=0、acked、wake_version 不递增；停止关闭未回复讨论提及
	beforeWake := int64(num(db.WakeChannels[0]["wake_version"]))
	for _, body := range []string{"【批准通过】按讨论结论执行", "【停止全部对话】"} {
		r := apiCall(t, srv, "messages", "boss-token", `{"body":"`+body+`"}`)
		for _, mn := range db.Mentions {
			if int64(num(mn["message_id"])) == int64(num(r["id"])) &&
				(num(mn["must_reply"]) != 0 || strOf(mn, "status") != "acked") {
				t.Fatalf("approve/stop must not wake: %+v", mn)
			}
		}
	}
	if v := int64(num(db.WakeChannels[0]["wake_version"])); v != beforeWake {
		t.Fatalf("approve/stop bumped wake %d -> %d", beforeWake, v)
	}
	for _, mn := range db.Mentions {
		if strOf(mn, "trigger_type") == "discussion" && strOf(mn, "status") == "pending" {
			t.Fatalf("stop must close pending discussion mentions: %+v", mn)
		}
	}
	wolong.resp.Body.Close()
}

func TestAssistantJudgmentRule(t *testing.T) {
	for _, r := range builtinRules {
		if r.Key == "assistant-judgment" {
			for _, want := range []string{"成员普通说话与汇报结果末尾不加", "成员预填助理判断不显示", "只在助理问老板", "是否可执行", "为什么能执行或为什么不能执行", "风险", "建议批准或驳回", "群里批准状态同步手机", "不再停在处理中", "主聊天拍板同步手机待拍板", "boss_decision_record", "main_chat_decision", "下层事项不能用此跳级", "重复记录服务器拒绝 409"} {
				if !strings.Contains(r.Body, want) {
					t.Fatalf("rule missing %s", want)
				}
			}
			return
		}
	}
	t.Fatal("assistant-judgment rule missing")
}
