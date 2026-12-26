package com.musecenter.musedashboard;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 总分工模式纯逻辑（手机端）：助理拆分 · 全员并行 · 助理汇总。
 *
 * 与日常凤雏拆分的区别：日常项目需求交凤雏（项目经理）拆分安排、逐级流转，
 * 助理只在最后验收汇总；总分工模式由助理亲自拆分并直接分派全员并行执行，
 * 全部子任务完成后由助理汇总结果报老板，中间不走凤雏拆分与逐级汇报。
 *
 * 本类不依赖 Android / JSON，状态文案、进度、校验都可单测；
 * CenterActivity 只负责把服务器字段喂进来并渲染。
 */
final class ChiefSplitFlow {
    static final String TITLE = "总分工模式";
    static final String ENTRY_LABEL = "总分工模式";
    static final String PAGE_SUB = "助理拆分 · 全员并行 · 助理汇总";
    static final String INTRO =
        "总分工模式：需求直接交助理拆分，助理分派全员并行执行，全部完成后由助理汇总报老板。"
        + "与日常凤雏拆分不同——日常项目交凤雏拆分安排、逐级流转、助理只在最后验收汇总；"
        + "总分工不走凤雏拆分，适合要全员同时动手、尽快拿到汇总结果的需求。";
    static final String HELP_LINE =
        "总分工模式在更多→总分工模式：助理亲自拆分、全员并行执行、助理汇总，"
        + "与日常交凤雏拆分安排不同。";
    static final String SUBMIT_BUTTON = "交给助理拆分";
    static final String SUBMITTING_BUTTON = "提交中…";
    static final String SUCCESS_TOAST = "已交助理拆分，全员并行后由助理汇总";
    static final int MAX_BODY_LENGTH = 8000;

    static final int STAGE_WAIT_SPLIT = 0;   // 待助理拆分
    static final int STAGE_PARALLEL = 1;     // 已分派并行中
    static final int STAGE_WAIT_SUMMARY = 2; // 待助理汇总
    static final int STAGE_SUMMARIZED = 3;   // 已汇总
    static final String[] STAGES = {
        "待助理拆分", "已分派并行中", "待助理汇总", "已汇总"
    };

    private ChiefSplitFlow() {}

    /** 需求校验：返回空串表示可提交，否则是给老板看的失败原因（不假成功）。 */
    static String validate(String body) {
        String text = clean(body);
        if (text.isEmpty()) return "先写需求，再交给助理拆分";
        if (text.length() > MAX_BODY_LENGTH)
            return "需求太长（" + text.length() + " 字，上限 " + MAX_BODY_LENGTH + " 字），请精简后再提交";
        return "";
    }

    static String normalizeBody(String body) {
        return clean(body);
    }

    /** 服务器返回里只认总分工记录：mode=chief 或未带 mode（兼容）；其它模式不混进看板。 */
    static boolean isChiefMode(String mode) {
        String m = clean(mode).toLowerCase(Locale.ROOT);
        return m.isEmpty() || "chief".equals(m) || "chief_split".equals(m)
                || "total_division".equals(m) || "总分工".equals(m);
    }

    static boolean isFailedStatus(String status) {
        String s = clean(status).toLowerCase(Locale.ROOT);
        return "failed".equals(s) || "error".equals(s) || "fail".equals(s);
    }

    static boolean isCancelledStatus(String status) {
        String s = clean(status).toLowerCase(Locale.ROOT);
        return "cancelled".equals(s) || "canceled".equals(s) || "cancel".equals(s);
    }

    /**
     * 总分工阶段判定。优先级：失败/取消单独显示；已有汇总文本即已汇总；
     * 服务器明示已汇总即已汇总；子任务全完成但还没汇总即待助理汇总；
     * 已有子任务（或服务器明示已分派/执行中）即已分派并行中；其余待助理拆分。
     */
    static int stageIndex(String status, int total, int done, boolean hasSummary) {
        String s = clean(status).toLowerCase(Locale.ROOT);
        if (hasSummary) return STAGE_SUMMARIZED;
        // 空汇总不误判：无汇总文本且子任务没全完成，绝不显示已汇总/待汇总
        if (total > 0 && done >= total) {
            if (containsAny(s, "summarized", "summary_done", "completed", "finished", "closed", "done"))
                return STAGE_SUMMARIZED;
            return STAGE_WAIT_SUMMARY;
        }
        if (total > 0) return STAGE_PARALLEL;
        if (containsAny(s, "assigned", "running", "doing",
                "in_progress", "parallel", "dispatched")) return STAGE_PARALLEL;
        return STAGE_WAIT_SPLIT;
    }

    static String stageLabel(int stage) {
        return STAGES[clampStage(stage)];
    }

    /** 状态文案：四阶段固定文案，失败/取消不冒充任何阶段。 */
    static String statusLabel(String status, int total, int done, boolean hasSummary) {
        if (isFailedStatus(status)) return "失败";
        if (isCancelledStatus(status)) return "已取消";
        return stageLabel(stageIndex(status, total, done, hasSummary));
    }

