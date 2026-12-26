package com.musecenter.musedashboard;

/**
 * 全员自由交流开关的纯逻辑层（手机端）。
 * 服务器是唯一真相：GET free_chat_status / POST free_chat_toggle（仅老板）
 * 返回 {ok, free_chat_enabled, updated_at, updated_by}。
 * 本类不依赖 Android / org.json，可在本地 JVM 直接跑两遍模拟审核；
 * 界面只按这里的状态渲染：没读到真实状态显示「未知」不猜开/关，
 * 切换中不乐观改显示，失败回滚到切换前状态并明示原因。
 */
final class FreeChat {
    static final String ACTION_STATUS = "free_chat_status";
    static final String ACTION_TOGGLE = "free_chat_toggle";

    /** 开启绿色（与讨论区「批准」绿一致）、关闭紫调 STATE_OFF、未知紫调 STATE_UNKNOWN（不用中性灰）。 */
    static final int COLOR_ON = UiTokens.SUCCESS;
    static final int COLOR_OFF = UiTokens.STATE_OFF;
    static final int COLOR_UNKNOWN = UiTokens.STATE_UNKNOWN;

    boolean known = false;       // 是否已从服务器读到真实状态
    boolean enabled = false;     // 服务器最近一次确认的开/关（known=false 时无意义）
    boolean busy = false;        // 切换请求在途，防重复点按
    boolean stale = false;       // 已知状态但最近一次同步失败，显示带 ⚠ 不冒充最新
    Boolean pendingTarget = null;
    String updatedAt = "";
    String updatedBy = "";
    String lastError = "";
    long lastSyncAt = 0;

    /** 采用服务器返回的真实状态；ok=false 或缺 free_chat_enabled 一律不采用、不猜。 */
    boolean applyServer(boolean ok, Boolean serverEnabled,
                        String at, String by, long nowMs) {
        if (!ok || serverEnabled == null) return false;
        known = true;
        enabled = serverEnabled.booleanValue();
        stale = false;
        lastError = "";
        updatedAt = trim(at);
        updatedBy = trim(by);
        lastSyncAt = nowMs;
        return true;
    }

    /** 状态读取失败：保留上次真实状态但标 stale；从没读到就仍是未知。 */
    void markStale(String error) {
        if (known) stale = true;
        lastError = trim(error);
    }

    /** 换令牌/重置：旧状态全部作废，回到未知，等新令牌重新读服务器。 */
    void reset() {
        known = false;
        enabled = false;
        busy = false;
        stale = false;
        pendingTarget = null;
        updatedAt = "";
        updatedBy = "";
        lastError = "";
        lastSyncAt = 0;
    }

    /**
     * 点按切换前的拦截原因，空串表示可以切换。
     * 未知不盲切（不知道目标是开还是关）、忙碌防重复、
     * 确认弹窗期间服务器已被别人改到目标状态则不再反向误切。
     */
    String toggleBlockReason(boolean target) {
        if (busy) return "全员自由交流正在切换中，请稍等服务器返回";
        if (!known) return "还没读到服务器全员自由交流状态，正在读取，读到真实状态后再切换";
        if (enabled == target) return "服务器全员自由交流已经是" + (target ? "开" : "关")
                + "，无需切换，已按服务器状态显示";
        return "";
    }

    /** 开始切换：只记目标、不改 enabled 显示，服务器确认前不假显示新状态。 */
    Boolean beginToggle(boolean target) {
        if (!toggleBlockReason(target).isEmpty()) return null;
        busy = true;
        pendingTarget = Boolean.valueOf(target);
        return pendingTarget;
    }

    /**
     * 切换成功：以服务器回包的 free_chat_enabled 为准（可能与目标不同）。
     * 回包缺字段则不采用、保留切换前显示并标 stale，返回 false 让界面明示。
     */
    boolean finishToggleSuccess(Boolean serverEnabled, String at, String by, long nowMs) {
        busy = false;
        pendingTarget = null;
        if (serverEnabled == null) {
            if (known) stale = true;
            lastError = "服务器没返回全员自由交流状态";
            return false;
        }
        return applyServer(true, serverEnabled, at, by, nowMs);
    }

    /** 切换失败：enabled 不动即回滚显示到切换前状态，并标 stale 待重新同步。 */
    void finishToggleFailure(String error) {
        busy = false;
        pendingTarget = null;
        if (known) stale = true;
        lastError = trim(error);
    }

