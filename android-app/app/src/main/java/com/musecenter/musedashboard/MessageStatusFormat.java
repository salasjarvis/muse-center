package com.musecenter.musedashboard;

import java.util.Locale;

/**
 * 新回复格式解析纯逻辑（v2.9.34，无 Android 依赖可 JVM 单测）。
 * 服务器正文格式：
 *   【消息状态】
 *   模式：普通｜任务ID：12｜任务名：X｜跟踪：是｜消息ID：34｜mention_id：56｜
 *   状态：处理中｜负责人：卧龙｜唤醒名单：凤雏、卧龙｜merged关闭数：2｜时间：…
 *   （空一行）
 *   【消息内容】
 *   正文…
 * 手机解析状态区后只渲染一个紧凑状态区 + 空一行 + 【消息内容】正文，
 * 不再叠加旧回复头/跟踪条重复堆叠。字段缺失不编造；旧【模式：…】头也认。
 */
final class MessageStatusFormat {
    private MessageStatusFormat() {}

    static final String[] ORDER = {
        "group", "mode", "task", "tracking", "messageId", "mentionId",
        "status", "owner", "wake", "mergedClosed", "time"
    };
    static final java.util.Map<String, String> LABELS = new java.util.HashMap<>();
    static {
        LABELS.put("group", "所在群");
        LABELS.put("mode", "模式");
        LABELS.put("task", "任务");
        LABELS.put("tracking", "跟踪");
        LABELS.put("messageId", "消息ID");
        LABELS.put("mentionId", "mention_id");
        LABELS.put("status", "状态");
        LABELS.put("owner", "负责人");
        LABELS.put("wake", "唤醒名单");
        LABELS.put("mergedClosed", "merged关闭数");
        LABELS.put("time", "时间");
    }

    static final class Parsed {
        boolean hasStatus = false;
        final java.util.Map<String, String> fields = new java.util.LinkedHashMap<>();
        String content = "";
        String get(String key) {
            String v = fields.get(key);
            return v == null ? "" : v;
        }
        void putIfAbsent(String key, String value) {
            if (value == null || value.trim().isEmpty()) return;
            if (get(key).isEmpty()) fields.put(key, value.trim());
        }
        /** 紧凑状态区一行（自动换行）：只显示已有字段，顺序固定。 */
        String statusLine() {
            StringBuilder sb = new StringBuilder("【消息状态】");
            boolean first = true;
            for (String key : ORDER) {
                String v = get(key);
                if (v.isEmpty()) continue;
                sb.append(first ? " " : "｜");
                first = false;
                sb.append(LABELS.get(key)).append("：").append(v);
            }
            return sb.toString();
        }
    }

    private static String canonicalKey(String rawKey) {
        String k = rawKey == null ? "" : rawKey.trim().toLowerCase(Locale.ROOT)
                .replace(" ", "").replace("_", "").replace("-", "");
        switch (k) {
            case "所在群": case "群": case "群聊": case "group": case "grouplabel": case "sessiontitle": return "group";
            case "模式": case "mode": case "chatmode": return "mode";
            case "任务": case "任务id": case "task": case "taskid": return "taskId";
            case "任务名": case "taskname": return "taskName";
            case "跟踪": case "tracking": case "track": return "tracking";
            case "消息id": case "messageid": case "msgid": case "id": return "messageId";
            case "mentionid": case "mention": return "mentionId";
            case "状态": case "status": case "trackingstatus": return "status";
            case "负责人": case "owner": case "assignee": case "responsible":
            case "处理人": return "owner";
            case "唤醒名单": case "唤醒": case "wakenames": case "wake": return "wake";
            case "merged关闭数": case "mergedclosed": case "mergedclosedcount":
            case "mergedclosecount": case "mergedcount": case "关闭数": return "mergedClosed";
            case "时间": case "time": case "createdat": case "at": return "time";
            default: return "";
        }
    }

