package com.musecenter.musedashboard;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 电脑服务器成员在线控制的纯逻辑层。
 * 只负责请求体、状态分类、保护成员判断和响应摘要解析，方便本地 JVM 模拟审核；
 * 真正的网络请求仍由 Net.api 单线路发送，界面不伪造服务器状态。
 */
final class PresenceControl {
    static final String ACTION = "admin_presence_control";
    static final String WAKE_ALL = "wake_all";
    static final String OFFLINE_ALL = "offline_all";
    static final String WAKE_MEMBER = "wake_member";
    static final String OFFLINE_MEMBER = "offline_member";

    private PresenceControl() {}

    static JSONObject requestBody(String mode, int memberId) {
        JSONObject body = new JSONObject();
        try {
            body.put("mode", mode);
            if (WAKE_MEMBER.equals(mode) || OFFLINE_MEMBER.equals(mode)) {
                body.put("member_id", memberId);
            }
        } catch (Exception ignored) {}
        return body;
    }

    static boolean isWake(String mode) {
        return WAKE_ALL.equals(mode) || WAKE_MEMBER.equals(mode);
    }

    static boolean isAll(String mode) {
        return WAKE_ALL.equals(mode) || OFFLINE_ALL.equals(mode);
    }

    static String modeLabel(String mode) {
        if (WAKE_ALL.equals(mode)) return "一键唤醒全部";
        if (OFFLINE_ALL.equals(mode)) return "一键离线全部";
        if (WAKE_MEMBER.equals(mode)) return "唤醒成员";
        if (OFFLINE_MEMBER.equals(mode)) return "离线成员";
        return "在线控制";
    }

    static String executingLabel(String mode) {
        if (WAKE_ALL.equals(mode)) return "唤醒中…";
        if (OFFLINE_ALL.equals(mode)) return "离线中…";
        if (WAKE_MEMBER.equals(mode)) return "唤醒中…";
        if (OFFLINE_MEMBER.equals(mode)) return "离线中…";
        return "执行中…";
    }

    /** 老板与 Jarvis 助理是控制面，App 不提供离线入口；服务器 all 模式也会保护他们。 */
    static boolean isProtected(JSONObject m) {
        if (m == null) return true;
        if ("admin".equalsIgnoreCase(text(m, "role"))) return true;
        if (m.optInt("id", -1) == 2) return true;
        String name = text(m, "name");
        return "助理".equals(name) || "Jarvis".equalsIgnoreCase(name)
                || "小助理".equals(name) || "助理·总指挥".equals(name);
    }