    String label() {
        if (busy) return "自由交流：切换中…";
        if (!known) return "自由交流：未知";
        return "自由交流：" + (enabled ? "开" : "关") + (stale ? " ⚠" : "");
    }

    int bgColor() {
        if (!known) return COLOR_UNKNOWN;
        return enabled ? COLOR_ON : COLOR_OFF;
    }

    /** 渲染签名：签名不变界面不重绘，轮询同步不闪不跳屏。 */
    String signature() {
        return label() + "|" + bgColor() + "|" + busy + "|" + known
                + "|" + enabled + "|" + stale;
    }

    /** 二次确认弹窗附带的上次变更信息，服务器没给就不编。 */
    String detailLine() {
        if (!known) return "";
        StringBuilder sb = new StringBuilder("服务器当前：")
                .append(enabled ? "开" : "关");
        if (!updatedBy.isEmpty()) sb.append(" · 由 ").append(updatedBy).append(" 更新");
        if (!updatedAt.isEmpty()) sb.append(" · ").append(updatedAt);
        if (stale) sb.append("（最近一次同步失败，可能不是最新）");
        return sb.toString();
    }

    static String confirmTitle(boolean target) {
        return target ? "开启全员自由交流？" : "关闭全员自由交流？";
    }

    static String confirmMessage(boolean target, String detail) {
        String body = target
                ? "开启后成员可自由交流：全体成员可以互相回复、讨论，直到你关闭为止。"
                : "关闭后立即停止全员自由交流，成员不再自由互聊。";
        String d = trim(detail);
        return d.isEmpty() ? body : body + "\n" + d;
    }

    static String confirmPositive(boolean target) {
        return target ? "开启" : "关闭";
    }

    /** 成功提示按服务器实际状态说，不按点击目标冒充。 */
    static String successToast(boolean actualEnabled, boolean targetEnabled) {
        if (actualEnabled != targetEnabled) {
            return "服务器当前全员自由交流：" + (actualEnabled ? "开" : "关")
                    + "（与点击目标不同，已按服务器真实状态显示）";
        }
        return actualEnabled
                ? "全员自由交流已开启，成员可自由交流"
                : "全员自由交流已关闭，已立即停止";
    }

    /** 切换失败明示：先说清已回滚保持原状态，再给具体原因。 */
    static String errorMessage(int httpCode, String serverMsg,
                               String networkError, boolean wasEnabled) {
        String head = "切换失败，已保持原状态（全员自由交流："
                + (wasEnabled ? "开" : "关") + "）：";
        return head + reason(httpCode, serverMsg, networkError, true);
    }

    /** 状态读取失败明示：未知就说未知，已知就说显示的是上次状态。 */
    static String statusErrorMessage(int httpCode, String serverMsg,
                                     String networkError, boolean wasKnown) {
        String tail = wasKnown ? "，按钮显示的是上次读到的状态（带 ⚠）"
                : "，按钮显示未知，不猜开/关";
        return "全员自由交流状态读取失败："
                + reason(httpCode, serverMsg, networkError, false) + tail;
    }

    private static String reason(int httpCode, String serverMsg,
                                 String networkError, boolean toggle) {
        String msg = trim(serverMsg);
        if (httpCode == 401) return "老板令牌无效或已失效（HTTP 401）";
        if (httpCode == 403) return toggle
                ? "只有老板可以切换全员自由交流（HTTP 403）"
                : "服务器拒绝读取（HTTP 403）";
        if (httpCode == 404 || httpCode == 501) {
            return "电脑服务器可能尚未上线全员自由交流接口（HTTP " + httpCode + "）";
        }
        if (httpCode == 429) return "请求太频繁被限流，请稍后再试";
        if (httpCode >= 500) return "电脑服务器异常（HTTP " + httpCode + "）"
                + (msg.isEmpty() ? "" : "：" + msg);
        if (!msg.isEmpty()) return msg;
        String net = trim(networkError);
        if (!net.isEmpty()) return net;
        return "服务器没有返回成功结果";
    }

    private static String trim(String s) {
        if (s == null) return "";
        String t = s.trim();
        return "null".equalsIgnoreCase(t) ? "" : t;
    }
}
