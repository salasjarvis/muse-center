package com.musecenter.musedashboard;

import java.util.Locale;

/**
 * 老板任务消息状态跟踪纯逻辑（v2.9.33 P0，无 Android 依赖可 JVM 单测）。
 * 服务器接口：action=task_tracking&message_id= 或 task_id=
 * 返回 {status, wake_names, counts, timeline}；消息行带 tracking_status。
 * 铁律：acked（已收到）≠ 已处理——收到只证明成员端拿到，
 * 处理中/已回复/已完成必须有各自真实状态，绝不由 acked 推导。
 * 旧服务器无接口/无字段时如实显示「已发送 · 跟踪待服务器」，不编造进度。
 */
final class TaskTracking {
    private TaskTracking() {}

    static final String SENT = "sent";
    static final String WOKEN = "woken";
    static final String RECEIVED = "received";
    static final String PROCESSING = "processing";
    static final String REPLIED = "replied";
    static final String COMPLETED = "completed";
    static final String REASSIGNED = "timeout_reassigned";
    static final String UNKNOWN = "unknown";

    /** 归一化服务器状态写法（英文/中文/别名都认，未知不猜）。 */
    static String normalize(String raw) {
        if (raw == null) return UNKNOWN;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty() || "null".equals(s)) return UNKNOWN;
        if (s.equals("sent") || s.equals("created") || s.equals("queued")
                || s.equals("pending") || s.equals("已发送") || s.equals("待唤醒")) return SENT;
        if (s.equals("waking") || s.equals("woken") || s.equals("wake")
                || s.equals("notified") || s.equals("已唤醒") || s.equals("唤醒中")) return WOKEN;
        if (s.equals("acked") || s.equals("ack") || s.equals("received")
                || s.equals("delivered") || s.equals("已收到") || s.equals("已确认收到")) return RECEIVED;
        if (s.equals("processing") || s.equals("working") || s.equals("doing")
                || s.equals("in_progress") || s.equals("处理中") || s.equals("执行中")) return PROCESSING;
        if (s.equals("replied") || s.equals("reply") || s.equals("responded")
                || s.equals("已回复")) return REPLIED;
        if (s.equals("completed") || s.equals("complete") || s.equals("done")
                || s.equals("finished") || s.equals("已完成")) return COMPLETED;
        if (s.equals("timeout_reassigned") || s.equals("reassigned")
                || s.equals("timeout") || s.equals("timed_out")
                || s.equals("超时转派") || s.equals("已转派")) return REASSIGNED;
        return UNKNOWN;
    }

    /** 进度序：转派是异常分支不参与单调比较，单独最高警示。 */
    static int rank(String status) {
        switch (normalize(status)) {
            case SENT: return 1;
            case WOKEN: return 2;
            case RECEIVED: return 3;
            case PROCESSING: return 4;
            case REPLIED: return 5;
            case COMPLETED: return 6;
            case REASSIGNED: return 7;
            default: return 0;
        }
    }

    /** acked 只算已收到，绝不算已处理/处理中/完成。 */
    static boolean isHandled(String status) {
        int r = rank(status);
        return r >= rank(PROCESSING) && r <= rank(COMPLETED);
    }

    static String label(String status) {
        switch (normalize(status)) {
            case SENT: return "已发送";
            case WOKEN: return "已唤醒";
            case RECEIVED: return "已收到·待处理";
            case PROCESSING: return "处理中";
            case REPLIED: return "已回复";
            case COMPLETED: return "已完成";
            case REASSIGNED: return "超时转派";
            default: return "状态未知";
        }
    }

    static String icon(String status) {
        switch (normalize(status)) {
            case SENT: return "✉";
            case WOKEN: return "🔔";
            case RECEIVED: return "✓";
            case PROCESSING: return "⏳";
            case REPLIED: return "💬";
            case COMPLETED: return "✅";
            case REASSIGNED: return "↪";
            default: return "？";
        }
    }

    /** 计数：total 为目标人数，各阶段人数钳制在 [0,total] 内保证一致。 */
    static final class Counts {
        int total, woken, received, processing, replied, completed, reassigned;
        Counts clamp() {
            if (total < 0) total = 0;
            woken = clampOne(woken); received = clampOne(received);
            processing = clampOne(processing); replied = clampOne(replied);
            completed = clampOne(completed); reassigned = clampOne(reassigned);
            return this;
        }
        private int clampOne(int v) {
            if (v < 0) return 0;
            return total > 0 && v > total ? total : v;
        }
        boolean any() {
            return total > 0 || woken > 0 || received > 0 || processing > 0
                    || replied > 0 || completed > 0 || reassigned > 0;
        }
        /** 计数文案：acked 单列「已收到」，不并入处理中/已完成。 */
        String line() {
            clamp();
            if (!any()) return "";
            StringBuilder sb = new StringBuilder();
            if (total > 0) sb.append("目标 ").append(total).append(" 人");
            append(sb, "已唤醒", woken);
            append(sb, "已收到", received);
            append(sb, "处理中", processing);
            append(sb, "已回复", replied);
            append(sb, "已完成", completed);
            append(sb, "转派", reassigned);
            return sb.toString();
        }
        private void append(StringBuilder sb, String name, int v) {
            if (v <= 0) return;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(name).append(" ").append(v);
            if (total > 0) sb.append("/").append(total);
        }
    }

    /**
     * 消息行状态条文案。hasTracking=false（旧服务器无字段）时
     * 只说已发送+跟踪待服务器，不假装已唤醒/已收到。
     */
    static String chipLabel(String status, java.util.List<String> wakeNames,
                            Counts counts, boolean hasTracking) {
        if (!hasTracking) return "✉ 已发送 · 跟踪待服务器 ›";
        String st = normalize(status);
        StringBuilder sb = new StringBuilder(icon(st)).append(" ").append(label(st));
        if (WOKEN.equals(st) && wakeNames != null && !wakeNames.isEmpty())
            sb.append(" ").append(joinNames(wakeNames, 4));
        String countsLine = counts == null ? "" : counts.line();
        if (!countsLine.isEmpty()) sb.append(" · ").append(countsLine);
        else if (wakeNames != null && !wakeNames.isEmpty() && !WOKEN.equals(st))
            sb.append(" · 已唤醒 ").append(joinNames(wakeNames, 4));
        sb.append(" ›");
        return sb.toString();
    }

    static String joinNames(java.util.List<String> names, int max) {
        if (names == null || names.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (String n : names) {
            if (n == null || n.trim().isEmpty()) continue;
            if (shown >= max) break;
            if (sb.length() > 0) sb.append("、");
            sb.append(n.trim());
            shown++;
        }
        int rest = names.size() - shown;
        if (rest > 0) sb.append(" 等").append(names.size()).append("人");
        return sb.toString();
    }

    /** 是否给这条消息显示跟踪条：只老板自己的任务消息（有 task 或有跟踪字段）。 */
    static boolean shouldShow(boolean own, long taskId, boolean hasTask, boolean hasTracking) {
        return own && (taskId > 0 || hasTask || hasTracking);
    }

    /** 时间线一行：时间 + 状态/事件 + 人 + 详情，缺什么不编什么。 */
    static String timelineLine(String time, String statusOrEvent,
                               String name, String detail) {
        StringBuilder sb = new StringBuilder();
        String t = time == null ? "" : time.trim().replace('T', ' ');
        if (t.length() > 19) t = t.substring(0, 19);
        if (!t.isEmpty()) sb.append(t).append("  ");
        String st = normalize(statusOrEvent);
        if (!UNKNOWN.equals(st)) sb.append(icon(st)).append(" ").append(label(st));
        else if (statusOrEvent != null && !statusOrEvent.trim().isEmpty())
            sb.append(statusOrEvent.trim());
        if (name != null && !name.trim().isEmpty()) sb.append(" · ").append(name.trim());
        if (detail != null && !detail.trim().isEmpty()) sb.append(" · ").append(detail.trim());
        return sb.toString().trim();
    }

    /** 旧服务器容错文案：明说接口未提供，只展示消息行已有状态。 */
    static String legacyNote(int httpCode) {
        if (httpCode == 404 || httpCode == 501)
            return "服务器尚未提供 task_tracking 接口（HTTP " + httpCode
                    + "），以下只显示消息行已有状态，不编造时间线。";
        if (httpCode > 0)
            return "跟踪接口返回异常（HTTP " + httpCode + "），以下只显示消息行已有状态。";
        return "跟踪接口暂时连不上，以下只显示消息行已有状态，稍后点开重试。";
    }
}
