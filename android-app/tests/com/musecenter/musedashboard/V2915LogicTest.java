package com.musecenter.musedashboard;

import java.util.*;

/** v2.9.15 逻辑专项：层层上报/批准记录/红字只助理/结构化上报队列/待补理由/10分钟升级/卡片压缩。 */
public class V2915LogicTest {
    static int passed = 0;
    static void ok(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++;
        System.out.println("ok - " + name);
    }
    static void eq(Object a, Object b, String name) {
        ok(Objects.equals(a, b), name + " expected=" + b + " actual=" + a);
    }
    static Map<String,Object> map(Object... kv) {
        Map<String,Object> m = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i+1]);
        return m;
    }

    public static void main(String[] args) {
        // ---- 截图场景：凤雏【类型：汇报结果】已批准卧龙消息815 ----
        String shot = "【类型：汇报结果】已批准卧龙消息815，理由：证据齐全，风险可控，结果符合要求。下一层待助理确认。";
        eq(ReportCenter.approvalDecisionOf(shot), "approved", "screenshot approval recognized");
        ok(ReportCenter.isApprovalRecord("凤雏", shot), "screenshot is approval record");
        eq(ReportCenter.ownApprovalDecision("凤雏", shot), "approved", "record own decision approved");
        eq(ReportCenter.approvalTargetName("凤雏", shot), "卧龙", "record target wolong");
        ok(ReportCenter.approvalAppliesTo(shot, "message:815", "卧龙", "任意标题"),
            "record syncs target message 815");
        ok(!ReportCenter.approvalAppliesTo(shot, "message:816", "卧龙", "任意标题"),
            "record does not sync other message");
        eq(ReportCenter.approvalState(ReportCenter.RESULT,
                ReportCenter.ownApprovalDecision("凤雏", shot), false, false),
            "approved", "record state approved not pending");
        eq(ReportCenter.approvalMarker("approved", false, true, "助理"),
            "✓ 已批准（本层）", "record marker this layer");
        DecisionChain.Route pmRoute = DecisionChain.forSubmitter("凤雏", "pm", shot);
        ReportCenter.Processing rec = ReportCenter.processingOfRecord(
            "凤雏", "approved", "", pmRoute);
        eq(rec.state, "已处理完", "record processing done");
        ok(rec.detail.contains("本层已批准") && !rec.detail.contains("未批准"),
            "record detail not unapproved");
        eq(rec.buttonLabel, "✓ 已批准（本层）", "record button label");

        // 建议/请/待/未批准/已批准层级暂无不算
        eq(ReportCenter.approvalDecisionOf("【类型：汇报结果】建议批准卧龙消息815【助理判断】建议批准"), "",
            "suggest approve not approval");
        eq(ReportCenter.approvalDecisionOf("【类型：汇报结果】请批准，待批准，未批准。已批准层级：暂无"), "",
            "request/pending/none levels not approval");
        eq(ReportCenter.approvalDecisionOf("汇报结果：已批准层级：卧龙→凤雏，请老板拍板【助理判断】原因：x；风险：y；建议批准"), "",
            "prior levels in boss submission not approval");
        ok(!ReportCenter.isApprovalRecord("颜良", "汇报结果：已完成，测试通过"), 
            "own completion not approval record");

        // ---- 红字只算助理提交老板；下层待确认不进 ----
        String bossItem = "【助理已批准提交老板】【重大事项】换服务器。"
            + "【助理判断】可否执行：可执行；原因：旧服到期；风险：迁移中断；建议批准。";
        ok(ReportCenter.isBossPendingItem("助理", bossItem, null, null, ""),
            "assistant major item boss pending");
        ok(!ReportCenter.isBossPendingItem("凤雏", shot, null, null, ""),
            "fengchu record not boss pending");
        ok(!ReportCenter.isBossPendingItem("卧龙", "汇报结果：请批准", null, null, ""),
            "wolong lower not boss pending");
        ok(ReportCenter.isBossPendingItem("助理", "汇报", true, null, "老板"),
            "structured assistant+ boss level boss pending");
        ok(!ReportCenter.isBossPendingItem("助理", "汇报", true, null, "助理"),
            "structured assistant level not boss pending");
        ok(!ReportCenter.isBossPendingItem("颜良", "汇报", false, true, "老板"),
            "structured non-assistant boss flag not boss pending");
        eq(ReportCenter.effectiveBucketFor(ReportCenter.RESULT, "", false, true),
            ReportCenter.DECISION, "assistant submitted enters decision bucket");
        eq(ReportCenter.effectiveBucketFor(ReportCenter.DECISION, "", false, false),
            ReportCenter.RESULT, "lower item leaves decision bucket");
        eq(ReportCenter.effectiveBucketFor(ReportCenter.DECISION, "approved", false, true),
            ReportCenter.RESULT, "approved leaves decision bucket");

        List<ReportCenter.ApprovalRow> rows = Arrays.asList(
            // 项目7：下层2 + 助理提交老板1 + 已批准记录1 + 待补理由1
            new ReportCenter.ApprovalRow(7, ReportCenter.RESULT, "", false, false, "tech", false, true, false),
            new ReportCenter.ApprovalRow(7, ReportCenter.RESULT, "", false, false, "pm", false, true, false),
            new ReportCenter.ApprovalRow(7, ReportCenter.DECISION, "", false, false, "assistant", true, false, false),
            new ReportCenter.ApprovalRow(7, ReportCenter.RESULT, "approved", false, false, "pm", false, false, false),
            new ReportCenter.ApprovalRow(7, ReportCenter.RESULT, "", false, false, "pm", false, false, true),
            // 总聊天不串项目
            new ReportCenter.ApprovalRow(0, ReportCenter.DECISION, "", false, false, "assistant", true, false, false));
        ReportCenter.ProjectApprovalCounts c = ReportCenter.countProjectApprovals(rows, 7, 0);
        ok(c.bossPending == 1 && c.pending == 1, "red count only assistant boss pending");
        ok(c.lowerPending == 2, "lower pending separate");
        ok(c.awaitingReason == 1 && c.approved == 1 && c.total == 5,
            "awaiting/approved/total counts");
        eq(ReportCenter.projectBossPendingLabel(c), "● 待老板批准 1（助理提交）",
            "project boss label");
        ok(ReportCenter.projectLowerPendingLabel(c).contains("下层待确认 2")
            && ReportCenter.projectLowerPendingLabel(c).contains("待补理由 1"),
            "project lower label small text");
        ReportCenter.ProjectApprovalCounts none = ReportCenter.countProjectApprovals(
            Arrays.asList(new ReportCenter.ApprovalRow(7, ReportCenter.RESULT, "",
                false, false, "tech", false, true, false)), 7, 0);
        eq(ReportCenter.projectBossPendingLabel(none), "无待老板批准",
            "no boss pending label despite lower");
        eq(ReportCenter.approvalMarker("pending", false, false, "卧龙"),
            "● 待卧龙确认", "lower marker names confirmer");
        eq(ReportCenter.approvalMarker("pending", true, false, "老板"),
            "● 待老板批准", "boss marker");

        // ---- 结构化上报：服务器定上级、待谁处理、超时红标 ----
        String structured = "【结构化上报】key=message:900；提交人：颜良；待处理上级：卧龙；"
            + "当前层：卧龙；截止：2026-12-24 20:00；内容：修复完成请批准";
        ReportCenter.StructuredReport sr = ReportCenter.parseStructuredReport(structured);
        ok(sr != null && "message:900".equals(sr.key) && "卧龙".equals(sr.superior),
            "structured report parse key/superior");
        eq(sr.pendingLabel("颜良"), "待卧龙处理", "structured pending superior label");
        ok(!sr.bossPendingFor("颜良"), "structured lower not boss pending");
        long afterDeadline = ReportCenter.parseBeijingMillis("2026-12-24 21:00:00");
        ok(ReportCenter.isOverdueDeadline(sr.deadline, afterDeadline),
            "structured deadline overdue");
        ok(ReportCenter.structuredReportLine(sr, "颜良", afterDeadline).contains("已超时"),
            "structured line overdue red text");
        String directBoss = "【结构化上报】key=message:901；提交人：颜良；待处理上级：老板";
        ReportCenter.StructuredReport srBoss = ReportCenter.parseStructuredReport(directBoss);
        ok(srBoss != null && !srBoss.bossPendingFor("颜良"),
            "member direct to boss not boss pending");
        ok(srBoss.pendingLabel("颜良").contains("不进老板待拍板"),
            "member direct boss diverted to assistant");
        String assistantBoss = "【结构化上报】key=message:902；提交人：助理；待处理上级：老板";
        ok(ReportCenter.parseStructuredReport(assistantBoss).bossPendingFor("助理"),
            "assistant structured to boss is boss pending");
        ok(ReportCenter.parseStructuredReport("普通汇报结果") == null,
            "non structured returns null");

        // 结构化 current_level 优先于本地 route
        DecisionChain.Route fallback = DecisionChain.forSubmitter("颜良", "techgroup", "");
        DecisionChain.Route routed = DecisionChain.forStructuredLevel(
            "凤雏", "", "", fallback);
        eq(routed.level, "凤雏", "structured level wins");
        eq(routed.approver, "凤雏", "structured approver from level");
        eq(routed.nextApprover(), "助理", "structured next layer");
        DecisionChain.Route routed2 = DecisionChain.forStructuredLevel(
            "助理→老板", "", "无", fallback);
        eq(routed2.approver, "老板", "arrow level approver boss");

        // ---- my_approval_queue 口径：老板视角只助理提交 ----
        ApprovalStatus q1 = ApprovalStatus.fromMap(map(
            "report_key", "message:1", "status", "pending",
            "assistant_submitted", true, "boss_pending", true, "current_level", "老板"), "");
        ApprovalStatus q2 = ApprovalStatus.fromMap(map(
            "report_key", "message:2", "status", "pending",
            "assistant_submitted", false, "boss_pending", true, "current_level", "老板"), "");
        ApprovalStatus q3 = ApprovalStatus.fromMap(map(
            "report_key", "message:3", "status", "pending",
            "assistant_submitted", true, "current_level", "助理"), "");
        ApprovalStatus q4 = ApprovalStatus.fromMap(map(
            "report_key", "message:4", "assistant_submitted", "true",
            "current_level", "老板", "submitter", "助理"), "");
        ok(q1 != null && q1.isBossPending(), "queue assistant boss pending");
        ok(q2 != null && !q2.isBossPending(), "queue non-assistant excluded");
        ok(q3 != null && !q3.isBossPending(), "queue assistant level excluded");
        ok(q4 != null && "pending".equals(q4.status) && q4.isBossPending(),
            "queue item without status defaults pending");
        eq(ApprovalStatus.countBossQueue(Arrays.asList(q1, q2, q3, q4)), 2,
            "boss queue count only assistant submitted");

        // ---- 上级批准/驳回必须带理由；无理由待补理由；老板豁免 ----
        String noReason = "【类型：汇报结果】已批准卧龙消息815。下一层待助理确认。";
        eq(ReportCenter.approvalDecisionOf(noReason), "approved", "no-reason text is intended approve");
        eq(ReportCenter.validApprovalDecision("凤雏", noReason), "",
            "superior no reason not valid approval");
        eq(ReportCenter.awaitingReasonDecision("凤雏", noReason), "approved",
            "superior no reason awaiting");
        eq(ReportCenter.ownApprovalDecision("凤雏", noReason), "",
            "record no reason not approved");
        eq(ReportCenter.ownAwaitingReasonDecision("凤雏", noReason), "approved",
            "record no reason awaiting");
        eq(ReportCenter.approvalState(ReportCenter.RESULT, "", false, false, "approved"),
            "awaiting_reason", "awaiting state");
        eq(ReportCenter.approvalMarker("awaiting_reason"), "⏳ 待补理由", "awaiting marker");
        ok(ReportCenter.awaitingReasonLabel("凤雏", "approved")
            .contains("凤雏拟批准"), "awaiting label who/intended");
        ReportCenter.Processing awaitingProc = ReportCenter.processingOfRecord(
            "凤雏", "", "approved", pmRoute);
        eq(awaitingProc.state, "待补理由", "awaiting processing state");
        ok(awaitingProc.detail.contains("补齐才进下一层"), "awaiting not next layer");
        String withReason = "【类型：汇报结果】已批准卧龙消息815，理由：证据齐全风险可控。";
        eq(ReportCenter.validApprovalDecision("凤雏", withReason), "approved",
            "superior with reason valid");
        eq(ReportCenter.approvalReasonOf(withReason), "证据齐全风险可控", "reason extracted");
        String rejectNoReason = "【汇报驳回】已驳回颜良消息700";
        eq(ReportCenter.awaitingReasonDecision("卧龙", rejectNoReason), "rejected",
            "reject no reason awaiting");
        String rejectReason = "【汇报驳回】已驳回颜良消息700，原因：测试未通过，证据不足";
        eq(ReportCenter.validApprovalDecision("卧龙", rejectReason), "rejected",
            "reject with reason valid");
        eq(ReportCenter.validApprovalDecision("老板", "【本层批准】已批准（汇报key=message:1）"),
            "approved", "boss reason optional");
        eq(ReportCenter.awaitingReasonDecision("老板", "【本层批准】已批准"), "",
            "boss exempt awaiting");
        eq(ReportCenter.approvalReasonOf("已批准，理由：暂无"), "", "reason none not substantive");

        // 结构化 awaiting_reason / pending_decision
        ApprovalStatus aw = ApprovalStatus.fromMap(map(
            "report_key", "message:815", "status", "pending",
            "current_level", "凤雏", "approver", "凤雏",
            "awaiting_reason", true, "pending_decision", "approved"), "");
        ok(aw != null && aw.isAwaitingReason() && "approved".equals(aw.intendedDecision()),
            "structured awaiting_reason parse");
        ok(!aw.isBossPending(), "awaiting not boss pending red");
        eq(ApprovalStatus.effectiveDecision(aw, "", "", "", ""), "",
            "awaiting structured not decided");
        eq(ApprovalStatus.effectiveState(ReportCenter.RESULT, aw, "", "", "", "", false, false),
            "awaiting_reason", "structured awaiting state");
        ApprovalStatus approvedNoReason = ApprovalStatus.fromMap(map(
            "report_key", "message:816", "status", "approved",
            "approver", "凤雏", "current_level", "助理"), "");
        ok(approvedNoReason != null && approvedNoReason.isAwaitingReason(),
            "structured approved without reason awaiting");
        ApprovalStatus approvedReason = ApprovalStatus.fromMap(map(
            "report_key", "message:817", "status", "approved",
            "approver", "凤雏", "reason", "证据齐全"), "");
        ok(approvedReason != null && !approvedReason.isAwaitingReason(),
            "structured approved with reason valid");
        ApprovalStatus bossApproved = ApprovalStatus.fromMap(map(
            "report_key", "message:818", "status", "approved", "approver", "老板"), "");
        ok(bossApproved != null && !bossApproved.isAwaitingReason(),
            "structured boss approved exempt reason");
        ok(bossApproved.displayLine().contains("已批准"), "boss display approved");

        // ---- 上级10分钟未批准自动进助理 ----
        long t0 = ReportCenter.parseBeijingMillis("2026-12-24 20:00:00");
        ok(!ReportCenter.isEscalationDue("卧龙", "2026-12-24 20:00:00", t0 + 9 * 60000L),
            "9min not escalated");
        ok(ReportCenter.isEscalationDue("卧龙", "2026-12-24 20:00:00", t0 + 11 * 60000L),
            "11min escalated to assistant");
        ok(!ReportCenter.isEscalationDue("助理", "2026-12-24 20:00:00", t0 + 60 * 60000L),
            "assistant level not escalated");
        ok(!ReportCenter.isEscalationDue("老板", "2026-12-24 20:00:00", t0 + 60 * 60000L),
            "boss level not escalated");
        ok(ReportCenter.escalatedLabel("卧龙", "").contains("已超时升级助理")
            && ReportCenter.escalatedLabel("卧龙", "").contains("原待卧龙")
            && ReportCenter.escalatedLabel("卧龙", "").contains("10分钟"),
            "escalated label original/reason");
        ApprovalStatus esc = ApprovalStatus.fromMap(map(
            "report_key", "message:900", "status", "pending",
            "current_level", "卧龙", "approver", "卧龙",
            "escalated", true, "escalated_from", "卧龙",
            "escalation_reason", "10分钟未批准",
            "pending_since", "2026-12-24 20:00:00"), "");
        ok(esc != null && esc.isEscalatedToAssistant(t0), "structured escalated parse");
        eq(esc.effectiveApprover(t0), "助理", "escalated approver assistant");
        eq(esc.effectiveCurrentLevel(t0), "助理", "escalated current level assistant");
        ok(!esc.isBossPending(), "escalated not boss red");
        ok(esc.escalatedDisplay(t0).contains("原待卧龙"), "escalated display original");
        ApprovalStatus escDue = ApprovalStatus.fromMap(map(
            "report_key", "message:903", "status", "pending",
            "current_level", "凤雏", "approver", "凤雏",
            "pending_since", "2026-12-24 20:00:00"), "");
        ok(escDue != null && !escDue.isEscalatedToAssistant(t0 + 5 * 60000L)
            && escDue.isEscalatedToAssistant(t0 + 11 * 60000L),
            "local 10min escalation inference");
        String escLine = ReportCenter.structuredReportLine(sr, "颜良",
            t0 + 11 * 60000L, "2026-12-24 20:00:00", false, "");
        ok(escLine.contains("已超时升级助理") && escLine.contains("当前层：助理"),
            "structured line escalated assistant");
        // 助理提交老板不被升级口径吞掉
        ApprovalStatus bossEsc = ApprovalStatus.fromMap(map(
            "report_key", "message:904", "status", "pending",
            "assistant_submitted", true, "boss_pending", true,
            "current_level", "老板", "escalated", true), "");
        ok(bossEsc != null && bossEsc.isBossPending()
            && !bossEsc.isEscalatedToAssistant(t0 + 60 * 60000L),
            "assistant submitted boss stays boss pending");

        // ---- 卡片压缩口径：折叠路线2行内文案 ----
        ReportCenter.Processing waiting = ReportCenter.processingOf(
            "已完成", "", false, false, fallback, "颜良");
        String compact = waiting.compactLine(fallback);
        ok(!compact.contains("\n") && compact.contains("→")
            && compact.contains("待卧龙确认"), "compact route one line");
        ok(!compact.contains("审核要求") && !compact.contains("不能跳级"),
            "compact hides audit/no-skip until expanded");
        ok(waiting.cardLine(fallback, "").contains("不能跳级"),
            "expanded card line keeps no-skip");

        System.out.println("ALL PASS " + passed);
    }
}
