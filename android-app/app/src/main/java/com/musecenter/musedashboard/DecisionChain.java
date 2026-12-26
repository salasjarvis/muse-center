package com.musecenter.musedashboard;

/**
 * 拍板链纯逻辑（v2.9.0）。
 *
 * 颜良/文丑 → 卧龙拍板；卧龙 → 凤雏拍板；凤雏 → 助理拍板；
 * 助理 → 老板拍板。潘凤不归技术部管，直属凤雏（项目经理）和助理；测试结论报凤雏和助理，问题清单发技术部整改，复测结论报凤雏/助理，助理验收批准/驳回；技术部不能干预潘凤结论。
 * 每一级上级有权拍板自己下级事项，但必须严格审核证据/风险/结果，
 * 不能敷衍放行；超出权限或重大事项继续向上；老板只负责拍板
 * 助理提交的事项（重大/最终），不直接拍下级日常事项。
 */
final class DecisionChain {
    static final String AUDIT =
        "严格审核证据/风险/结果，不能敷衍放行；超出权限或重大事项继续向上";
    static final String CHAIN =
        "拍板链：颜良/文丑→卧龙拍板 · 卧龙→凤雏拍板 · 凤雏→助理拍板 · 助理→老板拍板";
    static final String PANFENG_ROUTE =
        "潘凤：潘凤不归技术部管，直属凤雏（项目经理）和助理；测试结论报凤雏和助理，问题清单发技术部整改，复测结论报凤雏/助理，助理验收批准/驳回；技术部不能干预潘凤结论。潘凤复测结论先报凤雏+助理，两人同时同意才进入汇报结果报老板；任一不同意退回整改/复测并写原因。潘凤是验证技术组产出问题的最关键一环节，严防死守：技术组产出未经潘凤验证不得进入验收/汇报；潘凤严查功能、逻辑、边界、真机/模拟区别、未验证项，问题不过关一律退回，不放水";
    /** 助理积极回复（v2.9.2）：入群指令/帮助/规则文案共用这一句，保持同步。 */
    static final String ASSISTANT_ACTIVE_REPLY =
        "助理积极回复：群里与助理有关的事（@助理/Jarvis、验收、拍板、汇总、督促整改）"
        + "助理要积极实质回复，不沉默、不发确认占位；与助理无关的普通聊天不刷屏。";
    static final String RULE =
        "每一级上级有权拍板自己下级事项，但必须" + AUDIT
        + "；老板只负责拍板助理提交的事项（重大/最终）。";

    private DecisionChain() {}

    /** 一条拍板路由：层级、提交方、当前拍板人。 */
    static final class Route {
        final String level;
        final String submitter;
        final String approver;
        final String nextLevelOverride;
        Route(String level, String submitter, String approver) {
            this(level, submitter, approver, "");
        }
        Route(String level, String submitter, String approver, String nextLevelOverride) {
            this.level = level;
            this.submitter = submitter;
            this.approver = approver;
            this.nextLevelOverride = nextLevelOverride == null ? "" : nextLevelOverride.trim();
        }
        String line() {
            return "拍板层级：" + level + " · 当前拍板人：" + approver;
        }
        String full() {
            return line() + "\n审核要求：" + AUDIT;
        }
        String nextApprover() {
            if (!nextLevelOverride.isEmpty()) return nextLevelOverride;
            if (level.startsWith("L1")) return "凤雏（L2 卧龙→凤雏）";
            if (level.startsWith("L2")) return "助理（L3 凤雏→助理）";
            if (level.startsWith("L3")) return "老板（L4 助理→老板，仅重大/最终）";
            if (level.startsWith("L4")) return "无（老板最终拍板）";
            if (level.contains("潘凤")) return "凤雏+助理双同意后，助理汇总报老板";
            return "助理分流后按链逐级上";
        }
        String layeredLine(String approvedLevels) {
            return "层级链：当前层 " + level + " · 当前批准人 " + approver
                + "\n下一层：" + nextApprover()
                + "\n已批准层级：" + (approvedLevels == null || approvedLevels.isEmpty() ? "暂无" : approvedLevels)
                + "\n不能跳级：当前层批准后才进下一层，未经助理批准不进老板待拍板";
        }
    }

    private static String clean(String v) { return v == null ? "" : v.trim(); }
    private static boolean has(String t, String... keys) {
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }

    /** 按提交人（姓名/分类）+正文推断拍板路由；正文只用于潘凤分流与重大上送识别。 */
    static Route forSubmitter(String name, String category, String body) {
        String n = clean(name);
        String c = clean(category);
        String t = clean(body);
        if ("潘凤".equals(n) || ReportCenter.TESTER.equals(c)) {
            if (has(t, "复测")) return new Route("潘凤直属凤雏/助理 · 复测结论（双同意）", "潘凤",
                "凤雏+助理（须同时同意才报老板；任一不同意退回整改/复测写原因）");
            if (has(t, "测试问题", "问题清单", "未通过", "不通过", "缺陷", "bug", "Bug", "BUG"))
                return new Route("潘凤直属凤雏/助理 · 测试问题", "潘凤",
                    "助理（验收批准/驳回）·凤雏；问题清单发技术部整改，技术部不能干预结论");
            return new Route("潘凤直属凤雏/助理 · 测试结论", "潘凤",
                "助理（验收批准/驳回）·凤雏；问题清单发技术部整改");
        }
        if ("颜良".equals(n) || "文丑".equals(n) || ReportCenter.TECH_GROUP.equals(c))
            return new Route("L1 技术组→卧龙", n.isEmpty() ? "颜良/文丑" : n, "卧龙");
        if ("卧龙".equals(n) || ReportCenter.TECH.equals(c))
            return new Route("L2 卧龙→凤雏", "卧龙", "凤雏");
        if ("凤雏".equals(n) || ReportCenter.PM.equals(c))
            return new Route("L3 凤雏→助理", "凤雏", "助理");
        if (has(n, "助理") || "Jarvis".equalsIgnoreCase(n) || ReportCenter.ASSISTANT.equals(c))
            return new Route("L4 助理→老板（重大/最终）", n.isEmpty() ? "助理" : n, "老板");
        if (has(n, "老板", "群主") || "Owner".equalsIgnoreCase(n))
            return new Route("老板已定", n, "老板（已拍板）");
        return new Route("未识别提交人 · 助理初审分流", n.isEmpty() ? "未识别" : n,
            "助理（按拍板链分流，重大上老板）");
    }

