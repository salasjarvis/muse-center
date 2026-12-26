package com.musecenter.musedashboard;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 浏览流畅度纯逻辑（无 Android 依赖，可 JVM 单测）v2.9.23：
 * 轮询按页面分频+错峰、重活节流、长列表限窗、签名哈希、列表增量对齐。
 * 原则：当前页要实时（聊天 1 秒、状态 2 秒），隐藏页不渲染、不抢主线程；
 * 数据照常同步，角标/未读口径不变，进页时一次性补渲染。
 */
public final class PerfLogic {
    private PerfLogic() {}

    /** 聊天默认只渲染最近 N 条气泡，点「显示更早」再扩窗（ScrollView 无虚拟化）。 */
    public static final int CHAT_WINDOW = 120;
    /** 汇报默认只渲染前 N 张卡，点「显示更多」再扩窗。 */
    public static final int REPORT_WINDOW = 60;
    /** 文件页默认只渲染最近 N 张文件卡。 */
    public static final int FILE_WINDOW = 40;
    /** 汇报全量组装最小间隔：手动刷新可强制，自动轮询不每 2 秒全量重组。 */
    public static final long REPORT_FETCH_MIN_MS = 8000L;
    /** 结构化批准/队列最小间隔（原 5 秒，汇报页浏览时降频）。 */
    public static final long STRUCTURED_MIN_MS = 10000L;
    /** 老板状态条重算最小间隔（合并突发回调）。 */
    public static final long BOSS_STATUS_MIN_MS = 2000L;
    /** 连接状态文字刷新最小间隔（避免每轮 setText 触发布局）。 */
    public static final long CONNECTION_TEXT_MIN_MS = 5000L;

    // ---------- 轮询调度：tick 每秒 +1，按页面分频且错峰，避免同一秒多路回调挤主线程 ----------

    /** 聊天/讨论页 1 秒实时；其他页 3 秒同步未读/通知，浏览不被消息合并打断。 */
    public static boolean messagesDue(String section, int tick) {
        if ("chat".equals(section) || "discuss".equals(section)) return true;
        return tick % 3 == 0;
    }

    /** 成员状态 2 秒（老板定的状态刷新节奏不变）。 */
    public static boolean membersDue(int tick) { return tick % 5 == 0; }

    /** 会话列表：会话页 2 秒，其他页 4 秒（分类条/未读提醒足够）。 */
    public static boolean sessionsDue(String section, int tick) {
        if ("chatSessions".equals(section) || "taskSessions".equals(section))
            return tick % 2 == 1;
        return tick % 8 == 1;
    }

    /** 拆分：相关页 4 秒，其他页 8 秒（状态通知最多晚几秒）。 */
    public static boolean splitsDue(String section, int tick) {
        if ("split".equals(section) || "projectTasks".equals(section)
                || "report".equals(section) || "command".equals(section))
            return tick % 4 == 2;
        return tick % 8 == 2;
    }

    /** 总览只喂中心卡与聊天状态条：相关页 4 秒，其他页不拉。 */
    public static boolean overviewDue(String section, int tick) {
        if (!"center".equals(section) && !"chat".equals(section)
                && !"discuss".equals(section) && !"report".equals(section))
            return false;
        return tick % 8 == 3;
    }

    /** 自由交流开关只在聊天头：聊天页 4 秒，其他页 8 秒保状态不陈旧。 */
    public static boolean freeChatDue(String section, int tick) {
        if ("chat".equals(section) || "discuss".equals(section))
            return tick % 15 == 0;
        return tick % 30 == 0;
    }

    /** 共享区只在共享区页 3 秒轮询（错峰 tick%3==1），离页立刻停，不后台耗流量。 */
    public static boolean sharedDue(String section, int tick) {
        return "shared".equals(section) && tick % 3 == 1;
    }

