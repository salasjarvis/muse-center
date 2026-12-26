package com.musecenter.musedashboard;

/**
 * 成员显示规则：只隐藏未验证且从未连接过的占位账号。
 * 老板、助理和五名真实成员即使离线或令牌刚重置，也始终显示。
 */
final class MemberVisibility {
    private MemberVisibility() {}

    static boolean isKnownRealMember(int id, String role, String name) {
        if ("admin".equalsIgnoreCase(clean(role))) return true;
        if (id == 1 || id == 2 || id == 3 || id == 4 || id == 5 || id == 6 || id == 8) {
            return true;
        }
        String n = clean(name);
        return "老板".equals(n) || "助理".equals(n) || "Jarvis".equalsIgnoreCase(n)
                || "小助理".equals(n) || "助理·总指挥".equals(n)
                || "卧龙".equals(n) || "凤雏".equals(n) || "颜良".equals(n)
                || "文丑".equals(n) || "潘凤".equals(n);
    }

    static boolean hasConnectionEvidence(boolean verified, String lastSeen, boolean connected,
                                         int connectionCount, String lastConnectedAt,
                                         String lastAckAt, boolean online, String state,
                                         boolean forcedOffline, String agentVersion) {
        if (verified || connected || connectionCount > 0 || online || forcedOffline) return true;
        if (!clean(lastSeen).isEmpty() || !clean(lastConnectedAt).isEmpty()
                || !clean(lastAckAt).isEmpty() || !clean(agentVersion).isEmpty()) return true;
        String s = clean(state).toLowerCase(java.util.Locale.ROOT);
        return "online".equals(s) || "busy".equals(s);
    }

    static boolean isPlaceholder(int id, String role, String name, boolean verified,
                                 String lastSeen, boolean connected, int connectionCount,
                                 String lastConnectedAt, String lastAckAt, boolean online,
                                 String state, boolean forcedOffline, String agentVersion,
                                 boolean locallyKnown) {
        if (id <= 0) return true;
        if (isKnownRealMember(id, role, name)) return false;
        if (locallyKnown) return false;
        return !hasConnectionEvidence(verified, lastSeen, connected, connectionCount,
                lastConnectedAt, lastAckAt, online, state, forcedOffline, agentVersion);
    }

    static boolean isVisible(int id, String role, String name, boolean verified,
                             String lastSeen, boolean connected, int connectionCount,
                             String lastConnectedAt, String lastAckAt, boolean online,
                             String state, boolean forcedOffline, String agentVersion,
                             boolean locallyKnown) {
        return !isPlaceholder(id, role, name, verified, lastSeen, connected, connectionCount,
                lastConnectedAt, lastAckAt, online, state, forcedOffline, agentVersion,
                locallyKnown);
    }

    /** 在线计数只算五名外部真实成员及已验证/本地明确新增的外部成员。 */
    static boolean countedExternalMember(int id, String role, String name, boolean verified,
                                         String lastSeen, boolean connected, int connectionCount,
                                         String lastConnectedAt, String lastAckAt, boolean online,
                                         String state, boolean forcedOffline, String agentVersion,
                                         boolean locallyKnown) {
        if (!isVisible(id, role, name, verified, lastSeen, connected, connectionCount,
                lastConnectedAt, lastAckAt, online, state, forcedOffline, agentVersion,
                locallyKnown)) return false;
        if ("admin".equalsIgnoreCase(clean(role)) || id == 1 || id == 2) return false;
        String n = clean(name);
        if ("老板".equals(n) || "助理".equals(n) || "Jarvis".equalsIgnoreCase(n)
                || "小助理".equals(n) || "助理·总指挥".equals(n)) return false;
        return isKnownRealMember(id, role, name) || verified || locallyKnown
                || hasConnectionEvidence(verified, lastSeen, connected, connectionCount,
                        lastConnectedAt, lastAckAt, online, state, forcedOffline, agentVersion);
    }

    static String hiddenSummary(int count) {
        return count <= 0 ? "" : "已隐藏 " + count + " 个未验证占位账号";
    }

    /** 360dp 窄屏成员卡内容宽度估算：页面边距与卡片内边距扣除后仍为正。 */
    static int memberCardContentWidthDp(int screenWidthDp) {
        return Math.max(0, screenWidthDp - 32 - 20);
    }

    private static String clean(String value) {
        if (value == null) return "";
        String text = value.trim();
        return "null".equalsIgnoreCase(text) ? "" : text;
    }
}