    /** 结构化 current_level 对应的待确认人（当前层批准才进下一层）。 */
    static String approverForLevel(String level) {
        String l = clean(level);
        if (l.isEmpty()) return "";
        if (l.startsWith("L1")) return "卧龙";
        if (l.startsWith("L2")) return "凤雏";
        if (l.startsWith("L3")) return "助理";
        if (l.startsWith("L4")) return "老板";
        // “助理→老板”式层级取箭头后为待确认人；单名层级本身即待确认人。
        int arrow = Math.max(l.lastIndexOf('→'), l.lastIndexOf('>'));
        String tail = arrow >= 0 ? l.substring(arrow + 1) : l;
        for (String n : ReportCenter.CHAIN_NAMES) if (tail.contains(n)) return n;
        for (String n : ReportCenter.CHAIN_NAMES) if (l.contains(n)) return n;
        return "";
    }
    static String nextForLevel(String level) {
        String approver = approverForLevel(level);
        if ("卧龙".equals(approver)) return "凤雏";
        if ("凤雏".equals(approver)) return "助理";
        if ("助理".equals(approver)) return "老板（仅助理提交重大/最终）";
        if ("老板".equals(approver)) return "无（老板最终拍板）";
        return "";
    }
    /**
     * 结构化 current_level 优先于本地 route 推断：服务器定当前层/待处理上级，
     * 本地推断只作提交人等兜底。无结构化层级返回 fallback。
     */
    static Route forStructuredLevel(String currentLevel, String approver,
                                    String nextLevel, Route fallback) {
        String level = clean(currentLevel);
        if (level.isEmpty() && clean(approver).isEmpty()) return fallback;
        String who = clean(approver);
        if (who.isEmpty()) who = approverForLevel(level);
        if (who.isEmpty()) who = fallback.approver;
        String next = clean(nextLevel);
        if (next.isEmpty()) next = nextForLevel(level.isEmpty() ? who : level);
        String displayLevel = level.isEmpty() ? "待" + who + "确认" : level;
        return new Route(displayLevel, fallback.submitter, who, next);
    }

    /** 项目任务各阶段的当前拍板人（与阶段负责人对应，拍板人是其上一级）。 */
    static Route forStage(int stage) {
        switch (ProjectTaskFlow.clamp(stage)) {
            case ProjectTaskFlow.SPLIT:
                return new Route("L3 凤雏→助理", "凤雏（拆分）", "助理");
            case ProjectTaskFlow.EXECUTE:
                return new Route("L1 技术组→卧龙（卧龙方案 L2→凤雏）",
                    "颜良/文丑（执行）", "卧龙（颜良/文丑事项）·凤雏（卧龙方案事项）");
            case ProjectTaskFlow.TEST:
                return new Route("潘凤直属凤雏/助理·测试", "潘凤（测试验证）",
                    "助理（验收批准/驳回）·凤雏；问题清单发技术部整改");
            case ProjectTaskFlow.FIX:
                return new Route("L1 技术组→卧龙", "颜良/文丑（整改）", "卧龙");
            case ProjectTaskFlow.RETEST:
                return new Route("潘凤直属凤雏/助理·复测（双同意）", "潘凤（复测）",
                    "凤雏+助理（同时同意才报老板；任一不同意退回整改/复测）");
            case ProjectTaskFlow.ACCEPT:
                return new Route("L4 助理→老板（重大/最终）", "助理（凤雏+助理双同意后验收汇总）", "老板");
            case ProjectTaskFlow.DONE:
                return new Route("已完成", "助理", "老板（最终确认）");
            default:
                return new Route("未识别阶段", "", "助理（初审分流）");
        }
    }

    /** 窄屏估算：拍板行在卡片内可用宽（dp），360dp 屏减页边距与卡片内边距。 */
    static int cardTextWidthDp(int screenWidthDp) {
        return Math.max(0, screenWidthDp - 20 - 20 - 24);
    }

    /** 估算文本行数：中文按 1 字宽、英文按 0.55 字宽，字宽约字号 dp。 */
    static int estimateLines(String text, int widthDp, float textSizeSp) {
        if (text == null || text.isEmpty() || widthDp <= 0) return 0;
        double perLine = Math.max(1, widthDp / Math.max(1f, textSizeSp));
        int lines = 0;
        for (String part : text.split("\n", -1)) {
            double w = 0;
            for (int i = 0; i < part.length(); i++)
                w += part.charAt(i) < 128 ? 0.55 : 1.0;
            lines += Math.max(1, (int) Math.ceil(w / perLine));
        }
        return lines;
    }
}
