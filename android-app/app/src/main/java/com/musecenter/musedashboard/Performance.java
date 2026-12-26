package com.musecenter.musedashboard;

/**
 * 绩效制纯逻辑（v2.9.1）。
 *
 * 所有员工适应绩效制：上级给下级打分，根据工作效率、工作能力等评分；
 * 员工懈怠时，上级有义务、有权限协助员工提出整改措施并对下属进行整改。
 *
 * 评分链（只能按此链打分，不跨级、不自评）：
 * 卧龙评颜良、文丑；凤雏评卧龙和潘凤；助理评凤雏；老板评助理。
 * 潘凤由凤雏评（直属凤雏和助理，不归技术部管，技术部不评潘凤）。
 *
 * 评分维度：效率 / 能力 / 质量 / 响应 / 整改落实，每项 0–100 分。
 * 懈怠处理：先提醒协助 → 定整改措施与期限 → 复评 → 未改逐级上报。
 */
final class Performance {
    /** 评分关系：{评分人（上级）, 被评人（下级）}，顺序即评分链展示顺序。 */
    static final String[][] PAIRS = {
        {"卧龙", "颜良"},
        {"卧龙", "文丑"},
        {"凤雏", "卧龙"},
        {"凤雏", "潘凤"},
        {"助理", "凤雏"},
        {"老板", "助理"},
    };

    static final String[] DIMENSIONS = {"效率", "能力", "质量", "响应", "整改落实"};
    static final String[] DIMENSION_DESC = {
        "效率：任务完成速度、节点是否按时、拖延情况",
        "能力：独立解决问题的水平、方案与执行质量上限",
        "质量：产出正确性、返工次数、验证是否扎实（模拟不冒充真机）",
        "响应：被点名/被派活后回复与推进的及时性，不失联",
        "整改落实：问题清单/整改措施是否按期限逐项改完并复评通过",
    };

    /** 复评/整改状态。 */
    static final String[] STATUSES = {
        "未需整改", "提醒协助中", "整改中", "待复评", "复评通过", "未改已上报"
    };

    static final String RULE =
        "绩效制：所有员工适应绩效制，上级给下级打分，根据工作效率、工作能力评分"
        + "（维度：效率/能力/质量/响应/整改落实，每项0–100分）。"
        + "员工懈怠，上级有义务、有权限协助员工提出整改措施并对下属进行整改；"
        + "打分要实事求是、证据说话，不敷衍、不放水、不打击报复，评语写清依据。";
    static final String CHAIN =
        "评分链：卧龙评颜良、文丑 · 凤雏评卧龙和潘凤 · 助理评凤雏 · 老板评助理。"
        + "只能按此链打分，不跨级、不自评；潘凤不归技术部管、由凤雏评，技术部不评潘凤。";
    static final String SLACK_FLOW =
        "懈怠整改流程：①先提醒协助——上级先提醒并协助找卡点，不一上来就上报；"
        + "②定整改措施与期限——写明改什么、怎么改、期限到哪天，上级跟进督促；"
        + "③复评——到期由原评分上级复评打分，看整改落实；"
        + "④未改逐级上报——复评仍未改，按评分链逐级上报上一级"
        + "（颜良/文丑→卧龙→凤雏→助理→老板；潘凤→凤雏→助理→老板），不越级、不瞒报。";
    static final String RECORD_RULE =
        "评分记录可见：评分人、被评人、各维度分数、平均分、时间、评语、整改措施/期限/复评状态"
        + "都记在记录里；只存本机（电脑服务器单线路），不上传服务器。";

    /** 平均分低于此线，或任一维度低于 LOW_DIM，即视为懈怠/待整改，必须定整改措施与期限。 */
    static final int RECTIFY_AVG = 70;
    static final int LOW_DIM = 60;

    private Performance() {}

    static String pairLabel(int i) {
        int idx = Math.max(0, Math.min(PAIRS.length - 1, i));
        return PAIRS[idx][0] + " 评 " + PAIRS[idx][1];
    }

    static String[] pairLabels() {
        String[] out = new String[PAIRS.length];
        for (int i = 0; i < PAIRS.length; i++) out[i] = pairLabel(i);
        return out;
    }

    /** 是否在评分链内（评分人必须是被评人的直接上级）。 */
    static boolean canRate(String rater, String ratee) {
        if (rater == null || ratee == null) return false;
        String a = rater.trim(), b = ratee.trim();
        for (String[] p : PAIRS) if (p[0].equals(a) && p[1].equals(b)) return true;
        return false;
    }

    /** 被评人的评分上级；不在链内返回空串。 */
    static String raterFor(String ratee) {
        if (ratee == null) return "";
        String b = ratee.trim();
        for (String[] p : PAIRS) if (p[1].equals(b)) return p[0];
        return "";
    }

    /**
     * 未改逐级上报的下一级：报给评分人的上级。
     * 颜良/文丑→凤雏（经卧龙上报）… 实际链：上报对象是评分人的评分人；
     * 助理未改报老板，老板是终点返回空串。
     */
    static String escalateTo(String ratee) {
        String rater = raterFor(ratee);
        if (rater.isEmpty() || "老板".equals(rater)) return "老板".equals(rater) ? "" : "";
        String up = raterFor(rater);
        return up.isEmpty() ? "老板" : up;
    }

