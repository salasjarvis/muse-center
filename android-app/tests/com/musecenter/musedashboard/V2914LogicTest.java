package com.musecenter.musedashboard;

import java.util.*;

/** v2.9.14 逻辑专项测试：结构化批准/偏离漏洞/处理完成/文件预览/项目闭环/单线路。 */
public class V2914LogicTest {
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
        // ---- 结构化批准：字段兼容 ----
        ApprovalStatus a = ApprovalStatus.fromMap(map(
            "report_key","message:12","status","approved","current_level","L3",
            "approver","助理","next_level","老板","updated_at","2026-12-24 21:00:00","reason","证据齐全风险可控"), "");
        ok(a != null && "approved".equals(a.status) && "助理".equals(a.approver)
            && "老板".equals(a.nextLevel), "structured basic fields");
        ApprovalStatus b = ApprovalStatus.fromMap(map(
            "message_id", 34, "approval_status","已确认完成","confirmed_by","凤雏",
            "next_approver","助理","decided_at","2026-12-24T21:05:00+08:00"), "");
        ok(b != null && "message:34".equals(b.key) && "approved".equals(b.status),
            "structured aliases + confirmed done");
        ok(ApprovalStatus.fromMap(map("status","approved"), "") == null,
            "structured missing key falls back");
        ok(ApprovalStatus.fromMap(map("report_key","message:1","status","unknown"), "") == null,
            "structured unknown status falls back");
        eq(ApprovalStatus.normalizeStatus("pending"), "pending", "pending alias");
        eq(ApprovalStatus.normalizeStatus("待批准"), "pending", "pending cn");
        eq(ApprovalStatus.normalizeStatus("rejected"), "rejected", "rejected alias");

        // 结构化优先于旧文字；本机更新决定立即生效
        ApprovalStatus pendingOld = new ApprovalStatus("message:1","pending","L1","卧龙","凤雏",
            "2026-12-24 20:00:00","");
        eq(ApprovalStatus.effectiveDecision(pendingOld,"","",
            "approved","2026-12-24 21:00:00"), "approved",
            "local approve newer than structured pending wins immediately");
        eq(ApprovalStatus.effectiveDecision(pendingOld,"approved","2026-12-24 19:00:00",
            "",""), "", "older group text does not override structured pending");
        ApprovalStatus approvedStruct = new ApprovalStatus("message:1","approved","L1","卧龙","凤雏",
            "2026-12-24 21:00:00","证据齐全风险可控");
        eq(ApprovalStatus.effectiveDecision(approvedStruct,"","",
            "rejected","2026-12-24 20:00:00"), "approved",
            "structured approved wins over older local");
        eq(ApprovalStatus.effectiveState(ReportCenter.RESULT, approvedStruct,
            "","","","",false,false), "approved", "effective state approved");
        eq(ApprovalStatus.effectiveState(ReportCenter.RESULT, pendingOld,
            "","","","",false,false), "pending", "effective state pending counts");
        eq(ApprovalStatus.effectiveState(ReportCenter.RESULT, pendingOld,
            "","","","",true,false), "archived", "archived not double count pending");

        // ---- 处理完成根因：执行完成待确认 vs 已确认完成 ----
        DecisionChain.Route route = DecisionChain.forSubmitter("颜良","techgroup","");
        ReportCenter.Processing waiting = ReportCenter.processingOf(
            "已完成","",false,false,route,"颜良");
        eq(waiting.state, "处理中", "done without confirm stays processing");
        ok(waiting.detail.contains("待") && waiting.detail.contains("尚未确认完成"),
            "waiting confirm wording clear");
        ReportCenter.Processing done = ReportCenter.processingOf(
            "已完成","approved",false,false,route,"颜良");
        eq(done.state, "已处理完", "done + approved = handled");
        ok(done.detail.contains("已批准/确认完成"), "confirmed done wording clear");
        eq(ReportCenter.approvalDecisionOf("【本层批准】已确认完成（汇报key=message:9）"),
            "approved", "group confirm done recognized");
        eq(ReportCenter.approvalDecisionOf("验收通过，确认完成"),
            "approved", "acceptance pass recognized");
        eq(ReportCenter.approvalDecisionOf("请确认是否完成，待确认"),
            "", "request confirm not approved");
        eq(ReportCenter.approvalDecisionOf("建议批准入卷【助理判断】可执行"),
            "", "report body not approval");

        // ---- 偏离规则/漏洞进老板待拍板 ----
        String deviation = "【助理上报老板】成员偏离现有规则自创新规则，流程漏洞。"
            + "【助理判断】可否执行：不可直接执行；原因：偏离规则；风险：流程失控；建议批准：先整改。";
        ok(ReportCenter.bossDecisionEligible("助理", deviation), "deviation eligible");
        eq(ReportCenter.deviationType(deviation), "偏离规则/漏洞", "deviation type");
        eq(ReportCenter.gatedBucket(ReportCenter.RESULT,"助理",deviation),
            ReportCenter.DECISION, "deviation promoted to boss decision");
        ok(ReportCenter.judgmentComplete(deviation), "judgment checklist complete");
        ok(ReportCenter.showAssistantJudgment(ReportCenter.DECISION,"助理",deviation),
            "judgment shown for deviation");
        String memberReport = "汇报结果：发现漏洞，已完成修复。【助理判断】建议批准";
        ok(!ReportCenter.bossDecisionEligible("颜良", memberReport),
            "member report not boss decision");
        ok(!ReportCenter.showAssistantJudgment(ReportCenter.RESULT,"颜良",memberReport),
            "member ordinary report no judgment");
        ok(!ReportCenter.stripPrefilledJudgment(memberReport,"颜良",5).contains("助理判断"),
            "member prefilled judgment stripped");
        eq(ReportCenter.effectiveBucket(ReportCenter.DECISION,"approved"),
            ReportCenter.RESULT, "approved leaves decision into records");