    static String stageText(int stage) {
        int current = clampStage(stage);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < STAGES.length; i++) {
            if (i > 0) out.append(" → ");
            out.append(i < current ? "● " : i == current ? "◉ " : "○ ").append(STAGES[i]);
        }
        return out.toString();
    }

    static boolean isTaskDone(String status) {
        String s = clean(status).toLowerCase(Locale.ROOT);
        return "done".equals(s) || "completed".equals(s) || "complete".equals(s)
            || "finished".equals(s) || "success".equals(s);
    }

    static boolean isTaskFailed(String status) {
        return isFailedStatus(status);
    }

    static boolean isTaskDoing(String status) {
        String s = clean(status).toLowerCase(Locale.ROOT);
        return "doing".equals(s) || "running".equals(s) || "in_progress".equals(s)
            || "processing".equals(s) || "working".equals(s);
    }

    /** 子任务状态文案：未知状态原样显示，不编造。 */
    static String taskStatusLabel(String status) {
        String s = clean(status).toLowerCase(Locale.ROOT);
        if (isTaskDone(s)) return "✅ 已完成";
        if (isTaskDoing(s)) return "🟡 执行中";
        if (isTaskFailed(s)) return "❌ 失败";
        if (isCancelledStatus(s)) return "已取消";
        if ("blocked".equals(s)) return "⛔ 卡住";
        if ("assigned".equals(s) || "dispatched".equals(s)) return "已分派";
        if (s.isEmpty() || "pending".equals(s) || "waiting".equals(s)
                || "queued".equals(s) || "todo".equals(s) || "new".equals(s)) return "⏳ 待执行";
        return clean(status);
    }

    /**
     * 进度计数：子任务数组是事实来源，有数组就按数组数；
     * 没有数组才用服务器 counts 兜底。返回 {done,total,doing,failed}。
     */
    static int[] resolveCounts(String[] taskStatuses,
                               int countsTotal, int countsDone,
                               int countsDoing, int countsFailed) {
        if (taskStatuses != null && taskStatuses.length > 0) {
            int done = 0, doing = 0, failed = 0;
            for (String st : taskStatuses) {
                if (isTaskDone(st)) done++;
                else if (isTaskFailed(st)) failed++;
                else if (isTaskDoing(st)) doing++;
            }
            return new int[]{done, taskStatuses.length, doing, failed};
        }
        int total = Math.max(0, countsTotal);
        int done = Math.max(0, Math.min(total, countsDone));
        int doing = Math.max(0, countsDoing);
        int failed = Math.max(0, countsFailed);
        return new int[]{done, total, doing, failed};
    }

    static int percent(int done, int total) {
        if (total <= 0) return 0;
        return Math.max(0, Math.min(100, Math.round(done * 100f / total)));
    }

    static String progressText(int done, int total, int doing, int failed) {
        if (total <= 0) return "子任务：待助理拆分后显示";
        StringBuilder sb = new StringBuilder();
        sb.append("子任务完成 ").append(done).append("/").append(total)
          .append(" · ").append(percent(done, total)).append("%");
        if (doing > 0) sb.append(" · 执行中 ").append(doing);
        int pending = total - done - doing - failed;
        if (pending > 0) sb.append(" · 待执行 ").append(pending);
        if (failed > 0) sb.append(" · 失败 ").append(failed);
        return sb.toString();
    }

    static String assigneeText(String assigneeName) {
        String name = clean(assigneeName);
        return name.isEmpty() ? "未指定负责人" : name;
    }

    /** 截止时间：字符串原样；纯数字时间戳（秒/毫秒）转本地时间；空为未填写。 */
    static String deadlineText(String deadline) {
        String value = clean(deadline);
        if (value.isEmpty()) return "截止：未填写";
        if (value.matches("\\d{10,13}")) {
            try {
                long ts = Long.parseLong(value);
                if (value.length() == 10) ts *= 1000L;
                String formatted = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                    .format(new Date(ts));
                return "截止：" + formatted;
            } catch (Exception ignored) {
                // 解析失败就原样显示，不编造
            }
        }
        return "截止：" + value;
    }

    /** 汇总区文案：有汇总显示汇总；没有就按阶段明说还没汇总，不假装已有结果。 */
    static String summaryText(String summary, int stage) {
        String text = clean(summary);
        if (!text.isEmpty()) return "助理汇总：" + text;
        if (clampStage(stage) == STAGE_SUMMARIZED)
            return "助理汇总：已汇总，但服务器未返回汇总文本";
        if (clampStage(stage) == STAGE_WAIT_SUMMARY)
            return "助理汇总：子任务已完成，待助理汇总";
        return "助理汇总：待全部子任务完成后由助理汇总";
    }

    static String shorten(String text, int max) {
        String value = clean(text);
        if (max <= 0 || value.length() <= max) return value;
        return value.substring(0, max) + "…";
    }

    private static int clampStage(int stage) {
        return Math.max(STAGE_WAIT_SPLIT, Math.min(STAGE_SUMMARIZED, stage));
    }

    private static boolean containsAny(String text, String... keys) {
        for (String key : keys) if (text.contains(key)) return true;
        return false;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
