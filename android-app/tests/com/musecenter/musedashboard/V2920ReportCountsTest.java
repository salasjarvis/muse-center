package com.musecenter.musedashboard;
import java.util.*;
/** v2.9.20 汇报计数/待拍板修复：计数一致、测试过滤、按钮资格、状态互斥、内部字段隐藏。 */
public class V2920ReportCountsTest {
    static int passed = 0;
    static void ok(boolean c, String n) {
        if (!c) throw new AssertionError("FAIL " + n);
        passed++; System.out.println("ok - " + n);
    }
    static ReportCenter.CountRow row(String bucket, boolean read, boolean handled,
                                     boolean decided, boolean test, boolean backfill) {
        return new ReportCenter.CountRow(bucket, ReportCenter.ASSISTANT, read, handled,
                0, decided, test, backfill, false);
    }
    public static void main(String[] a) {
        // 1 计数一致：待拍板是报告老板子集，待拍板>0 时报告老板不得 0
        List<ReportCenter.CountRow> rows = Arrays.asList(
            row(ReportCenter.DECISION, false, false, false, false, false),
            row(ReportCenter.DECISION, false, false, false, false, false),
            row(ReportCenter.BOSS, false, false, false, false, false),
            row(ReportCenter.RESULT, false, false, false, false, false),
            row(ReportCenter.RESULT, true, false, false, false, false),
            row(ReportCenter.RESULT, false, true, false, false, false),
            row(ReportCenter.RESULT, false, false, true, false, false),
            row(ReportCenter.DECISION, false, false, false, true, false),
            row(ReportCenter.BOSS, false, true, false, false, true));
        ReportCenter.Counts c = ReportCenter.countUnread(rows, -1);
        ok(c.decision == 2 && c.boss == 3 && c.result == 1 && c.total == 4,
                "boss unread includes decision subset");
        ok(c.consistent() && c.boss >= c.decision && c.total == c.boss + c.result,
                "counts consistent no double count");
        ReportCenter.ListCounts lc = ReportCenter.countLists(rows);
        ok(lc.decision == 2 && lc.boss == 3 && lc.result == 3,
                "list counts boss includes decision, test excluded");
        ok(lc.unread == c.total, "unread list equals unread count/badge");
        ok(lc.done == 3, "done list handled+decided+backfill archived");
        ok(ReportCenter.matchesFilter(ReportCenter.BOSS, ReportCenter.ASSISTANT,
                false, false, ReportCenter.DECISION), "decision item in boss list");
        ok(!ReportCenter.matchesFilter(ReportCenter.DECISION, ReportCenter.ASSISTANT,
                false, false, ReportCenter.BOSS), "boss-only item not in decision list");

        // 未读只算真实未读：已读/已处理/已决定/归档/历史补齐/测试不算，清后不复活
        ok(!ReportCenter.isRealUnread(true, false, false, false, false, false), "read not unread");
        ok(!ReportCenter.isRealUnread(false, true, false, false, false, false), "handled not unread");
        ok(!ReportCenter.isRealUnread(false, false, true, false, false, false), "decided not unread");
        ok(!ReportCenter.isRealUnread(false, false, false, true, false, false), "auto archived not unread");
        ok(!ReportCenter.isRealUnread(false, false, false, false, true, false), "backfill not unread");
        ok(!ReportCenter.isRealUnread(false, false, false, false, false, true), "test not unread");
        ok(ReportCenter.isRealUnread(false, false, false, false, false, false), "real unread counts");
        ok(ReportCenter.isReadByWatermark("2026-12-24 10:00:00",
                "2026-12-25 00:00:00", null), "old item read by watermark after clear");
        ok(ReportCenter.isReadByWatermark("", "2026-12-25 00:00:00", null),
                "no timestamp not fake unread");
        ok(!ReportCenter.isReadByWatermark("2026-12-25 01:00:00",
                "2026-12-25 00:00:00", null), "new item after watermark unread");
        ok(ReportCenter.isReadByWatermark("2026-12-25 01:00:00",
                "2026-12-25 00:00:00", Boolean.TRUE), "explicit read stays read");

        // 2 测试残留过滤，真实事项不误删
        ok(ReportCenter.isTestSyncItem("boss-reject-sync-test", "x", ""), "test key filtered");
        ok(ReportCenter.isTestSyncItem("message:1", "boss-reject-sync-test", ""), "test title filtered");
        ok(ReportCenter.isTestSyncItem("message:1", "同步", "key=test-sync-42"), "test body key filtered");
        ok(!ReportCenter.isTestSyncItem("message:2", "修复待拍板计数",
                "正文提到 boss-reject-sync-test 残留已清理"), "real report mentioning test kept");
        ok(!ReportCenter.isTestSyncItem("message:3", "同步测试结果汇报", "测试通过"),
                "normal sync test report kept");
        ok(!ReportCenter.isTestSyncItem("task:9", "换服务器重大事项", "请老板拍板"),
                "real boss item kept");

        // 3 待拍板资格/按钮：只有助理提交未决进待拍板且有按钮
        ok(ReportCenter.DECISION.equals(ReportCenter.effectiveBucketFor(
                ReportCenter.RESULT, "", false, true, false, false, false)),
                "assistant submitted enters decision");
        ok(ReportCenter.RESULT.equals(ReportCenter.effectiveBucketFor(
                ReportCenter.DECISION, "", false, false, false, false, false)),
                "lower item leaves decision");
        ok(ReportCenter.RESULT.equals(ReportCenter.effectiveBucketFor(
                ReportCenter.DECISION, "", false, true, true, false, false)),
                "awaiting reason leaves decision");
        ok(ReportCenter.RESULT.equals(ReportCenter.effectiveBucketFor(
                ReportCenter.DECISION, "approved", false, true, false, false, false)),
                "approved leaves decision");
        ok(ReportCenter.RESULT.equals(ReportCenter.effectiveBucketFor(
                ReportCenter.DECISION, "", false, true, false, true, false)),
                "archived leaves decision");
        ok(ReportCenter.RESULT.equals(ReportCenter.effectiveBucketFor(
                ReportCenter.DECISION, "", false, true, false, false, true)),
                "test leaves decision");
        ok(ReportCenter.bossDecisionCardEligible(ReportCenter.DECISION,
                ReportCenter.APPROVAL_PENDING, true, false, false, false, false),
                "decision card has approve/reject");
        ok(!ReportCenter.bossDecisionCardEligible(ReportCenter.DECISION,
                ReportCenter.APPROVAL_AWAITING_REASON, true, false, false, false, true),
                "awaiting card no boss buttons");
        ok(!ReportCenter.bossDecisionCardEligible(ReportCenter.RESULT,
                ReportCenter.APPROVAL_PENDING, false, false, false, false, false),
                "lower card no boss buttons");
        ok(!ReportCenter.bossDecisionCardEligible(ReportCenter.DECISION,
                ReportCenter.APPROVAL_PENDING, true, false, false, true, false),
                "test card no boss buttons");

        // 4 状态互斥单一文案
        String awaiting = ReportCenter.displayStatusLabel(
                ReportCenter.APPROVAL_AWAITING_REASON, true, true, "凤雏",
                false, false, "", "未处理");
        ok(awaiting.startsWith("待补理由") && !awaiting.contains("待老板"),
                "awaiting not boss pending label");
        ok("待老板拍板".equals(ReportCenter.displayStatusLabel(
                ReportCenter.APPROVAL_PENDING, true, false, "老板",
                false, false, "", "未处理")), "boss pending label");
        ok("待卧龙确认".equals(ReportCenter.displayStatusLabel(
                ReportCenter.APPROVAL_PENDING, false, false, "卧龙",
                false, false, "", "处理中")), "lower pending label");
        ok("已处理完".equals(ReportCenter.displayStatusLabel(
                ReportCenter.APPROVAL_PENDING, true, true, "凤雏",
                false, false, "approved", "未处理")), "decided done label overrides");
        ok("已处理完".equals(ReportCenter.displayStatusLabel(
                ReportCenter.APPROVAL_ARCHIVED, false, false, "",
                true, false, "", "未处理")), "archived done label");

        // 5 内部字段隐藏
        String clean = ReportCenter.sanitizeDisplayText(
                "【助理已批准提交老板】【重大事项】换服务器\nkey=boss-123 approval_key=abc hash=deadbeef id=42\n请老板拍板（汇报key=message:9）");
        ok(!clean.contains("key=") && !clean.contains("approval_key")
                && !clean.contains("hash=") && !clean.contains("id=42")
                && !clean.contains("汇报key"), "internal fields hidden");
        ok(clean.contains("换服务器") && clean.contains("请老板拍板"),
                "display text keeps content");
        ok(!ReportCenter.summaryOf("标题 key=secret-1 内容").contains("secret"),
                "summary hides key");
        ok(!ReportCenter.displayTitle("boss-reject-sync-test", "").contains("test"),
                "test title not displayed");
        ReportCenter.StructuredReport sr = ReportCenter.parseStructuredReport(
                "【结构化上报】key=message:7 待处理上级：卧龙 当前层：L1");
        ok(sr != null && !ReportCenter.structuredReportLine(sr, "颜良",
                System.currentTimeMillis()).contains("key="),
                "structured line hides key");

        // 6 卡片压缩口径：摘要截断
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 200; i++) longText.append("汇");
        ok(ReportCenter.summaryOf(longText.toString()).length() <= 73,
                "summary truncated for compact card");

        System.out.println("ALL PASS " + passed);
    }
}