        // ---- 文件预览逐类 ----
        eq(FilePreview.kindOf("svg",""), "svg", "svg kind");
        eq(FilePreview.kindOf("html",""), "html", "html kind");
        eq(FilePreview.kindOf("gif",""), "image", "gif animation image");
        eq(FilePreview.kindOf("mp4",""), "video", "video kind");
        eq(FilePreview.kindOf("mp3",""), "audio", "audio kind");
        eq(FilePreview.kindOf("docx",""), "office", "office kind");
        eq(FilePreview.kindOf("zip",""), "archive", "archive kind");
        eq(FilePreview.kindOfUrl("https://x.test/a/b.PNG?x=1"), "image", "url image");
        eq(FilePreview.kindOfUrl("https://x.test/page"), "link", "url link");
        eq(FilePreview.normalizeMediaKind("file","anim.svg",""), "svg", "media kind by name");
        for (String k : new String[]{"image","svg","html","video","audio","pdf",
                "text","office","archive","link"}) {
            ok(FilePreview.canPreviewInApp(k), "preview in app " + k);
            String[] acts = FilePreview.cardActions(k);
            ok(acts.length == 4 && "下载".equals(acts[1])
                && "复制链接".equals(acts[2]) && "外部打开".equals(acts[3]),
                "card actions " + k);
        }
        ok(FilePreview.officeTextExtractable("docx")
            && !FilePreview.officeTextExtractable("doc"), "office extractable");
        ok(FilePreview.archiveListable("zip")
            && !FilePreview.archiveListable("rar"), "archive listable");

        // ---- 项目任务闭环 ----
        eq(ProjectTaskFlow.stageLabel(0), "阶段拆分", "stage split label");
        eq(ProjectTaskFlow.stageLabel(2), "潘凤测试", "stage panfeng label");
        eq(ProjectTaskFlow.stageLabel(6), "批准完成", "stage done label");
        ok(ProjectTaskFlow.legalTransition(1,2,false), "execute to panfeng test");
        ok(!ProjectTaskFlow.legalTransition(1,5,false), "cannot skip panfeng");
        ok(ProjectTaskFlow.legalTransition(4,5,false), "retest to accept");
        eq(ProjectTaskFlow.progressPercent(6,0,0), 100, "done progress 100");
        ok(ProjectTaskFlow.progressPercent(1,10,10) <= 83,
            "subtasks done capped before accept");
        long due = ProjectTaskFlow.parseDeadlineMillis("2026-12-24");
        ok(due > 0, "deadline date parse");
        ok(ProjectTaskFlow.isOverdue(1,"2026-12-24 10:00",
            ProjectTaskFlow.parseDeadlineMillis("2026-12-24 11:00")), "overdue red");
        ok(!ProjectTaskFlow.isOverdue(6,"2026-12-24 10:00",
            ProjectTaskFlow.parseDeadlineMillis("2026-12-24 11:00")), "done not overdue");
        ok(ProjectTaskFlow.deadlineText(1,"",0).contains("未设置"), "deadline unset clear");
        eq(ProjectTaskFlow.performanceRatees(2)[0], "潘凤", "test ratee panfeng");
        eq(Performance.raterFor("潘凤"), "凤雏", "panfeng rater");
        int[] low = {50,60,60,60,60};
        ok(Performance.needsRectification(low), "low score rectify");
        ok(Performance.rectifyOverdue("2026-12-24 10:00","整改中",
            ProjectTaskFlow.parseDeadlineMillis("2026-12-24 11:00")),
            "rectify overdue");
        ok(!Performance.rectifyOverdue("2026-12-24 10:00","复评通过",
            ProjectTaskFlow.parseDeadlineMillis("2026-12-24 11:00")),
            "rectify passed not overdue");

        // ---- 单线路存储键（去 Cloudflare） ----
        eq(ReportCenter.storageKey("cloudflare","pinned","message:1"),
            "report_pc_pinned_message:1", "storage key pc only");
        eq(ReportCenter.categoryStorageKey("cloudflare",5),
            "report_category_pc_5", "category key pc only");
        eq(ChatScope.draftKey("cloudflare",3), ChatScope.draftKey("pc",3),
            "draft key pc only");
        eq(RulesEdit.draftPrefKey("cloudflare","k1"),
            RulesEdit.draftPrefKey("pc","k1"), "rules draft pc only");

        // ---- 计数一致性 ----
        List<ReportCenter.ApprovalRow> rows = Arrays.asList(
            new ReportCenter.ApprovalRow(7, ReportCenter.RESULT, "", false, false, "techgroup"),
            new ReportCenter.ApprovalRow(7, ReportCenter.RESULT, "approved", false, false, "techgroup"),
            new ReportCenter.ApprovalRow(0, ReportCenter.RESULT, "", false, false, "pm"));
        ReportCenter.ProjectApprovalCounts c =
            ReportCenter.countProjectApprovals(rows, 7, 0);
        // v2.9.15：下层未决不计老板红字，pending 别名只等于 bossPending
        ok(c.bossPending == 0 && c.pending == 0 && c.lowerPending == 1
            && c.approved == 1 && c.total == 2,
            "project approval counts consistent");

        System.out.println("ALL PASS " + passed);
    }
}