    private static void putField(Parsed p, String rawKey, String rawValue) {
        String key = canonicalKey(rawKey);
        String value = rawValue == null ? "" : rawValue.trim();
        if (key.isEmpty() || value.isEmpty() || "null".equalsIgnoreCase(value)) return;
        if ("taskId".equals(key) || "taskName".equals(key)) {
            // 任务ID 与任务名合并成一个「任务」字段，不重复占位
            String cur = p.get("task");
            String piece = "taskId".equals(key)
                    ? (value.matches("\\d+") ? "#" + value : value) : value;
            if (cur.isEmpty() || "有".equals(cur) || "无".equals(cur)) {
                if ("taskName".equals(key) && "无".equals(value) && !cur.isEmpty()) return;
                p.fields.put("task", piece);
            } else if (!cur.contains(piece)) {
                // #id 在前、任务名在后
                p.fields.put("task", piece.startsWith("#") ? piece + " " + cur : cur + " " + piece);
            }
            return;
        }
        if (p.get(key).isEmpty()) p.fields.put(key, value);
    }

    private static void parseFields(Parsed p, String section) {
        if (section == null) return;
        for (String token : section.split("[｜|;；\\n]")) {
            String t = token.trim();
            if (t.isEmpty()) continue;
            int cut = -1;
            for (int i = 0; i < t.length(); i++) {
                char ch = t.charAt(i);
                if (ch == '：' || ch == ':' || ch == '=') { cut = i; break; }
            }
            if (cut <= 0) continue;
            putField(p, t.substring(0, cut), t.substring(cut + 1));
        }
    }

    private static String stripContentHeading(String s) {
        String t = s == null ? "" : s.trim();
        while (t.startsWith("【消息内容】") || t.startsWith("【消息内容：")
                || t.startsWith("【消息内容:")) {
            int end = t.indexOf('】');
            if (end < 0) break;
            String inside = "";
            if (t.charAt(5) == '：' || t.charAt(5) == ':')
                inside = t.substring(6, end).trim();
            t = (inside + "\n" + t.substring(end + 1)).trim();
        }
        return t;
    }

    /** 解析正文；无状态区时 hasStatus=false、content=原文（不吃普通聊天）。 */
    static Parsed parse(String body) {
        Parsed p = new Parsed();
        String t = body == null ? "" : body.trim();
        p.content = t;
        if (t.isEmpty()) return p;
        // 新格式：【消息状态】区 + 空一行 + 【消息内容】正文
        if (t.startsWith("【消息状态】") || t.startsWith("【消息状态：")
                || t.startsWith("【消息状态:")) {
            int headEnd = t.indexOf('】');
            if (headEnd < 0) return p;
            String inline = "";
            if (t.length() > 5 && (t.charAt(5) == '：' || t.charAt(5) == ':'))
                inline = t.substring(6, headEnd);
            String rest = t.substring(headEnd + 1).trim();
            int contentAt = rest.indexOf("【消息内容");
            String section;
            String content;
            if (contentAt >= 0) {
                section = rest.substring(0, contentAt);
                content = stripContentHeading(rest.substring(contentAt));
            } else {
                // 无内容标记：状态字段块到第一个空行为止，其余是正文
                int blank = rest.indexOf("\n\n");
                if (blank >= 0) {
                    section = rest.substring(0, blank);
                    content = stripContentHeading(rest.substring(blank));
                } else {
                    section = rest;
                    content = "";
                }
            }
            parseFields(p, inline);
            parseFields(p, section);
            p.hasStatus = true;
            p.content = content;
            return p;
        }
        // 旧回复头【模式：…｜任务：…｜跟踪：…｜任务名：…】同样解析成状态区，不重复显示
        if (ReplyHeader.hasHeader(t)) {
            parseFields(p, ReplyHeader.extract(t)
                    .replace("【", "").replace("】", ""));
            p.hasStatus = !p.fields.isEmpty();
            p.content = stripContentHeading(ReplyHeader.strip(t));
            return p;
        }
        // 只有【消息内容】标记：去标记显示正文，不编造状态区
        if (t.startsWith("【消息内容")) p.content = stripContentHeading(t);
        return p;
    }
}