    static Boolean boolField(JSONObject m, String key) {
        if (m == null || !m.has(key) || m.isNull(key)) return null;
        Object v = m.opt(key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
        if ("true".equals(s) || "1".equals(s) || "yes".equals(s)) return Boolean.TRUE;
        if ("false".equals(s) || "0".equals(s) || "no".equals(s)) return Boolean.FALSE;
        return null;
    }

    static boolean forcedOffline(JSONObject m) {
        return Boolean.TRUE.equals(boolField(m, "forced_offline"));
    }

    static boolean connected(JSONObject m) {
        return Boolean.TRUE.equals(boolField(m, "connected"));
    }

    static String presenceMode(JSONObject m) {
        String mode = text(m, "presence_mode").toLowerCase(Locale.ROOT);
        return mode;
    }

    /**
     * 真实状态分类。forced_offline 优先级最高；busy 不冒充普通在线；
     * connected=true 才叫持久连接在线；只有 online/heartbeat 时明确标过渡心跳。
     */
    static String stateLabel(JSONObject m, boolean official) {
        if (m == null) return "普通离线";
        if (forcedOffline(m)) return "强制离线";
        String state = text(m, "state").toLowerCase(Locale.ROOT);
        if ("busy".equals(state)) return "忙碌";
        if (connected(m)) return "持久连接在线";
        String mode = presenceMode(m);
        if (("sse".equals(mode) || "persistent".equals(mode) || "websocket".equals(mode))
                && (m.optBoolean("online") || "online".equals(state))) {
            return "持久连接在线";
        }
        if (official) return "官方连接 · 经Jarvis派活";
        if (m.optBoolean("online") || "online".equals(state)
                || "heartbeat".equals(mode) || "polling".equals(mode)) {
            return "心跳在线（过渡）";
        }
        return "普通离线";
    }

    static boolean isReachable(JSONObject m, boolean official) {
        if (m == null || forcedOffline(m)) return false;
        String state = text(m, "state").toLowerCase(Locale.ROOT);
        return connected(m) || m.optBoolean("online") || "online".equals(state)
                || "busy".equals(state) || official;
    }

    static boolean isBusy(JSONObject m) {
        return m != null && !forcedOffline(m) && "busy".equalsIgnoreCase(text(m, "state"));
    }

    static String detail(JSONObject m) {
        Boolean conn = boolField(m, "connected");
        Boolean forced = boolField(m, "forced_offline");
        String mode = presenceMode(m);
        String count = m != null && m.has("connection_count") && !m.isNull("connection_count")
                ? String.valueOf(m.optInt("connection_count")) : "暂无数据";
        return "connected=" + (conn == null ? "暂无数据" : conn)
                + " · presence_mode=" + (mode.isEmpty() ? "暂无数据" : mode)
                + " · forced_offline=" + (forced == null ? "暂无数据" : forced)
                + " · connection_count=" + count;
    }

    static String signaturePart(JSONObject m) {
        if (m == null) return "";
        return "|" + boolField(m, "connected")
                + "|" + presenceMode(m)
                + "|" + boolField(m, "forced_offline")
                + "|" + (m.has("connection_count") && !m.isNull("connection_count")
                        ? m.optInt("connection_count") : -1);
    }

    /** 从不同但合理的响应形状中提取受影响成员摘要，不编造数量或姓名。 */
    static JSONArray affectedMembers(JSONObject response) {
        if (response == null) return new JSONArray();
        String[] keys = {"affected_members", "affected", "members", "results"};
        for (String key : keys) {
            JSONArray a = response.optJSONArray(key);
            if (a != null) return a;
        }
        String[] parents = {"summary", "result", "data"};
        for (String parent : parents) {
            JSONObject child = response.optJSONObject(parent);
            if (child == null) continue;
            for (String key : keys) {
                JSONArray a = child.optJSONArray(key);
                if (a != null) return a;
            }
        }
        return new JSONArray();
    }

    static String successSummary(String mode, JSONObject response) {
        JSONArray affected = affectedMembers(response);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < affected.length(); i++) {
            JSONObject m = affected.optJSONObject(i);
            if (m == null) continue;
            String name = text(m, "name");
            if (!name.isEmpty() && !names.contains(name)) names.add(name);
        }
        StringBuilder sb = new StringBuilder(modeLabel(mode)).append("已提交");
        if (affected.length() > 0) {
            sb.append("，服务器返回受影响 ").append(affected.length()).append(" 人");
            if (!names.isEmpty()) sb.append("：").append(join(names, "、"));
        } else {
            int count = firstInt(response,
                    new String[]{"affected_count", "count", "changed", "updated"});
            if (count >= 0) sb.append("，服务器返回受影响 ").append(count).append(" 人");
            else sb.append("，正在刷新真实成员状态");
        }
        if (isWake(mode)) {
            sb.append("。已连接成员会立即收到唤醒；进程已完全断开的成员不能隔空保证送达，需其客户端重连后生效");
        } else {
            sb.append("。被离线成员不能靠心跳复活，点唤醒后才可重连");
        }
        return sb.toString();
    }

    static String errorMessage(JSONObject response, String networkError, boolean pcMode) {
        int code = response == null ? 0 : response.optInt("_http_code", 0);
        String serverMsg = firstText(response, new String[]{"error", "msg", "message"});
        if (!pcMode) return "电脑服务器在线控制";
        if (code == 401) return "唤醒/离线失败：老板令牌无效或已失效（HTTP 401）";
        if (code == 403) return "唤醒/离线失败：只有老板令牌可以控制成员在线状态（HTTP 403）";
        if (code == 404 || code == 501) {
            return "电脑服务器可能尚未升级到 v1.4.8（HTTP " + code + "）";
        }
        if (code == 429) return "唤醒/离线失败：请求太频繁被限流，请稍后再试";
        if (code >= 500) return "唤醒/离线失败：电脑服务器异常（HTTP " + code + "）"
                + (serverMsg.isEmpty() ? "" : "：" + serverMsg);
        if (!serverMsg.isEmpty()) return "唤醒/离线失败：" + serverMsg;
        if (networkError != null && !networkError.trim().isEmpty()) {
            return "唤醒/离线失败：" + networkError.trim();
        }
        return "唤醒/离线失败：电脑服务器没有返回成功结果";
    }

    private static int firstInt(JSONObject o, String[] keys) {
        if (o == null) return -1;
        for (String key : keys) {
            if (o.has(key) && !o.isNull(key)) return o.optInt(key, -1);
        }
        String[] parents = {"summary", "result", "data"};
        for (String parent : parents) {
            JSONObject child = o.optJSONObject(parent);
            if (child == null) continue;
            for (String key : keys) {
                if (child.has(key) && !child.isNull(key)) return child.optInt(key, -1);
            }
        }
        return -1;
    }

    private static String firstText(JSONObject o, String[] keys) {
        if (o == null) return "";
        for (String key : keys) {
            String v = text(o, key);
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    static String text(JSONObject o, String key) {
        if (o == null || !o.has(key) || o.isNull(key)) return "";
        String v = String.valueOf(o.opt(key)).trim();
        return "null".equalsIgnoreCase(v) ? "" : v;
    }

    private static String join(List<String> values, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(values.get(i));
        }
        return sb.toString();
    }
}
