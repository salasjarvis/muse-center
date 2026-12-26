package main

import "testing"

// 截图场景回归：待拍板与报告老板不一致、未读假计数、boss-reject-sync-test 残留、
// 待补理由与待老板并存。服务器口径：boss_pending 只含助理提交+当前层老板+理由齐全；
// 待补理由 status=awaiting_reason 且 boss_pending=false；sync-test 归档不计数；
// 列表行 read/processed/archived 与 approval_counts/approval_list_counts 逐行一致。
func TestBossPendingCountsAwaitingReasonAndSyncTestArchived(t *testing.T) {
	srv := setupSSETest(t)
	addChainMembers()

	// 下层待处理（不进老板待拍板）
	apiCall(t, srv, "report_submit", "yanliang-token",
		`{"key":"lower-count-1","title":"下层事项","body":"数据齐全"}`)
	// 真老板待拍板：助理提交重大带判断
	reg := apiCall(t, srv, "report_submit", "jarvis-token",
		`{"key":"boss-real-1","title":"换服务器方案","body":"重大事项请老板拍板","type":"major","assistant_judgment":"可执行，风险可控，建议批准"}`)
	a := approvalOf(t, reg)
	if a["boss_pending"] != true || a["assistant_submitted"] != true ||
		a["awaiting_reason"] != false || a["status"] != "pending" ||
		a["read"] != false || a["unread"] != true || a["processed"] != false || a["archived"] != false {
		t.Fatalf("real boss pending row %+v", a)
	}
	// 测试残留：key 含 sync-test，即使助理提交重大带判断也不进待拍板
	reg = apiCall(t, srv, "report_submit", "jarvis-token",
		`{"key":"boss-reject-sync-test","title":"同步测试残留","body":"重大事项请老板拍板","type":"major","assistant_judgment":"建议驳回"}`)
	a = approvalOf(t, reg)
	if a["boss_pending"] != false || a["is_test"] != true || a["test"] != true ||
		a["archived"] != true || a["status"] != "archived" || a["read"] != true ||
		a["unread"] != false || a["awaiting_approval"] != false {
		t.Fatalf("sync-test archived row %+v", a)
	}
	// 待补理由：助理提交重大无判断无理由，不进老板待拍板，状态明确 awaiting_reason
	reg = apiCall(t, srv, "report_submit", "jarvis-token",
		`{"key":"boss-no-reason-1","title":"理由不齐重大事项","body":"重大事项请老板拍板","type":"major"}`)
	a = approvalOf(t, reg)
	if a["boss_pending"] != false || a["awaiting_reason"] != true ||
		a["status"] != "awaiting_reason" || a["current_level"] != "老板" ||
		a["pending_decision"] != "approve" || a["pending_decision_by_name"] != "助理" ||
		a["reason_complete"] != false || a["awaiting_approval"] != false {
		t.Fatalf("awaiting reason row %+v", a)
	}
	// 已处理完：不算未读
	apiCall(t, srv, "report_submit", "jarvis-token",
		`{"key":"done-count-1","title":"日常汇总","body":"普通汇总"}`)

	// 列表与计数一致：boss_pending 只 1（真事项），pending 不含待补理由/测试残留，
	// unread 只含真未决（下层+真老板+待补理由），已处理/测试残留不凑未读
	list := apiCall(t, srv, "approvals", "boss-token", "")
	rows := list["approvals"].([]any)
	counts := list["approval_counts"].(map[string]any)
	listCounts := list["approval_list_counts"].(map[string]any)
	if counts["boss_pending"].(float64) != 1 || list["boss_pending"].(float64) != 1 ||
		list["boss_pending_total"].(float64) != 1 || listCounts["boss_pending"].(float64) != 1 {
		t.Fatalf("boss_pending counts list=%+v counts=%+v listCounts=%+v", list["boss_pending"], counts, listCounts)
	}
	if counts["awaiting_reason"].(float64) != 1 || counts["test_archived"].(float64) != 1 ||
		counts["pending"].(float64) != 2 || counts["unread"].(float64) != 3 ||
		counts["processed"].(float64) != 1 || counts["archived"].(float64) != 1 {
		t.Fatalf("approval counts %+v", counts)
	}
	// 逐行复算与服务器计数一致
	bossInRows, unreadInRows := 0, 0
	for _, x := range rows {
		r := x.(map[string]any)
		for _, k := range []string{"boss_pending", "assistant_submitted", "awaiting_reason",
			"status", "read", "processed", "archived", "is_test"} {
			if _, ok := r[k]; !ok {
				t.Fatalf("row missing %s: %+v", k, r)
			}
		}
		if r["boss_pending"] == true {
			bossInRows++
			if r["assistant_submitted"] != true || r["current_level"] != "老板" ||
				r["awaiting_reason"] != false || r["reason_complete"] != true {
				t.Fatalf("boss_pending row not assistant/boss/reason-complete %+v", r)
			}
		}
		if r["awaiting_reason"] == true && (r["boss_pending"] != false || r["status"] != "awaiting_reason") {
			t.Fatalf("awaiting_reason must not coexist with boss pending %+v", r)
		}
		if r["unread"] == true {
			unreadInRows++
		}
	}
	if bossInRows != 1 || unreadInRows != 3 {
		t.Fatalf("row recount boss=%d unread=%d rows=%+v", bossInRows, unreadInRows, rows)
	}
	// 过滤口径：pending 不含待补理由/测试，awaiting_reason/archived/boss_pending 单独可查
	if n := apiCall(t, srv, "approvals&status=pending", "boss-token", "")["count"].(float64); n != 2 {
		t.Fatalf("status=pending count=%v want 2", n)
	}
	if n := apiCall(t, srv, "approvals&status=awaiting_reason", "boss-token", "")["count"].(float64); n != 1 {
		t.Fatalf("status=awaiting_reason count=%v want 1", n)
	}
	if n := apiCall(t, srv, "approvals&status=archived", "boss-token", "")["count"].(float64); n != 1 {
		t.Fatalf("status=archived count=%v want 1", n)
	}
	if n := apiCall(t, srv, "approvals&status=boss_pending", "boss-token", "")["count"].(float64); n != 1 {
		t.Fatalf("status=boss_pending count=%v want 1", n)
	}

	// 总览：pending_decisions 与 boss_pending_approvals 同为真待拍板，待补理由另列
	ov := apiCall(t, srv, "overview", "boss-token", "")
	if ov["boss_pending"].(float64) != 1 || len(ov["boss_pending_approvals"].([]any)) != 1 ||
		len(ov["pending_decisions"].([]any)) != 1 || len(ov["pending_approvals"].([]any)) != 1 ||
		len(ov["awaiting_reason_approvals"].([]any)) != 1 || ov["awaiting_reason_count"].(float64) != 1 {
		t.Fatalf("overview boss/awaiting mismatch boss=%v pending_decisions=%d awaiting_reason=%d",
			ov["boss_pending"], len(ov["pending_decisions"].([]any)), len(ov["awaiting_reason_approvals"].([]any)))
	}
	if ov["pending_decisions"].([]any)[0].(map[string]any)["key"] != "boss-real-1" {
		t.Fatalf("overview pending_decisions must be structured boss_pending %+v", ov["pending_decisions"])
	}

	// 队列：老板只见真待拍板；助理见待补理由
	bossQ := queueKeys(apiCall(t, srv, "my_approval_queue", "boss-token", ""))
	if len(bossQ) != 1 || bossQ["boss-real-1"] == nil {
		t.Fatalf("boss queue %+v", bossQ)
	}
	asstQ := queueKeys(apiCall(t, srv, "my_approval_queue", "jarvis-token", ""))
	if asstQ["boss-no-reason-1"] == nil || asstQ["boss-no-reason-1"]["status"] != "awaiting_reason" {
		t.Fatalf("assistant awaiting queue %+v", asstQ)
	}

	// 老板不能越过待补理由直接拍板，也不能拍测试残留
	if code, _ := apiStatus(t, srv.URL, "approval_approve", "boss-token",
		`{"key":"boss-no-reason-1"}`); code != 409 {
		t.Fatalf("boss approve awaiting_reason code=%d want 409", code)
	}
	if code, _ := apiStatus(t, srv.URL, "boss_decision_record", "jarvis-token",
		`{"key":"boss-no-reason-1","decision":"approve"}`); code != 409 {
		t.Fatalf("boss_decision awaiting_reason code=%d want 409", code)
	}
	if code, _ := apiStatus(t, srv.URL, "approval_reject", "boss-token",
		`{"key":"boss-reject-sync-test"}`); code != 409 {
		t.Fatalf("boss reject sync-test code=%d want 409", code)
	}
	if code, _ := apiStatus(t, srv.URL, "boss_decision_record", "jarvis-token",
		`{"key":"boss-reject-sync-test","decision":"reject"}`); code != 409 {
		t.Fatalf("boss_decision sync-test code=%d want 409", code)
	}

	// 助理补理由后才进老板待拍板，老板可驳回（approval_reject，理由可选）
	a = approvalOf(t, apiCall(t, srv, "approval_supplement_reason", "jarvis-token",
		`{"key":"boss-no-reason-1","reason":"证据齐全，风险可控","assistant_judgment":"可执行，建议批准"}`))
	if a["boss_pending"] != true || a["awaiting_reason"] != false || a["status"] != "approved" ||
		a["current_level"] != "老板" || a["reason_complete"] != true {
		t.Fatalf("supplemented to boss_pending %+v", a)
	}
	a = approvalOf(t, apiCall(t, srv, "approval_reject", "boss-token", `{"key":"boss-no-reason-1"}`))
	if a["status"] != "rejected" || a["boss_pending"] != false || a["processed"] != true || a["read"] != true {
		t.Fatalf("boss reject boss_pending %+v", a)
	}
	// 老板批准真待拍板（approval_approve）
	a = approvalOf(t, apiCall(t, srv, "approval_approve", "boss-token", `{"key":"boss-real-1"}`))
	if a["status"] != "completed" || a["boss_pending"] != false || a["processed"] != true {
		t.Fatalf("boss approve boss_pending %+v", a)
	}
	list = apiCall(t, srv, "approvals", "boss-token", "")
	if list["approval_counts"].(map[string]any)["boss_pending"].(float64) != 0 ||
		list["boss_pending"].(float64) != 0 {
		t.Fatalf("boss_pending after decisions %+v", list["approval_counts"])
	}
}

