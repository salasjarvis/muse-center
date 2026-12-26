package com.musecenter.musedashboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 聊天消息增量同步纯逻辑（v2.9.8）：
 * 按消息 ID 去重、按（时间 + ID）稳定排序、合并只产出新快照不改旧快照，
 * 中间态/失败时界面继续显示上一份稳定快照，不闪、不丢、不重复、不跳序。
 */
final class MessageSync {
    private MessageSync() {}

    /** 一条消息的同步投影（id + 服务器时间）。 */
    static final class Ref {
        final long id;
        final String time;
        Ref(long id, String time) {
            this.id = id;
            this.time = time == null ? "" : time.trim();
        }
    }

    static final class MergeResult {
        final List<Ref> ordered = new ArrayList<>();   // 合并后的稳定顺序
        final List<Long> addedIds = new ArrayList<>(); // 本批真正新增的 id
        int duplicates = 0;                            // 本批重复 id 数
        long maxId = 0;                                // 下次 after_id 水位
    }

    /** 时间规范化：统一分隔符后按字符串比较（yyyy-MM-dd HH:mm:ss 口径）。 */
    static String normalizeTime(String time) {
        if (time == null) return "";
        return time.trim().replace('T', ' ').replace('/', '-');
    }

    /** 稳定排序键：先服务器时间，同一秒内按消息 ID；时间缺失时只按 ID。 */
    static int compare(String timeA, long idA, String timeB, long idB) {
        String a = normalizeTime(timeA), b = normalizeTime(timeB);
        if (!a.isEmpty() && !b.isEmpty()) {
            int c = a.compareTo(b);
            if (c != 0) return c;
        }
        return Long.compare(idA, idB);
    }

    static int compare(Ref a, Ref b) {
        return compare(a.time, a.id, b.time, b.id);
    }

    /**
     * 增量合并：existing 为当前稳定快照，incoming 为服务器本批（可乱序、可重复、
     * 可含比水位更小的迟到消息）。返回新快照，existing 列表本身不被修改；
     * 重复 id 只保留一份（时间以新批为准，服务器校正时间后顺序随之稳定）。
     */
    static MergeResult merge(List<Ref> existing, List<Ref> incoming) {
        MergeResult r = new MergeResult();
        Map<Long, Ref> byId = new LinkedHashMap<>();
        if (existing != null) {
            for (Ref m : existing) {
                if (m == null || m.id <= 0) continue;
                byId.put(m.id, m);
            }
        }
        if (incoming != null) {
            // 本批先按时间+ID 排序再合并，乱序到达不影响最终顺序与新增判定
            List<Ref> sorted = new ArrayList<>(incoming);
            Collections.sort(sorted, MessageSync::compare);
            for (Ref m : sorted) {
                if (m == null || m.id <= 0) continue;
                if (byId.containsKey(m.id)) {
                    r.duplicates++;
                    Ref old = byId.get(m.id);
                    // 服务器时间校正时更新排序键；无时间不覆盖已有时间
                    if (!normalizeTime(m.time).isEmpty()
                            && !normalizeTime(m.time).equals(normalizeTime(old.time))) {
                        byId.put(m.id, m);
                    }
                } else {
                    byId.put(m.id, m);
                    r.addedIds.add(m.id);
                }
            }
        }
        r.ordered.addAll(byId.values());
        Collections.sort(r.ordered, MessageSync::compare);
        for (Ref m : r.ordered) r.maxId = Math.max(r.maxId, m.id);
        return r;
    }

    /** 快照签名：顺序或成员变化才需要重排界面，纯重复批次签名不变不刷新。 */
    static String signature(List<Ref> ordered) {
        StringBuilder sb = new StringBuilder();
        if (ordered != null) {
            for (Ref m : ordered) {
                if (m == null) continue;
                sb.append(m.id).append('@').append(normalizeTime(m.time)).append(';');
            }
        }
        return sb.toString();
    }
}