    /** 汇报全量拉取节流：强制（手动刷新）直通，自动至少间隔 REPORT_FETCH_MIN_MS。 */
    public static boolean shouldFetchReports(long now, long lastFetchAt, boolean force) {
        if (force) return true;
        if (lastFetchAt <= 0) return true;
        return now - lastFetchAt >= REPORT_FETCH_MIN_MS;
    }

    /** 叠话轮询：有格在流式回复 250ms 跟手，空闲 1 秒查历史/迟到终态。 */
    public static int quadPollMs(boolean anyActive) { return anyActive ? 250 : 1000; }

    // ---------- 隐藏页延迟渲染 ----------

    /** 当前 section 是否在该列表的可见页集合内；不在则只标脏、进页补渲染。 */
    public static boolean shouldRenderNow(String section, String... visibleSections) {
        if (section == null || visibleSections == null) return false;
        for (String v : visibleSections) if (section.equals(v)) return true;
        return false;
    }

    /** 老板状态条只在聊天/讨论头可见，且重算节流合并。 */
    public static boolean bossStatusDue(String section, long now, long lastAt) {
        if (!"chat".equals(section) && !"discuss".equals(section)) return false;
        return lastAt <= 0 || now - lastAt >= BOSS_STATUS_MIN_MS;
    }

    /** 连接文字：状态翻转立刻刷，同状态只每 5 秒更新同步时间。 */
    public static boolean connectionTextDue(long now, long lastShownAt, boolean stateChanged) {
        if (stateChanged || lastShownAt <= 0) return true;
        return now - lastShownAt >= CONNECTION_TEXT_MIN_MS;
    }

    // ---------- 长列表限窗 ----------

    /** 最近 window 条的起始下标（聊天/文件：最新在最下面）。 */
    public static int windowStart(int total, int window) {
        if (total <= 0) return 0;
        if (window <= 0) return total;
        return Math.max(0, total - window);
    }

    /** 前 window 条的结束下标（汇报：待拍板/最新在最上面）。 */
    public static int windowEnd(int total, int window) {
        if (total <= 0 || window <= 0) return 0;
        return Math.min(total, window);
    }

    // ---------- 签名哈希：不拼大字符串、不序列化 JSON ----------

    public static int mix(int h, String s) {
        return h * 31 + (s == null ? 0 : s.hashCode());
    }

    public static int mix(int h, long v) {
        return h * 31 + (int) (v ^ (v >>> 32));
    }

    public static int mix(int h, int v) { return h * 31 + v; }

    public static int mix(int h, boolean v) { return h * 31 + (v ? 1 : 0); }

    /** 底部导航格签名：选中/角标/深浅/文案任一变化才重绘该格。 */
    public static int navSig(boolean selected, int badge, boolean dark, String label) {
        int h = 17;
        h = mix(h, selected);
        h = mix(h, badge);
        h = mix(h, dark);
        h = mix(h, label);
        return h;
    }

    // ---------- 列表增量对齐（与 CenterActivity.reconcileList 同算法） ----------

    /**
     * 先移除不在 desired 里的旧项，再按序插入缺项/移动错位项。
     * 中间删一条、顶部插一条都只动那一条，不像旧算法把后面全部 remove+add。
     * 返回对齐后的列表；ops[0]（可空）回填增/删/移总次数。
     */
    public static <T> List<T> reconcileSim(List<T> current, List<T> desired, int[] ops) {
        List<T> box = new ArrayList<>(current);
        Set<T> want = new HashSet<>(desired);
        int n = 0;
        for (int i = box.size() - 1; i >= 0; i--) {
            if (!want.contains(box.get(i))) { box.remove(i); n++; }
        }
        for (int i = 0; i < desired.size(); i++) {
            T v = desired.get(i);
            if (i < box.size() && box.get(i) == v) continue;
            int at = box.indexOf(v);
            if (at >= 0) box.remove(at);
            box.add(Math.min(i, box.size()), v);
            n++;
        }
        if (ops != null && ops.length > 0) ops[0] = n;
        return box;
    }
}