    /** 上报路径文案，如「颜良未改：卧龙 → 凤雏 → 助理 → 老板」。 */
    static String escalatePath(String ratee) {
        if (ratee == null || raterFor(ratee).isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(ratee.trim()).append("未改逐级上报：");
        String cur = ratee.trim();
        java.util.Set<String> seen = new java.util.HashSet<>();
        while (true) {
            String rater = raterFor(cur);
            if (rater.isEmpty() || !seen.add(rater)) break;
            if (sb.charAt(sb.length() - 1) != '：') sb.append(" → ");
            sb.append(rater);
            if ("老板".equals(rater)) break;
            cur = rater;
        }
        return sb.toString();
    }

    /** 分数合法性：五项齐全且每项 0–100。 */
    static boolean validScores(int[] scores) {
        if (scores == null || scores.length != DIMENSIONS.length) return false;
        for (int s : scores) if (s < 0 || s > 100) return false;
        return true;
    }

    /** 解析一项分数输入：空/非数字/越界返回 -1。 */
    static int parseScore(String text) {
        if (text == null) return -1;
        String t = text.trim();
        if (t.isEmpty()) return -1;
        try {
            int v = Integer.parseInt(t);
            return (v >= 0 && v <= 100) ? v : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static double average(int[] scores) {
        if (!validScores(scores)) return -1;
        int sum = 0;
        for (int s : scores) sum += s;
        return sum * 1.0 / scores.length;
    }

    static String grade(double avg) {
        if (avg < 0) return "未评分";
        if (avg >= 90) return "优秀";
        if (avg >= 80) return "良好";
        if (avg >= RECTIFY_AVG) return "合格";
        if (avg >= LOW_DIM) return "待整改";
        return "懈怠预警";
    }

    /** 是否必须进入整改：平均分低于合格线，或任一维度低于 60。 */
    static boolean needsRectification(int[] scores) {
        if (!validScores(scores)) return false;
        if (average(scores) < RECTIFY_AVG) return true;
        for (int s : scores) if (s < LOW_DIM) return true;
        return false;
    }

    /** 状态是否要求已填写整改措施与期限。 */
    static boolean statusNeedsPlan(String status) {
        return "提醒协助中".equals(status) || "整改中".equals(status)
            || "待复评".equals(status) || "未改已上报".equals(status);
    }

    /**
     * 录入校验，返回空串表示通过，否则返回要提示的原因。
     * 低分必须定整改措施+期限，且状态不能选「未需整改/复评通过」糊弄过去。
     */
    static String validate(int pairIndex, int[] scores, String comment,
                           String measure, String deadline, String status) {
        if (pairIndex < 0 || pairIndex >= PAIRS.length) return "请选择评分关系（按评分链）";
        if (!validScores(scores)) return "五项维度分数都要填 0–100 的整数";
        String st = status == null ? "" : status.trim();
        boolean known = false;
        for (String s : STATUSES) if (s.equals(st)) known = true;
        if (!known) return "请选择整改/复评状态";
        boolean low = needsRectification(scores);
        String m = measure == null ? "" : measure.trim();
        String d = deadline == null ? "" : deadline.trim();
        if (low && ("未需整改".equals(st) || "复评通过".equals(st)))
            return "分数已到待整改线（平均<70或任一项<60），状态不能选「" + st
                + "」，请选提醒协助中/整改中并定整改措施与期限";
        if ((low || statusNeedsPlan(st)) && m.isEmpty())
            return "请填写整改措施（上级协助提出：改什么、怎么改）";
        if ((low || statusNeedsPlan(st)) && d.isEmpty())
            return "请填写整改期限（到期复评，未改逐级上报）";
        return "";
    }

    /** 维度分数一行文案：效率80 · 能力75 · … */
    static String scoresLine(int[] scores) {
        if (!validScores(scores)) return "维度分数不完整";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < DIMENSIONS.length; i++) {
            if (i > 0) sb.append(" · ");
            sb.append(DIMENSIONS[i]).append(scores[i]);
        }
        return sb.toString();
    }

    static String avgText(double avg) {
        if (avg < 0) return "—";
        return (Math.abs(avg - Math.round(avg)) < 0.05)
            ? String.valueOf(Math.round(avg))
            : String.format(java.util.Locale.ROOT, "%.1f", avg);
    }

    /** 窄屏估算：卡片内可用宽（dp），360dp 屏减页边距与卡片内边距。 */
    static int cardTextWidthDp(int screenWidthDp) {
        return Math.max(0, screenWidthDp - 20 - 20 - 24);
    }

    /** 低分整改是否已过期限：期限可写日期或“3天内”类相对说法，解析不了不判超时。 */
    static boolean rectifyOverdue(String deadline, String status, long nowMillis) {
        if ("复评通过".equals(status) || "未需整改".equals(status)) return false;
        long due = ProjectTaskFlow.parseDeadlineMillis(deadline);
        return due > 0 && nowMillis > due;
    }

    static String rectifyDeadlineText(String deadline, String status, long nowMillis) {
        String d = deadline == null ? "" : deadline.trim();
        if (d.isEmpty()) return "整改期限：未填写（低分必须定期限）";
        if (rectifyOverdue(d, status, nowMillis))
            return "● 整改已超时 · 整改期限：" + d + "（到期未复评通过，未改逐级上报）";
        return "整改期限：" + d + "（到期复评，未改逐级上报）";
    }
}
