package com.musecenter.musedashboard;

import java.util.Locale;

/**
 * 聚合同步纯逻辑（v2.9.33，无 Android 依赖可 JVM 单测）：
 * 服务器暂无聚合 sync 接口时，手机端先做三件安全兜底——
 * 1) ETag 条件请求：只对只读 GET 带 If-None-Match，304 复用本机缓存体；
 *    服务器不支持 ETag 时忽略该头回 200，行为与旧版一致，不冒充已聚合。
 * 2) 相同 GET 在途聚合：同一接口同一时刻只发一份请求，回调分发给各等待者。
 * 3) 局域网直连探测：只接受用户手填的私有网段地址、只探 /health、
 *    绝不带令牌、绝不自动切换主线路（探通也只报告，切换须另行拍板）。
 */
final class SyncLogic {
    private SyncLogic() {}

    /** ETag 缓存上限：条目数与单条字节数，防大响应常驻内存。 */
    static final int ETAG_MAX_ENTRIES = 32;
    static final int ETAG_MAX_BODY_BYTES = 2 * 1024 * 1024;

    /** 只有只读 GET 接口请求才可条件请求/聚合；写请求一律不缓存不合并。 */
    static boolean cacheableGet(String method, boolean expectJson, String pcPath) {
        if (!"GET".equals(method) || !expectJson || pcPath == null) return false;
        return pcPath.startsWith("/taskgroup/api.php?action=")
                || pcPath.startsWith("/health")
                || pcPath.startsWith("/api/server_status");
    }

    /** ETag 必须非空且像样（带引号或 W/ 弱校验）才存/才发，垃圾值不进缓存。 */
    static boolean etagUsable(String etag) {
        if (etag == null) return false;
        String e = etag.trim();
        if (e.length() < 3 || e.length() > 256) return false;
        if (e.contains("\n") || e.contains("\r")) return false;
        return e.startsWith("\"") || e.startsWith("W/\"") || e.startsWith("W/");
    }

    static boolean shouldStoreEtag(String method, boolean expectJson, String pcPath,
                                   int httpCode, String etag, int bodyBytes) {
        return cacheableGet(method, expectJson, pcPath)
                && httpCode >= 200 && httpCode < 300
                && etagUsable(etag)
                && bodyBytes > 0 && bodyBytes <= ETAG_MAX_BODY_BYTES;
    }

    /** 304 且本机有缓存体才复用；无缓存的 304 按失败处理，不编造数据。 */
    static boolean reuseOnNotModified(int httpCode, boolean hasCachedBody) {
        return httpCode == 304 && hasCachedBody;
    }

    /**
     * 聚合/缓存键：接口路径 + 令牌指纹（调用方传哈希，绝不传令牌原文进键/日志）。
     * 不同令牌不共享缓存与在途请求，避免串账号数据。
     */
    static String syncKey(String pcPath, String tokenFingerprint) {
        String p = pcPath == null ? "" : pcPath.trim();
        String f = tokenFingerprint == null ? "" : tokenFingerprint.trim();
        return p + "\n" + f;
    }

    static boolean coalesceable(String method, boolean expectJson, String pcPath) {
        return cacheableGet(method, expectJson, pcPath);
    }

    // ---------- 局域网地址校验 ----------
    /** 私有 IPv4：10/8、172.16/12、192.168/16。公网/回环/链路本地一律不算局域网直连。 */
    static boolean isPrivateIpv4(String host) {
        if (host == null) return false;
        String[] parts = host.trim().split("\\.");
        if (parts.length != 4) return false;
        int[] n = new int[4];
        for (int i = 0; i < 4; i++) {
            if (parts[i].isEmpty() || parts[i].length() > 3) return false;
            for (int j = 0; j < parts[i].length(); j++)
                if (!Character.isDigit(parts[i].charAt(j))) return false;
            try { n[i] = Integer.parseInt(parts[i]); } catch (Exception e) { return false; }
            if (n[i] < 0 || n[i] > 255) return false;
            // 前导零写法（如 010.0.0.1）部分解析器按八进制读，拒绝防歧义绕过
            if (parts[i].length() > 1 && parts[i].charAt(0) == '0') return false;
        }
        if (n[0] == 10) return true;
        if (n[0] == 172 && n[1] >= 16 && n[1] <= 31) return true;
        return n[0] == 192 && n[1] == 168;
    }

    static final class LanTarget {
        final String scheme, host; final int port;
        LanTarget(String scheme, String host, int port) {
            this.scheme = scheme; this.host = host; this.port = port;
        }
        String base() { return scheme + "://" + host + ":" + port; }
    }

    /**
     * 解析用户手填局域网地址：可填 192.168.1.10、192.168.1.10:18767、
     * http(s)://192.168.1.10:18767。只认私有 IPv4；带账号密码、路径、
     * 公网地址、域名一律拒绝（防把探测变成任意地址扫描/令牌外送）。
     * 缺省端口 18767（电脑服务器端口），缺省协议 http（仅探 health 不带令牌）。
     */
    static LanTarget parseLanTarget(String input) {
        if (input == null) return null;
        String s = input.trim();
        if (s.isEmpty() || s.length() > 128) return null;
        String scheme = "http";
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")) { scheme = "http"; s = s.substring(7); }
        else if (lower.startsWith("https://")) { scheme = "https"; s = s.substring(8); }
        else if (s.contains("://")) return null;
        if (s.contains("@") || s.contains("/") || s.contains("?")
                || s.contains("#") || s.contains(" ") || s.contains("\\")) return null;
        String host = s;
        int port = 18767;
        int colon = s.lastIndexOf(':');
        if (colon >= 0) {
            host = s.substring(0, colon);
            String p = s.substring(colon + 1);
            if (p.isEmpty() || p.length() > 5) return null;
            try { port = Integer.parseInt(p); } catch (Exception e) { return null; }
            if (port < 1 || port > 65535) return null;
        }
        if (!isPrivateIpv4(host)) return null;
        return new LanTarget(scheme, host, port);
    }

    /** 探测结果文案：探通只报告、不自动切换主线路、不带令牌。 */
    static String lanProbeLabel(LanTarget t, boolean reachable, long latencyMs) {
        if (t == null) return "局域网地址不合法：只接受私有网段 IP（如 192.168.1.10:18767）";
        if (reachable) return "✅ 局域网可达 " + t.base() + "（" + latencyMs
                + "ms，未带令牌探 health；主线路未切换）";
        return "⚠ 局域网不可达 " + t.base()
                + "（请确认手机与电脑同一 Wi-Fi、电脑服务器已启动；主线路未切换）";
    }
}