// 存量数据：sync-test 残留与理由不齐的助理重大事项在 normalize 时归档/转待补理由，
// 不删行、不进计数；真实 boss_pending 不受影响。
func TestNormalizeArchivesSyncTestAndReasonMissingStock(t *testing.T) {
	d := DB{Members: []map[string]any{
		member(1, "老板", "admin", "boss-token"), member(2, "助理", "member", "jarvis-token"),
		member(3, "卧龙", "member", "wolong-token"),
	}, Approvals: []map[string]any{
		{"id": int64(1), "key": "boss-reject-sync-test", "title": "测试残留", "status": "pending",
			"current_level": "老板", "reporter_id": int64(2), "reporter_name": "助理",
			"type": "major", "assistant_submitted": true, "assistant_judgment": "建议驳回",
			"created_at": "2026-12-24 10:00:00", "updated_at": "2026-12-24 10:00:00"},
		{"id": int64(2), "key": "stock-no-reason", "title": "存量理由不齐", "status": "pending",
			"current_level": "老板", "reporter_id": int64(2), "reporter_name": "助理",
			"type": "major", "assistant_submitted": true,
			"created_at": "2026-12-24 10:00:00", "updated_at": "2026-12-24 10:00:00"},
		{"id": int64(3), "key": "stock-real-boss", "title": "存量真待拍板", "status": "pending",
			"current_level": "老板", "reporter_id": int64(2), "reporter_name": "助理",
			"type": "major", "assistant_submitted": true, "assistant_judgment": "建议批准，风险低",
			"created_at": "2026-12-24 10:00:00", "updated_at": "2026-12-24 10:00:00"},
		{"id": int64(4), "key": "stock-done", "title": "存量已处理", "status": "completed",
			"current_level": "", "reporter_id": int64(3), "reporter_name": "卧龙",
			"type": "report", "completed": true,
			"created_at": "2026-12-24 10:00:00", "updated_at": "2026-12-24 10:00:00"},
	}}
	d.ApprovalsBackfilled = true
	normalizeDB(&d)
	if len(d.Approvals) != 4 {
		t.Fatalf("stock rows must not be deleted: %d", len(d.Approvals))
	}
	c := &tgCtx{d: &d, me: d.Members[0]}
	test := c.approvalByKey("boss-reject-sync-test")
	if test == nil || !isTestApprovalRow(test) || !approvalArchived(test) || isBossPendingRow(test) {
		t.Fatalf("stock sync-test not archived %+v", test)
	}
	noReason := c.approvalByKey("stock-no-reason")
	if noReason == nil || !effectiveAwaitingReason(noReason) || isBossPendingRow(noReason) ||
		approvalExposedStatus(noReason) != "awaiting_reason" ||
		int64(num(noReason["pending_decision_by_id"])) != 2 {
		t.Fatalf("stock reason-missing not awaiting_reason %+v", noReason)
	}
	counts := approvalCounts(&d)
	if counts["boss_pending"].(int) != 1 || counts["awaiting_reason"].(int) != 1 ||
		counts["test_archived"].(int) != 1 || counts["pending"].(int) != 1 ||
		counts["unread"].(int) != 2 || counts["total"].(int) != 3 || counts["total_all"].(int) != 4 {
		t.Fatalf("stock counts %+v", counts)
	}
	// 幂等：再 normalize 计数不变
	normalizeDB(&d)
	if approvalCounts(&d)["boss_pending"].(int) != 1 || len(d.Approvals) != 4 {
		t.Fatalf("normalize not idempotent %+v", approvalCounts(&d))
	}
}
