package com.musecenter.musedashboard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Muse 大厦动态状态图纯逻辑：固定楼层/工位与成员真实状态分类。
 * 界面只按这里的结果画灯光、人物动作和名牌，不在 Canvas 里猜状态。
 */
final class BuildingStatus {
    private BuildingStatus() {}

    static final int UNKNOWN = 0;
    static final int ONLINE = 1;
    static final int BUSY = 2;
    static final int OFFICIAL = 3;
    static final int OFFLINE = 4;
    static final int FORCED = 5;

    static final class Seat {
        final String key;
        final String name;
        final String role;
        final int floor;      // 0 管理层 1 项目层 2 技术组 3 测试组
        final int slot;       // 本层工位序号
        final int slots;      // 本层工位总数（决定横向位置）
        final int color;      // 人物衣服/名牌主题色
        Seat(String key, String name, String role, int floor, int slot, int slots, int color) {
            this.key = key; this.name = name; this.role = role;
            this.floor = floor; this.slot = slot; this.slots = slots; this.color = color;
        }
    }

    static final String[] FLOOR_TITLES = {"管理层", "项目层", "技术组", "测试组", "总群大厅"};
    static final String[] FLOOR_SUBS = {"老板 · 助理总负责", "凤雏监督全程", "卧龙带队执行", "潘凤带队验证", "服务器 · 总聊天"};

    /** 固定 9 个工位：与分组分工一致，技术/测试互不串层。 */
    static List<Seat> seats() {
        return new ArrayList<>(Arrays.asList(
            new Seat("boss", "老板", "老板", 0, 0, 2, 0xFFFFC24B),
            new Seat("assistant", "助理", "助理·总负责", 0, 1, 2, 0xFF8B7CFF),
            new Seat("fengchu", "凤雏", "项目经理·监督", 1, 0, 1, 0xFFFF7BAC),
            new Seat("wolong", "卧龙", "组长·技术部长", 2, 0, 4, 0xFF2DD4BF),
            new Seat("yanliang", "颜良", "技术组员", 2, 1, 4, 0xFF38BDF8),
            new Seat("wenchou", "文丑", "技术组员", 2, 2, 4, 0xFF60A5FA),
            new Seat("zilong", "子龙", "技术组员", 2, 3, 4, 0xFF34D399),
            new Seat("panfeng", "潘凤", "组长·测试验证", 3, 0, 2, 0xFFFF9F43),
            new Seat("machao", "马超", "测试验证", 3, 1, 2, 0xFFF472B6)
        ));
    }

    /**
     * 成员 -> 工位。老板按 role=admin，助理按名字/职责，其余按固定名字；
     * 对不上返回 null（额外成员不硬塞进某一组，避免串组误导）。
     */
    static String seatKey(String name, String role, String duty) {
        String n = name == null ? "" : name.trim();
        String r = role == null ? "" : role.trim();
        String d = duty == null ? "" : duty;
        if ("admin".equalsIgnoreCase(r) || "老板".equals(n)) return "boss";
        if ("助理".equals(n) || "Jarvis".equalsIgnoreCase(n) || "小助理".equals(n)
                || d.contains("助理·总负责") || d.contains("总经理助理")) return "assistant";
        switch (n) {
            case "凤雏": return "fengchu";
            case "卧龙": return "wolong";
            case "颜良": return "yanliang";
            case "文丑": return "wenchou";
            case "子龙": return "zilong";
            case "潘凤": return "panfeng";
            case "马超": return "machao";
            default: return null;
        }
    }

    /**
     * 真实状态分类：强制离线最高，忙碌不冒充普通在线；
     * 官方转发单独一档（青色链路），无数据是 UNKNOWN 不猜在线。
     */
    static int classify(boolean hasData, boolean forcedOffline, boolean busy,
                        boolean reachable, boolean official) {
        if (!hasData) return UNKNOWN;
        if (forcedOffline) return FORCED;
        if (busy) return BUSY;
        if (reachable && official) return OFFICIAL;
        if (reachable) return ONLINE;
        return OFFLINE;
    }

    /** 名牌短状态：两字封顶，4 人层名牌也不互相遮挡。 */
    static String statusShort(int status) {
        switch (status) {
            case BUSY: return "忙碌";
            case ONLINE: return "在线";
            case OFFICIAL: return "官方";
            case FORCED: return "强离";
            case OFFLINE: return "离线";
            default: return "等待";
        }
    }

    /** 工位中心横向比例（占楼体正面宽），与界面 seatX 同源。 */
    static float centerFrac(Seat s) {
        if (s.floor == 1) return 0.27f;
        if (s.slots == 2) return s.slot == 0 ? 0.28f : 0.72f;
        if (s.slots == 4) return 0.135f + s.slot * 0.243f;
        return 0.5f;
    }

    /** 名牌最大宽比例：严格小于相邻工位间距，保证名字不遮挡。 */
    static float pillMaxFrac(Seat s) {
        if (s.slots == 4) return 0.22f;
        if (s.slots == 2) return 0.36f;
        return 0.40f;
    }

    static boolean onDuty(int status) {
        return status == ONLINE || status == BUSY || status == OFFICIAL;
    }

    static String statusText(int status) {
        switch (status) {
            case BUSY: return "忙碌中";
            case ONLINE: return "在线";
            case OFFICIAL: return "官方连接";
            case FORCED: return "强制离线";
            case OFFLINE: return "离线";
            default: return "等待连接";
        }
    }

    /** 顶部汇总：X 个工位在岗 · 忙碌 Y · 离线 Z（无数据时明说等待）。 */
    static String summary(int[] statuses) {
        if (statuses == null || statuses.length == 0) return "等待成员状态…";
        int duty = 0, busy = 0, off = 0, unknown = 0;
        for (int s : statuses) {
            if (onDuty(s)) duty++;
            if (s == BUSY) busy++;
            if (s == OFFLINE || s == FORCED) off++;
            if (s == UNKNOWN) unknown++;
        }
        if (unknown == statuses.length) return "等待成员状态…";
        StringBuilder b = new StringBuilder();
        b.append(duty).append(" 个工位在岗");
        if (busy > 0) b.append(" · 忙碌 ").append(busy);
        if (off > 0) b.append(" · 离线 ").append(off);
        if (unknown > 0) b.append(" · 待确认 ").append(unknown);
        return b.toString();
    }

    /** 某层灯光档位：2=有人忙碌(暖光) 1=有人在岗 0=全离线/无数据(暗)。 */
    static int floorGlow(int floor, int[] seatStatuses, List<Seat> seats) {
        int glow = 0;
        if (seats == null || seatStatuses == null) return 0;
        for (int i = 0; i < seats.size() && i < seatStatuses.length; i++) {
            if (seats.get(i).floor != floor) continue;
            if (seatStatuses[i] == BUSY) return 2;
            if (onDuty(seatStatuses[i])) glow = 1;
        }
        return glow;
    }
}
