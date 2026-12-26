package com.musecenter.musedashboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 聊天分类（v2.9.8）：第一个是总聊天（全体成员，规则更新等杂事都在这里），
 * 后续每个新建项目单独一个项目聊天，只讨论当前项目，不串到总聊天或其他项目。
 *
 * 总聊天判定顺序：服务器显式标记（scope/type=general|main|global、is_general）
 * > 标题明确写总聊天/主群聊 > 聊天会话中 id 最小者（第一个会话）。
 * 本类为纯逻辑，可离线模拟验证排序、草稿隔离与发送上下文。
 */
final class ChatScope {
    static final String GENERAL = "general";
    static final String PROJECT = "project";
    static final String GENERAL_LABEL = "总聊天";
    static final String GENERAL_DESC = "全体成员都在这里 · 规则更新等杂事放总聊天";

    private ChatScope() {}

    /** 一条聊天会话的分类输入（服务器 sessions 列表的最小投影）。 */
    static final class SessionRef {
        final int id;
        final String title;
        final String scopeHint;   // scope/type/category 等显式字段拼接，可空
        final boolean generalFlag;
        final boolean totalDivision; // 总分工专属会话：进聊天列表但绝不当总聊天
        final String groupScope; // tech/test 分组群聊，空=普通项目
        final int pinOrder; // 总聊天0 技术组1 测试组2，其余999
        SessionRef(int id, String title, String scopeHint, boolean generalFlag) {
            this(id, title, scopeHint, generalFlag, false);
        }
        SessionRef(int id, String title, String scopeHint, boolean generalFlag,
                   boolean totalDivision) {
            this(id, title, scopeHint, generalFlag, totalDivision, "", 999);
        }
        SessionRef(int id, String title, String scopeHint, boolean generalFlag,
                   boolean totalDivision, String groupScope, int pinOrder) {
            this.id = id;
            this.title = title == null ? "" : title.trim();
            this.scopeHint = scopeHint == null ? "" : scopeHint.trim().toLowerCase(Locale.ROOT);
            this.generalFlag = generalFlag;
            this.totalDivision = totalDivision;
            this.groupScope = groupScope == null ? "" : groupScope.trim();
            this.pinOrder = pinOrder;
        }
        boolean isGroup() { return !groupScope.isEmpty(); }
    }

    static boolean explicitGeneral(SessionRef s) {
        if (s == null || s.totalDivision || s.isGroup()) return false;
        if (s.generalFlag) return true;
        String h = s.scopeHint;
        if (h.equals(GENERAL) || h.equals("main") || h.equals("global")
                || h.equals("all") || h.equals("lobby") || h.contains("总聊天")
                || h.contains("主群")) return true;
        String t = s.title;
        return t.equals(GENERAL_LABEL) || t.contains("总聊天") || t.equals("主群聊")
                || t.equals("总群聊") || t.equals("全体群聊");
    }

    /** 总聊天会话 id；无聊天会话返回 0。显式标记优先，其次 id 最小（第一个）。 */
    static int generalSessionId(List<SessionRef> sessions) {
        if (sessions == null) return 0;
        int smallest = -1;
        for (SessionRef s : sessions) {
            if (s == null || s.id < 0 || s.totalDivision || s.isGroup()) continue;
            if (explicitGeneral(s)) return s.id;
            if (smallest < 0 || s.id < smallest) smallest = s.id;
        }
        return smallest < 0 ? 0 : smallest;
    }

    static boolean isGeneral(int sessionId, int generalId) {
        return sessionId == generalId;
    }

    static String scopeOf(int sessionId, int generalId) {
        return isGeneral(sessionId, generalId) ? GENERAL : PROJECT;
    }

    /** 分类展示名：总聊天 / 项目「标题」；标题缺失时用会话编号，不编造项目名。 */
    static String labelOf(int sessionId, int generalId, String title) {
        if (isGeneral(sessionId, generalId)) return GENERAL_LABEL;
        String t = title == null ? "" : title.trim();
        if (t.isEmpty()) t = "对话 #" + sessionId;
        return "项目「" + t + "」";
    }

    /** 分类展示名（总分工可辨识）：⚑ 总分工「标题」。 */
    static String labelOf(int sessionId, int generalId, String title,
                          boolean totalDivision) {
        if (totalDivision) {
            String t = title == null ? "" : title.trim();
            if (t.isEmpty()) t = "总分工 #" + sessionId;
            return t.startsWith("⚑") ? t : "⚑ 总分工「" + t + "」";
        }
        return labelOf(sessionId, generalId, title);
    }

    /** 项目聊天说明：只讨论当前项目。 */
    static String projectDesc(String title) {
        String t = title == null ? "" : title.trim();
        return t.isEmpty() ? "只讨论当前项目，不串到总聊天或其他项目"
                : "只讨论「" + t + "」，不串到总聊天或其他项目";
    }

    /**
     * 分类列表顺序：总聊天(0)→技术组(1)→测试组(2)置顶隔离，
     * 其余项目按 id 从新到旧；顺序稳定，轮询不跳。
     */
    static List<SessionRef> orderedForList(List<SessionRef> sessions) {
        List<SessionRef> out = new ArrayList<>();
        if (sessions == null) return out;
        int generalId = generalSessionId(sessions);
        SessionRef general = null;
        List<SessionRef> projects = new ArrayList<>();
        for (SessionRef s : sessions) {
            if (s == null || s.id < 0) continue;
            if (s.id == generalId) general = s;
            else projects.add(s);
        }
        Collections.sort(projects, (a, b) -> {
            int pa = a.isGroup() ? a.pinOrder : 999, pb = b.isGroup() ? b.pinOrder : 999;
            if (pa != pb) return Integer.compare(pa, pb);
            return Integer.compare(b.id, a.id);
        });
        if (general != null) out.add(general);
        out.addAll(projects);
        return out;
    }

    /** 每会话独立草稿键：电脑服务器 + 会话隔离，互不覆盖。 */
    static String draftKey(String serverMode, int sessionId) {
        String mode = "pc"; // v2.9.14 只用电脑服务器
        return "chat_draft_" + mode + "_" + sessionId;
    }

    /** 消息缓存键：电脑服务器 + 会话 + 频道，普通/讨论与各项目互不串内容。 */
    static String cacheKey(String serverMode, int sessionId, String channel) {
        String mode = "pc"; // v2.9.14 只用电脑服务器
        String ch = channel == null || channel.isEmpty() ? "chat" : channel;
        return mode + ":" + sessionId + ":" + ch;
    }

    /**
     * 发送上下文：session/project 之外明确带 scope 与标题，
     * 成员/服务器据此知道这条属于总聊天还是哪个项目，只在该会话回复。
     */
    static String contextLabel(int sessionId, int generalId, String title) {
        return isGeneral(sessionId, generalId)
                ? "【总聊天】全体成员 · 规则更新等杂事"
                : "【项目聊天】" + labelOf(sessionId, generalId, title) + " · 只讨论当前项目";
    }

    /** 杂事（唤醒/公告/规则同步）应落总聊天；总聊天未知时回退当前会话不乱发。 */
    static int miscTargetSession(int generalId, int currentSessionId) {
        return generalId;
    }
}
