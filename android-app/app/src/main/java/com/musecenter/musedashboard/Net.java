package com.musecenter.musedashboard;

import android.os.Handler;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;
import javax.net.ssl.*;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.util.regex.*;

/**
 * 网络层 v2.9.14：只用电脑服务器单线路（系统/代理与直连自动切换），
 * 已去掉 Cloudflare 线路：旧 Cloudflare / yzz 任务群地址自动归一化到电脑服务器，
 * 写请求只试一条已选连接方式，避免回包丢失时重复发送。
 * 例外：外部下载直链（如二号直链）仍可只读下载，不带成员令牌，
 * 不影响软件运行线路；聊天/任务/汇报/文件/语音都只走电脑服务器。
 */
public class Net {
    public static volatile String cookie = "";
    public static volatile String userAgent = "";
    /** 最近一次成功线路（中文名），界面展示用；空表示还没连通过。 */
    public static volatile String lastRoute = "";
    private static volatile String preferredPcRoute = "";
    // v2.9.33 聚合同步兜底：ETag 条件请求缓存（内存，进程重启即失效）+
    // 相同只读 GET 在途聚合。服务器无 ETag 时行为与旧版一致。
    private static final class EtagEntry { String etag; byte[] body; int code; }
    private static final Map<String, EtagEntry> ETAG_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, EtagEntry>() {
                protected boolean removeEldestEntry(Map.Entry<String, EtagEntry> e) {
                    return size() > SyncLogic.ETAG_MAX_ENTRIES;
                }
            });
    private static final Map<String, List<Callback>> INFLIGHT_GET =
            Collections.synchronizedMap(new HashMap<String, List<Callback>>());
    /** 令牌指纹：只进内存键，不进日志/界面；不同令牌不共享缓存。 */
    static String tokenFingerprint(String token) {
        if (token == null || token.isEmpty()) return "anon";
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8 && i < d.length; i++)
                sb.append(String.format("%02x", d[i] & 0xff));
            return sb.toString();
        } catch (Exception e) { return "anon"; }
    }
    private static final Handler UI = new Handler(Looper.getMainLooper());

    static final String PC_HOST = StrEnc.d("BhIJE14fQFNRWh1EBh4NQhUSRBxTU1NIRlNdFR9PHUgE");
    static final String PC_BASE = "https://" + PC_HOST;
    static final String PC_TASKGROUP = PC_BASE + "/taskgroup";
    static final String DEFAULT_TASKGROUP = PC_TASKGROUP;
    private static final String DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";

    public interface BytesCallback {
        void onResult(byte[] data, String error, boolean challenge);
    }

    public interface Callback {
        /** data 非空表示拿到 JSON；error 非空表示失败；challenge 仅旧 yzz 主机验证拦截时为真 */
        void onResult(JSONObject data, String error, boolean challenge);
    }

    public static String trimSlash(String s) {
        if (s == null) return "";
        return s.trim().replaceAll("/+$", "");
    }

    /** 旧 Cloudflare / yzz 任务群地址统一归一化到电脑服务器；其他自填地址原样保留。 */
    public static String normalizeServer(String s) {
        String base = trimSlash(s);
        if (base.isEmpty()) return PC_TASKGROUP;
        try {
            URL u = new URL(base);
            String host = u.getHost().toLowerCase(Locale.ROOT);
            String path = u.getPath() == null ? "" : u.getPath();
            if (host.endsWith(".workers.dev")) return PC_TASKGROUP;
            if ((host.equals("yzz.me") || host.endsWith(".yzz.me"))
                    && (path.isEmpty() || path.contains("taskgroup"))) return PC_TASKGROUP;
            if (host.equals(PC_HOST)) return PC_TASKGROUP;
        } catch (Exception ignored) {}
        return base;
    }

    static boolean isPcServer(String serverUrl) {
        return PC_TASKGROUP.equals(trimSlash(serverUrl));
    }

    static boolean isLegacyHost(String url) {
        try {
            String h = new URL(url).getHost().toLowerCase(Locale.ROOT);
            return h.equals("yzz.me") || h.endsWith(".yzz.me");
        } catch (Exception e) { return false; }
    }

    /** 任务群接口：电脑服务器 /taskgroup/api.php?action=X；自填服务器单线路。 */
    public static void api(String serverUrl, String token, String method,
                           String action, JSONObject body, Callback cb) {
        Req r = new Req();
        r.method = method;
        r.token = token;
        r.bodyJson = body;
        r.expectJson = true;
        r.connectMs = 3000; r.readMs = "GET".equals(method) ? 6000 : 8000;
        r.deadlineMs = 30000;
        r.idempotent = "GET".equals(method);
        if (isPcServer(normalizeServer(serverUrl))) {
            r.pcPath = "/taskgroup/api.php?action=" + action;
        } else {
            r.customUrl = trimSlash(serverUrl) + "/api.php?action=" + action;
        }
        // 聚合：在途的相同只读 GET 只发一份，后到者等同一结果（各自拿副本防互相改）。
        if (SyncLogic.coalesceable(r.method, r.expectJson, r.pcPath)) {
            String key = SyncLogic.syncKey(r.pcPath, tokenFingerprint(r.token));
            synchronized (INFLIGHT_GET) {
                List<Callback> waiters = INFLIGHT_GET.get(key);
                if (waiters != null) { waiters.add(cb); return; }
                List<Callback> first = new ArrayList<>();
                first.add(cb);
                INFLIGHT_GET.put(key, first);
            }
            executeJson(r, (data, error, challenge) -> {
                List<Callback> waiters;
                synchronized (INFLIGHT_GET) { waiters = INFLIGHT_GET.remove(key); }
                if (waiters == null) { cb.onResult(data, error, challenge); return; }
                for (Callback w : waiters) {
                    JSONObject copy = data;
                    if (data != null && waiters.size() > 1) {
                        try { copy = new JSONObject(data.toString()); }
                        catch (Exception ignored) { copy = data; }
                    }
                    w.onResult(copy, error, challenge);
                }
            });
            return;
        }
        executeJson(r, cb);
    }

    /**
     * 局域网直连探测（兜底）：只探用户手填私有网段地址的 /health，
     * 不带令牌、不切换主线路。http 走裸 Socket（系统 cleartext 策略拦
     * HttpURLConnection 明文；这里只发无凭据 health 探活，响应限长）。
     */
    public static void probeLan(String input, Callback cb) {
        SyncLogic.LanTarget t = SyncLogic.parseLanTarget(input);
        if (t == null) {
            deliver(cb, null, SyncLogic.lanProbeLabel(null, false, 0), false);
            return;
        }
        new Thread(() -> {
            long started = System.currentTimeMillis();
            boolean reachable = false;
            try {
                if ("https".equals(t.scheme)) {
                    URL u = new URL(t.base() + "/health");
                    HttpURLConnection c = (HttpURLConnection) u.openConnection(Proxy.NO_PROXY);
                    c.setConnectTimeout(2000); c.setReadTimeout(2500);
                    c.setInstanceFollowRedirects(false);
                    int code = c.getResponseCode();
                    InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                    String text = new String(readBytes(is, 8192,
                            System.currentTimeMillis() + 3000), StandardCharsets.UTF_8);
                    c.disconnect();
                    reachable = code >= 200 && code < 300 && text.contains("\"ok\"");
                } else {
                    try (Socket sock = new Socket()) {
                        sock.connect(new InetSocketAddress(t.host, t.port), 2000);
                        sock.setSoTimeout(2500);
                        OutputStream os = sock.getOutputStream();
                        os.write(("GET /health HTTP/1.1\r\nHost: " + t.host
                                + "\r\nConnection: close\r\nAccept: application/json\r\n\r\n")
                                .getBytes(StandardCharsets.UTF_8));
                        os.flush();
                        byte[] buf = readBytes(sock.getInputStream(), 8192,
                                System.currentTimeMillis() + 3000);
                        String text = new String(buf, StandardCharsets.UTF_8);
                        reachable = text.startsWith("HTTP/1.1 200")
                                || text.startsWith("HTTP/1.0 200");
                        if (reachable && !text.contains("\"ok\"")) reachable = false;
                    }
                }
            } catch (Exception ignored) { reachable = false; }
            long latency = System.currentTimeMillis() - started;
            JSONObject out = new JSONObject();
            try {
                out.put("ok", reachable);
                out.put("reachable", reachable);
                out.put("base", t.base());
                out.put("latency_ms", latency);
                out.put("label", SyncLogic.lanProbeLabel(t, reachable, latency));
            } catch (Exception ignored) {}
            deliver(cb, out, null, false);
        }).start();
    }

    /** 卡密接口：电脑服务器 /cardkey/api.php?action=X（不再走 Cloudflare）。 */
    public static void card(String action, JSONObject body, Callback cb) {
        Req r = new Req();
        r.method = "POST";
        r.pcPath = "/cardkey/api.php?action=" + action;
        r.bodyJson = body;
        r.cardAction = action;
        r.expectJson = true;
        r.connectMs = 3000; r.readMs = 6000;
        r.deadlineMs = 30000;
        r.idempotent = "token_verify".equals(action);
        executeJson(r, cb);
    }

    /** 下载文件字节。任务群文件走电脑服务器；外部直链只读下载（直链例外）；
     *  外部链接单线路且不带成员令牌（与自填服务器同主机时除外）。 */
    public static void download(String serverUrl, String token, String url, BytesCallback cb) {
        Req r = new Req();
        r.method = "GET";
        r.expectJson = false;
        r.connectMs = 5000; r.readMs = 30000;
        r.deadlineMs = 120000;
        String u = url == null ? "" : url.trim();
        if (!u.startsWith("http")) {
            String p = u.startsWith("/") ? u : "/taskgroup/" + u;
            // 相对文件路径只跟随当前选定的服务器，不跨线路读/写数据。
            if (isPcServer(normalizeServer(serverUrl))) r.pcPath = p;
            else r.customUrl = trimSlash(serverUrl) + (p.startsWith("/taskgroup/") ? p.substring(10) : p);
            r.token = token;
        } else {
            try {
                URL parsed = new URL(u);
                String host = parsed.getHost().toLowerCase(Locale.ROOT);
                String path = parsed.getPath() == null ? "" : parsed.getPath();
                String query = parsed.getQuery() == null ? "" : "?" + parsed.getQuery();
                if (host.equals(PC_HOST)) {
                    // 已明确给出的电脑文件链接只做只读下载，不产生消息/任务分叉。
                    r.pcPath = path + query;
                    r.token = token;
                } else if (host.endsWith(".workers.dev")
                        || ((host.equals("yzz.me") || host.endsWith(".yzz.me"))
                        && path.contains("/taskgroup/"))) {
                    // 旧任务群文件链接改走电脑服务器同路径，不再连 Cloudflare。
                    r.pcPath = path + query;
                    r.token = token;
                } else {
                    r.customUrl = u;
                    r.token = sameHost(u, serverUrl) ? token : "";
                }
            } catch (Exception e) {
                r.customUrl = u;
                r.token = "";
            }
        }
        new Thread(() -> {
            Resp resp = runRoutes(r);
            if (resp != null && resp.definiteError == null) {
                deliverBytes(cb, resp.data, null, false);
            } else if (resp != null) {
                deliverBytes(cb, null, resp.definiteError, resp.challenge);
            } else {
                deliverBytes(cb, null, r.errorSummary, r.anyChallenge);
            }
        }).start();
    }

    /** 发文件分区单轨：总分工文件进 total_division，不再被写成 normal 串普通。 */
    public static String partitionForUploadMode(String mode) {
        return ChatMode.partitionForUploadMode(mode);
    }
    public static String channelForUploadMode(String mode) {
        return ChatMode.channelForUploadMode(mode);
    }
    /** 媒体直链只对电脑服务器主机带令牌，外链绝不带 Authorization。 */
    public static boolean isTrustedMediaUrl(String url) {
        return ChatMode.isTrustedMediaUrl(url, PC_HOST);
    }

    /** multipart 上传文件到电脑服务器 upload_file（自填服务器单线路）。 */
    public static void upload(String serverUrl, String token, String filename, String mime,
                              byte[] data, String note, Callback cb) {
        upload(serverUrl, token, filename, mime, data, note, 0, cb);
    }
    public static void upload(String serverUrl, String token, String filename, String mime,
                              byte[] data, String note, int sessionId, Callback cb) {
        upload(serverUrl, token, filename, mime, data, note, sessionId, "normal", cb);
    }
    public static void upload(String serverUrl, String token, String filename, String mime,
                              byte[] data, String note, int sessionId, String mode, Callback cb) {
        String boundary = "----tg" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try {
            bos.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"session_id\"\r\n\r\n"
                    + sessionId + "\r\n").getBytes(StandardCharsets.UTF_8));
            String safeMode = mode == null || mode.trim().isEmpty() ? "normal" : mode.trim();
            String partition = partitionForUploadMode(safeMode);
            bos.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"mode\"\r\n\r\n"
                    + safeMode + "\r\n").getBytes(StandardCharsets.UTF_8));
            bos.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"partition\"\r\n\r\n"
                    + partition + "\r\n").getBytes(StandardCharsets.UTF_8));
            String channel = channelForUploadMode(safeMode);
            bos.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"channel\"\r\n\r\n"
                    + channel + "\r\n").getBytes(StandardCharsets.UTF_8));
            bos.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"kind\"\r\n\r\n"
                    + channel + "\r\n").getBytes(StandardCharsets.UTF_8));
            if (note != null && !note.isEmpty()) {
                bos.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"note\"\r\n\r\n"
                        + note + "\r\n").getBytes(StandardCharsets.UTF_8));
            }
            String safeName = filename.replace("\"", "").replace("\r", "").replace("\n", "");
            bos.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                    + safeName + "\"\r\nContent-Type: "
                    + (mime == null || mime.isEmpty() ? "application/octet-stream" : mime)
                    + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            bos.write(data);
            bos.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {}
        Req r = new Req();
        r.method = "POST";
        r.token = token;
        r.bodyBytes = bos.toByteArray();
        r.contentType = "multipart/form-data; boundary=" + boundary;
        r.expectJson = true;
        r.connectMs = 5000; r.readMs = 60000;
        r.deadlineMs = 150000;
        if (isPcServer(normalizeServer(serverUrl))) r.pcPath = "/taskgroup/api.php?action=upload_file";
        else r.customUrl = trimSlash(serverUrl) + "/api.php?action=upload_file";
        executeJson(r, cb);
    }

    /**
     * 电脑服务器连接测试：先无令牌测最小化 /health，再带现有老板令牌测 members。
     * 只读测试，不切换主服务、不发送任何写请求；系统/代理与直连两条线路自动切换。
     */
    public static void testPcServer(String token, Callback cb) {
        new Thread(() -> {
            long started = System.currentTimeMillis();
            List<String> errors = new ArrayList<>();
            for (String key : pcRouteKeys(true)) {
                Req healthReq = new Req();
                healthReq.method = "GET"; healthReq.pcPath = "/health"; healthReq.token = "";
                healthReq.expectJson = true; healthReq.idempotent = true;
                healthReq.connectMs = 4000; healthReq.readMs = 6000; healthReq.deadlineMs = 12000;
                healthReq.startMs = System.currentTimeMillis();
                Resp health = attempt(healthReq, key, errors);
                if (health == null) continue;
                JSONObject hj;
                try { hj = new JSONObject(new String(health.data, StandardCharsets.UTF_8).trim()); }
                catch (Exception e) { errors.add(routeLabel(key) + "：health 不是 JSON"); continue; }
                if (!(hj.optBoolean("ok") || "ok".equalsIgnoreCase(hj.optString("status")))
                        || hj.has("data_dir") || hj.has("counts")
                        || hj.has("tunnel") || hj.has("tunnel_url") || hj.has("config")) {
                    errors.add(routeLabel(key) + "：health 未最小化或状态异常");
                    continue;
                }
                Req memberReq = new Req();
                memberReq.method = "GET"; memberReq.pcPath = "/taskgroup/api.php?action=members";
                memberReq.token = token == null ? "" : token;
                memberReq.expectJson = true; memberReq.idempotent = true;
                memberReq.connectMs = 4000; memberReq.readMs = 8000; memberReq.deadlineMs = 15000;
                memberReq.startMs = System.currentTimeMillis();
                Resp members = attempt(memberReq, key, errors);
                if (members == null) continue;
                try {
                    JSONObject mj = new JSONObject(new String(members.data, StandardCharsets.UTF_8).trim());
                    if (!mj.optBoolean("ok")) {
                        mj.put("_http_code", members.code); mj.put("_route", routeLabel(key));
                        deliver(cb, mj, null, false); return;
                    }
                    JSONObject out = new JSONObject();
                    out.put("ok", true);
                    out.put("health_score", hj.optInt("score", -1));
                    JSONArray arr = mj.optJSONArray("members");
                    out.put("member_count", arr == null ? 0 : arr.length());
                    out.put("latency_ms", System.currentTimeMillis() - started);
                    out.put("_http_code", members.code);
                    out.put("_route", routeLabel(key));
                    deliver(cb, out, null, false); return;
                } catch (Exception e) {
                    errors.add(routeLabel(key) + "：members 不是有效 JSON");
                }
            }
            deliver(cb, null, "电脑服务器连接测试失败：" + joinErrors(errors), false);
        }).start();
    }


    /**
     * 电脑服务状态：优先老板令牌授权的 /api/server_status 摘要接口；
     * 接口未升级、明确失败或线路失败时回退 /health + members，并以 source/fallback_reason 明示。
     * 只读请求，不切换主线路、不发送写请求。缺失字段统一保留 JSONObject.NULL，界面显示“暂无数据”。
     */
    public static void pcServerStatus(String token, Callback cb) {
        new Thread(() -> {
            long started = System.currentTimeMillis();
            List<String> errors = new ArrayList<>();
            String fallbackReason = "";
            for (String key : pcRouteKeys(true)) {
                Req req = new Req();
                req.method = "GET";
                req.pcPath = "/api/server_status";
                req.token = token == null ? "" : token;
                req.expectJson = true;
                req.idempotent = true;
                req.connectMs = 4000;
                req.readMs = 7000;
                req.deadlineMs = 12000;
                req.startMs = System.currentTimeMillis();
                Resp resp = attempt(req, key, errors);
                if (resp == null) continue;
                try {
                    JSONObject raw = new JSONObject(new String(resp.data, StandardCharsets.UTF_8).trim());
                    if (resp.code >= 200 && resp.code < 300 && raw.optBoolean("ok", true)) {
                        JSONObject out = normalizePcStatus(raw, "summary", "");
                        out.put("ok", true);
                        out.put("latency_ms", System.currentTimeMillis() - started);
                        out.put("_http_code", resp.code);
                        out.put("_route", routeLabel(key));
                        deliver(cb, out, null, false);
                        return;
                    }
                    fallbackReason = resp.code == 404 || resp.code == 501
                            ? "电脑服务器尚未升级状态接口（HTTP " + resp.code + "）"
                            : resp.code == 401 || resp.code == 403
                            ? "状态接口授权失败（HTTP " + resp.code + "）"
                            : "状态接口返回异常（HTTP " + resp.code + "）";
                    break; // 服务器已明确回复，换线路不会改变接口状态，直接回退
                } catch (Exception e) {
                    fallbackReason = "状态接口不是有效 JSON";
                    break;
                }
            }
            if (fallbackReason.isEmpty()) {
                fallbackReason = "状态接口连接失败：" + joinErrors(errors);
            }
            // 回退：health（score）+ members（成员总数/在线忙碌），不编造请求与资源数据。
            List<String> fallbackErrors = new ArrayList<>();
            for (String key : pcRouteKeys(true)) {
                Req healthReq = new Req();
                healthReq.method = "GET"; healthReq.pcPath = "/health"; healthReq.token = "";
                healthReq.expectJson = true; healthReq.idempotent = true;
                healthReq.connectMs = 4000; healthReq.readMs = 6000; healthReq.deadlineMs = 12000;
                healthReq.startMs = System.currentTimeMillis();
                Resp health = attempt(healthReq, key, fallbackErrors);
                if (health == null) continue;
                JSONObject hj;
                try { hj = new JSONObject(new String(health.data, StandardCharsets.UTF_8).trim()); }
                catch (Exception e) { fallbackErrors.add(routeLabel(key) + "：health 不是 JSON"); continue; }
                if (!(hj.optBoolean("ok") || "ok".equalsIgnoreCase(hj.optString("status")))) {
                    fallbackErrors.add(routeLabel(key) + "：health 状态异常");
                    continue;
                }
                Req memberReq = new Req();
                memberReq.method = "GET"; memberReq.pcPath = "/taskgroup/api.php?action=members";
                memberReq.token = token == null ? "" : token;
                memberReq.expectJson = true; memberReq.idempotent = true;
                memberReq.connectMs = 4000; memberReq.readMs = 8000; memberReq.deadlineMs = 15000;
                memberReq.startMs = System.currentTimeMillis();
                Resp members = attempt(memberReq, key, fallbackErrors);
                if (members == null) continue;
                try {
                    JSONObject mj = new JSONObject(new String(members.data, StandardCharsets.UTF_8).trim());
                    if (!mj.optBoolean("ok")) {
                        JSONObject out = normalizePcStatus(new JSONObject(), "fallback", fallbackReason);
                        out.put("ok", false);
                        out.put("health_score", hj.has("score") && !hj.isNull("score")
                                ? hj.optInt("score") : JSONObject.NULL);
                        out.put("error", members.code == 401
                                ? "老板令牌验证失败（HTTP 401）"
                                : "成员接口返回异常（HTTP " + members.code + "）");
                        out.put("latency_ms", System.currentTimeMillis() - started);
                        out.put("_http_code", members.code);
                        out.put("_route", routeLabel(key));
                        deliver(cb, out, null, false);
                        return;
                    }
                    JSONObject raw = new JSONObject();
                    if (hj.has("score") && !hj.isNull("score")) raw.put("health_score", hj.optInt("score"));
                    JSONArray arr = mj.optJSONArray("members");
                    JSONObject counts = new JSONObject();
                    int total = arr == null ? 0 : arr.length();
                    int active = 0;
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject m = arr.optJSONObject(i);
                            if (m == null) continue;
                            String st = m.optString("state", "");
                            if (m.optBoolean("online") || "online".equals(st) || "busy".equals(st)) active++;
                        }
                    }
                    counts.put("members", total);
                    counts.put("members_online", active);
                    raw.put("counts", counts);
                    JSONObject out = normalizePcStatus(raw, "fallback", fallbackReason);
                    out.put("ok", true);
                    out.put("latency_ms", System.currentTimeMillis() - started);
                    out.put("_http_code", members.code);
                    out.put("_route", routeLabel(key));
                    deliver(cb, out, null, false);
                    return;
                } catch (Exception e) {
                    fallbackErrors.add(routeLabel(key) + "：members 不是有效 JSON");
                }
            }
            JSONObject out = normalizePcStatus(new JSONObject(), "fallback", fallbackReason);
            try {
                out.put("ok", false);
                out.put("error", "电脑服务器连不上：" + joinErrors(fallbackErrors));
                out.put("latency_ms", System.currentTimeMillis() - started);
            } catch (Exception ignored) {}
            deliver(cb, out, null, false);
        }).start();
    }

    private static JSONObject normalizePcStatus(JSONObject raw, String source, String fallbackReason) {
        JSONObject out = new JSONObject();
        try {
            out.put("source", source);
            out.put("fallback_reason", fallbackReason == null ? "" : fallbackReason);
            putNullable(out, "version", firstString(raw,
                    new String[]{"version", "server_version", "app_version"},
                    new String[]{"server", "info"}));
            putNullable(out, "uptime_seconds", firstNumber(raw,
                    new String[]{"uptime_seconds", "uptime_sec", "uptime"},
                    new String[]{"server", "info"}));
            putNullable(out, "health_score", firstNumber(raw,
                    new String[]{"health_score", "score"},
                    new String[]{"health", "server", "info"}));
            putNullable(out, "load_percent", firstNumber(raw,
                    new String[]{"load_percent", "load_pct", "load_score", "load"},
                    new String[]{"load", "performance", "metrics"}));
            putNullable(out, "load_level", firstString(raw,
                    new String[]{"load_level", "level", "status_level"},
                    new String[]{"load", "performance", "metrics"}));
            putNullable(out, "requests_today", firstNumber(raw,
                    new String[]{"requests_today", "today_requests", "requests_day", "daily_requests", "today"},
                    new String[]{"requests", "request", "metrics", "traffic"}));
            putNullable(out, "requests_total", firstNumber(raw,
                    new String[]{"requests_total", "total_requests", "request_total", "total"},
                    new String[]{"requests", "request", "metrics", "traffic"}));
            putNullable(out, "requests_1m", firstNumber(raw,
                    new String[]{"requests_1m", "requests_last_1m", "last_1m", "per_minute", "rpm"},
                    new String[]{"requests", "request", "metrics", "traffic"}));
            putNullable(out, "requests_5m", firstNumber(raw,
                    new String[]{"requests_5m", "requests_last_5m", "last_5m"},
                    new String[]{"requests", "request", "metrics", "traffic"}));
            putNullable(out, "requests_active", firstNumber(raw,
                    new String[]{"requests_active", "active_requests", "active", "in_flight"},
                    new String[]{"requests", "request", "metrics", "traffic"}));
            putNullable(out, "error_rate_percent", errorRatePercent(raw));
            putNullable(out, "avg_latency_ms", firstNumber(raw,
                    new String[]{"avg_latency_ms", "average_latency_ms", "latency_avg_ms", "avg_ms"},
                    new String[]{"requests", "latency", "performance", "metrics"}));
            putNullable(out, "p95_latency_ms", firstNumber(raw,
                    new String[]{"p95_latency_ms", "latency_p95_ms", "p95_ms"},
                    new String[]{"requests", "latency", "performance", "metrics"}));
            putNullable(out, "process_cpu_percent", firstNumber(raw,
                    new String[]{"process_cpu_percent", "cpu_process_percent", "process_cpu", "process_percent"},
                    new String[]{"cpu", "process", "performance", "metrics"}));
            putNullable(out, "system_cpu_percent", firstNumber(raw,
                    new String[]{"system_cpu_percent", "cpu_system_percent", "system_cpu", "cpu_percent", "system_percent", "percent"},
                    new String[]{"cpu", "system", "performance", "metrics"}));
            putNullable(out, "process_memory_mb", memoryMb(raw,
                    new String[]{"process_memory_mb", "process_used_mb", "rss_mb", "memory_process_mb", "process_mb", "used_mb"},
                    new String[]{"process_memory_bytes", "process_used_bytes", "rss_bytes"},
                    new String[]{"memory", "process", "performance", "metrics"}));
            putNullable(out, "system_memory_percent", firstNumber(raw,
                    new String[]{"system_memory_percent", "memory_system_percent", "system_memory_used_percent", "memory_percent", "system_percent", "used_percent", "percent"},
                    new String[]{"memory", "system", "performance", "metrics"}));
            putNullable(out, "storage_used_percent", firstNumber(raw,
                    new String[]{"storage_used_percent", "disk_used_percent", "storage_percent", "used_percent", "percent"},
                    new String[]{"storage", "disk", "performance", "metrics"}));
            putNullable(out, "members_total", firstNumber(raw,
                    new String[]{"members_total", "member_count", "members"},
                    new String[]{"counts", "members", "server"}));
            putNullable(out, "members_online", firstNumber(raw,
                    new String[]{"members_online", "online_members", "members_active", "online"},
                    new String[]{"counts", "members", "server"}));
            putNullable(out, "messages_total", firstNumber(raw,
                    new String[]{"messages_total", "message_count", "messages"},
                    new String[]{"counts", "server", "data", "database"}));
            // v2.9.13 限额卡：SSE 持久连接数与数据量（缺失保持 NULL，界面明示暂无，不编造）
            putNullable(out, "sse_connections", firstNumber(raw,
                    new String[]{"sse_connections", "sse_clients", "sse_active", "sse_count", "sse"},
                    new String[]{"counts", "server", "metrics", "connections", "sse"}));
            putNullable(out, "storage_used_mb", memoryMb(raw,
                    new String[]{"storage_used_mb", "storage_mb", "data_used_mb", "db_used_mb", "database_used_mb"},
                    new String[]{"storage_used_bytes", "data_used_bytes", "db_used_bytes", "database_used_bytes"},
                    new String[]{"storage", "data", "db", "database"}));
            putNullable(out, "storage_limit_mb", memoryMb(raw,
                    new String[]{"storage_limit_mb", "storage_total_mb", "storage_capacity_mb",
                            "data_limit_mb", "db_limit_mb", "database_limit_mb"},
                    new String[]{"storage_limit_bytes", "storage_total_bytes", "data_limit_bytes",
                            "db_limit_bytes", "database_limit_bytes"},
                    new String[]{"storage", "data", "db", "database"}));
        } catch (Exception ignored) {}
        return out;
    }

    private static void putNullable(JSONObject out, String key, Object value) throws Exception {
        out.put(key, value == null ? JSONObject.NULL : value);
    }

    private static List<JSONObject> statusScopes(JSONObject raw, String[] nestedKeys) {
        List<JSONObject> scopes = new ArrayList<>();
        if (raw != null) scopes.add(raw);
        if (raw != null && nestedKeys != null) {
            for (String key : nestedKeys) {
                JSONObject child = raw.optJSONObject(key);
                if (child != null) scopes.add(child);
            }
        }
        return scopes;
    }

    private static Double firstNumber(JSONObject raw, String[] keys, String[] nestedKeys) {
        for (JSONObject scope : statusScopes(raw, nestedKeys)) {
            for (String key : keys) {
                if (!scope.has(key) || scope.isNull(key)) continue;
                Object v = scope.opt(key);
                if (v instanceof Number) return ((Number) v).doubleValue();
                if (v instanceof JSONObject) {
                    JSONObject child = (JSONObject) v;
                    for (String inner : new String[]{"percent", "value", "score", "used_percent"}) {
                        if (child.has(inner) && !child.isNull(inner)
                                && child.opt(inner) instanceof Number) {
                            return ((Number) child.opt(inner)).doubleValue();
                        }
                    }
                }
                try {
                    String text = String.valueOf(v).trim().replace("%", "");
                    if (!text.isEmpty()) return Double.parseDouble(text);
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    private static String firstString(JSONObject raw, String[] keys, String[] nestedKeys) {
        for (JSONObject scope : statusScopes(raw, nestedKeys)) {
            for (String key : keys) {
                if (!scope.has(key) || scope.isNull(key)) continue;
                Object v = scope.opt(key);
                if (v instanceof JSONObject) {
                    JSONObject child = (JSONObject) v;
                    for (String inner : new String[]{"level", "label", "name", "value"}) {
                        String text = child.optString(inner, "").trim();
                        if (!text.isEmpty()) return text;
                    }
                    continue;
                }
                String text = String.valueOf(v).trim();
                if (!text.isEmpty() && !"null".equalsIgnoreCase(text)) return text;
            }
        }
        return null;
    }

    private static Double errorRatePercent(JSONObject raw) {
        Double percent = firstNumber(raw,
                new String[]{"error_rate_percent", "errors_percent"},
                new String[]{"requests", "request", "metrics", "traffic"});
        if (percent != null) return percent;
        Double rate = firstNumber(raw,
                new String[]{"error_rate", "errors_rate"},
                new String[]{"requests", "request", "metrics", "traffic"});
        if (rate == null) return null;
        return rate <= 1d ? rate * 100d : rate;
    }

    private static Double memoryMb(JSONObject raw, String[] mbKeys, String[] byteKeys, String[] nestedKeys) {
        Double mb = firstNumber(raw, mbKeys, nestedKeys);
        if (mb != null) return mb;
        Double bytes = firstNumber(raw, byteKeys, nestedKeys);
        return bytes == null ? null : bytes / 1024d / 1024d;
    }

    // ---------- 多线路引擎 ----------

    private static class Req {
        String method = "GET";
        String path;          // 旧路径兼容，运行时转电脑服务器 pcPath
        String pcPath;        // 电脑服务器 Funnel 路径+查询（独立手动线路）
        String customUrl;     // 自填服务器/外部完整地址（单线路）
        String token = "";
        JSONObject bodyJson;
        byte[] bodyBytes;
        String contentType;
        String cardAction;
        boolean expectJson = true;
        boolean idempotent = false;
        int connectMs = 3000, readMs = 6000;
        int deadlineMs = 30000;
        long startMs = 0;
        String errorSummary = "网络错误";
        String ifNoneMatch = ""; // ETag 条件请求（只读 GET）
        boolean anyChallenge = false;

        byte[] payload() {
            if (bodyBytes != null) return bodyBytes;
            if (!"POST".equals(method)) return null;
            JSONObject b;
            try { b = bodyJson == null ? new JSONObject() : new JSONObject(bodyJson.toString()); }
            catch (Exception e) { b = new JSONObject(); }
            // 卡密 verify 每条线路重新生成 ts/nonce，避免上一条线路已处理却回包丢失时被判重放
            if ("verify".equals(cardAction)) {
                try {
                    b.put("ts", System.currentTimeMillis() / 1000);
                    b.put("nonce", nonce());
                } catch (Exception ignored) {}
            }
            return b.toString().getBytes(StandardCharsets.UTF_8);
        }
        String payloadContentType() {
            return contentType != null ? contentType : "application/json; charset=utf-8";
        }
    }

    private static class Resp {
        int code;
        byte[] data = new byte[0];
        String contentType = "";
        String route = "";
        String error;          // 本线路失败原因（非明确回复时）
        String definiteError;  // 服务器明确返回的错误（文件下载的 JSON 错误）
        boolean okFlag = false; // 明确回复且 ok=true（竞速时优先）
        boolean challenge = false;
        String etag = "";
    }

    private static void executeJson(final Req r, final Callback cb) {
        new Thread(() -> {
            Resp resp = runRoutes(r);
            if (resp != null) {
                try {
                    JSONObject data = new JSONObject(new String(resp.data, StandardCharsets.UTF_8).trim());
                    if (!data.has("_http_code")) data.put("_http_code", resp.code);
                    if (!data.has("_route")) data.put("_route", resp.route);
                    deliver(cb, data, null, false);
                    return;
                } catch (Exception ignored) {}
            }
            deliver(cb, null, r.errorSummary, r.anyChallenge);
        }).start();
    }

    /** 只走电脑服务器（或自填服务器）；拿到明确回复返回 Resp，失败填 errorSummary。 */
    private static Resp runRoutes(Req r) {
        r.startMs = System.currentTimeMillis();
        List<String> errors = Collections.synchronizedList(new ArrayList<String>());
        if (r.customUrl != null) {
            Resp resp = attempt(r, "custom", errors);
            if (resp != null) return resp;
            r.errorSummary = joinErrors(errors);
            return null;
        }
        if (r.pcPath == null && r.path != null) r.pcPath = r.path;
        // 只读可在系统/代理与直连间自动切换；写请求只试一条，避免重复发送。
        boolean readOnly = r.idempotent || !r.expectJson;
        for (String key : pcRouteKeys(readOnly)) {
            Resp resp = attempt(r, key, errors);
            if (resp != null) return resp;
            if (remainingMs(r) <= 0) break;
        }
        // 只读全部快速失败多为瞬时抖动：等 1.2 秒整轮重试一次。
        if (readOnly && r.expectJson && remainingMs(r) > 9000) {
            try { Thread.sleep(1200); } catch (InterruptedException ie) {
                Thread.currentThread().interrupt(); }
            List<String> errors2 = Collections.synchronizedList(new ArrayList<String>());
            for (String key : pcRouteKeys(true)) {
                Resp resp = attempt(r, key, errors2);
                if (resp != null) return resp;
                if (remainingMs(r) <= 0) break;
            }
            errors = errors2;
        }
        r.errorSummary = "电脑服务器连不上：" + joinErrors(errors)
                + "。令牌未清除，请检查电脑服务器在线与网络/代理";
        return null;
    }

    private static List<String> pcRouteKeys(boolean allowSwitch) {
        List<String> keys = new ArrayList<>();
        String pref = preferredPcRoute;
        if (!allowSwitch) {
            // PC 写请求严格单线路：只用记住的成功线路或系统/代理线路，失败不换线路重发，避免重复控制/重复发送。
            keys.add(pref != null && !pref.isEmpty() ? pref : "pc-sys");
            return keys;
        }
        if (pref != null && !pref.isEmpty()) keys.add(pref);
        if (!keys.contains("pc-sys")) keys.add("pc-sys");
        if (!keys.contains("pc-direct")) keys.add("pc-direct");
        return keys;
    }

    private static long remainingMs(Req r) {
        return r.deadlineMs - (System.currentTimeMillis() - r.startMs);
    }

    private static String routeLabel(String key) {
        if ("pc-sys".equals(key)) return "电脑服务器·系统/代理";
        if ("pc-direct".equals(key)) return "电脑服务器·直连";
        return "服务器";
    }

    private static Resp attempt(Req r, String key, List<String> errors) {
        Resp resp;
        try {
            long rem = remainingMs(r);
            if (!"custom".equals(key) && rem <= 800) {
                errors.add(routeLabel(key) + "：总时限" + (r.deadlineMs / 1000) + "秒已到，未试");
                return null;
            }
            int connectMs = (int) Math.max(800, Math.min(r.connectMs, rem));
            int readMs = (int) Math.max(800, Math.min(r.readMs, rem));
            if ("custom".equals(key)) resp = httpAttempt(r, r.customUrl, false, 5000, 12000);
            else if ("pc-sys".equals(key)) resp = httpAttempt(r, PC_BASE + r.pcPath, false, connectMs, readMs);
            else if ("pc-direct".equals(key)) resp = httpAttempt(r, PC_BASE + r.pcPath, true, connectMs, readMs);
            else resp = null;
        } catch (Exception e) {
            resp = new Resp();
            resp.error = errName(e);
        }
        if (resp == null) {
            errors.add(routeLabel(key) + "：无响应");
            return null;
        }
        resp.route = routeLabel(key);
        if (resp.challenge) r.anyChallenge = true;
        // ETag：304 复用缓存体；200 带可用 ETag 存缓存（只读 GET、限大小）。
        if (SyncLogic.cacheableGet(r.method, r.expectJson, r.pcPath)) {
            String ekey = SyncLogic.syncKey(r.pcPath, tokenFingerprint(r.token));
            if (SyncLogic.reuseOnNotModified(resp.code, ETAG_CACHE.containsKey(ekey))) {
                EtagEntry hit = ETAG_CACHE.get(ekey);
                if (hit != null) {
                    resp.data = hit.body;
                    resp.code = hit.code;
                    resp.error = null;
                    resp.route = routeLabel(key) + "·ETag未变";
                }
            } else if (SyncLogic.shouldStoreEtag(r.method, r.expectJson, r.pcPath,
                    resp.code, resp.etag, resp.data == null ? 0 : resp.data.length)) {
                EtagEntry entry = new EtagEntry();
                entry.etag = resp.etag.trim();
                entry.body = resp.data;
                entry.code = resp.code;
                ETAG_CACHE.put(ekey, entry);
            }
        }
        if (isDefinite(r, key, resp)) {
            if (key.startsWith("pc-")) {
                preferredPcRoute = key;
                lastRoute = resp.route;
            }
            return resp;
        }
        if (key.equals(preferredPcRoute)) preferredPcRoute = "";
        errors.add(resp.route + "：" + (resp.error != null ? resp.error
                : "HTTP " + resp.code + " 非接口回复"));
        return null;
    }

    private static boolean isDefinite(Req r, String key, Resp resp) {
        if (resp.error != null) return false;
        String text = new String(resp.data, StandardCharsets.UTF_8).trim();
        if (isChallengeHtml(text, resp.contentType)) {
            resp.challenge = true;
            resp.error = "服务器验证拦截（HTTP " + resp.code + "）";
            return false;
        }
        if (r.expectJson) {
            try {
                JSONObject j = new JSONObject(text);
                boolean healthOk = r.pcPath != null && r.pcPath.startsWith("/health")
                        && (j.optBoolean("ok") || "ok".equalsIgnoreCase(j.optString("status")));
                boolean statusJson = r.pcPath != null && r.pcPath.startsWith("/api/server_status");
                if (!healthOk && !statusJson && !j.has("ok") && !j.has("error")) return false;
                resp.okFlag = healthOk || (statusJson && resp.code >= 200 && resp.code < 300 && j.optBoolean("ok", true)) || j.optBoolean("ok");
                return true;
            } catch (Exception e) { return false; }
        }
        // 文件下载：JSON 错误是明确回复（不再换线路重试），2xx 非验证页即文件本体
        if (text.startsWith("{")) {
            try {
                JSONObject j = new JSONObject(text);
                if (j.has("ok") && !j.optBoolean("ok")) {
                    String msg = j.optString("error", "");
                    if (msg.isEmpty()) msg = j.optString("msg", "下载失败（HTTP " + resp.code + "）");
                    resp.definiteError = msg;
                    return true;
                }
            } catch (Exception ignored) {}
        }
        return resp.code >= 200 && resp.code < 300;
    }

    private static Resp httpAttempt(Req r, String urlStr, boolean direct,
                                    int connectMs, int readMs) throws Exception {
        Resp resp = new Resp();
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) (direct ? url.openConnection(Proxy.NO_PROXY)
                    : url.openConnection());
            conn.setRequestMethod(r.method);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", r.expectJson
                    ? "application/json, text/plain, */*" : "*/*");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            conn.setRequestProperty("User-Agent",
                    userAgent != null && !userAgent.isEmpty() ? userAgent : DEFAULT_UA);
            if (cookie != null && !cookie.isEmpty() && isLegacyHost(urlStr))
                conn.setRequestProperty("Cookie", cookie);
            if (r.token != null && !r.token.isEmpty())
                conn.setRequestProperty("Authorization", "Bearer " + r.token);
            // ETag 条件请求：本机有缓存才带 If-None-Match，服务器不支持则回 200 全量。
            if (SyncLogic.cacheableGet(r.method, r.expectJson, r.pcPath)) {
                EtagEntry cached = ETAG_CACHE.get(
                        SyncLogic.syncKey(r.pcPath, tokenFingerprint(r.token)));
                if (cached != null && SyncLogic.etagUsable(cached.etag))
                    conn.setRequestProperty("If-None-Match", cached.etag);
            }
            byte[] payload = r.payload();
            if (payload != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", r.payloadContentType());
                conn.setFixedLengthStreamingMode(payload.length);
                try (OutputStream os = conn.getOutputStream()) { os.write(payload); }
            }
            resp.code = conn.getResponseCode();
            resp.contentType = conn.getContentType() == null ? "" : conn.getContentType();
            String et = conn.getHeaderField("ETag");
            resp.etag = et == null ? "" : et.trim();
            InputStream is = resp.code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            resp.data = readBytes(is, r.expectJson ? 32 * 1024 * 1024 : 64 * 1024 * 1024,
                    r.startMs + r.deadlineMs);
            // 中继 JS 挑战：原生解 __test Cookie 后带 Cookie 重发一次（请求未达中继脚本，安全）
            if (isLegacyHost(urlStr) && !urlStr.contains("&i=1")) {
                String txt0 = new String(resp.data, StandardCharsets.UTF_8);
                if (txt0.contains("toNumbers")) {
                    String ck = solveChallenge(txt0);
                    if (!ck.isEmpty()) {
                        cookie = ck;
                        return httpAttempt(r, urlStr + "&i=1", direct, connectMs, readMs);
                    }
                }
            }
            String setCookie = conn.getHeaderField("Set-Cookie");
            if (setCookie != null && !setCookie.isEmpty() && isLegacyHost(urlStr))
                mergeCookie(setCookie);
            return resp;
        } catch (Exception e) {
            resp.error = errName(e);
            return resp;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** iFastNet JS 挑战原生解 __test Cookie（AES-128-CBC）。 */
    private static String solveChallenge(String html) {
        try {
            Matcher m = Pattern.compile("toNumbers\\(\"([0-9a-fA-F]+)\"\\)").matcher(html);
            List<String> v = new ArrayList<>();
            while (m.find() && v.size() < 3) v.add(m.group(1));
            if (v.size() < 3) return "";
            Cipher ci = Cipher.getInstance("AES/CBC/NoPadding");
            ci.init(Cipher.DECRYPT_MODE, new SecretKeySpec(hexBytes(v.get(0)), "AES"),
                    new IvParameterSpec(hexBytes(v.get(1))));
            byte[] dec = ci.doFinal(hexBytes(v.get(2)));
            StringBuilder sb = new StringBuilder("__test=");
            for (byte x : dec) sb.append(String.format("%02x", x & 0xff));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    private static byte[] hexBytes(String h) {
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++)
            out[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    // ---------- 工具 ----------

    private static String queryOf(String path) {
        int q = path == null ? -1 : path.indexOf('?');
        return q >= 0 ? path.substring(q) : "";
    }

    private static String joinErrors(List<String> errors) {
        StringBuilder sb = new StringBuilder();
        List<String> copy;
        synchronized (errors) { copy = new ArrayList<>(errors); }
        // 系统线路原因排最前，提示截断时也能先看到主线路为什么失败
        Collections.sort(copy, (a, b) -> Boolean.compare(!a.startsWith("系统"), !b.startsWith("系统")));
        for (String e : copy) {
            if (sb.length() > 0) sb.append("；");
            sb.append(e);
            if (sb.length() > 500) break;
        }
        return sb.length() == 0 ? "网络错误" : sb.toString();
    }

    private static boolean sameHost(String a, String b) {
        try {
            URL x = new URL(a), y = new URL(b);
            return x.getProtocol().equalsIgnoreCase(y.getProtocol())
                    && x.getHost().equalsIgnoreCase(y.getHost());
        } catch (Exception e) { return false; }
    }

    private static boolean isChallengeHtml(String text, String ct) {
        if (text == null || !text.contains("toNumbers")) return false;
        String t = text.trim().toLowerCase(Locale.ROOT);
        boolean html = ct != null && ct.toLowerCase(Locale.ROOT).contains("text/html");
        return html && (t.startsWith("<!doctype") || t.startsWith("<html")) && t.length() < 200000;
    }

    private static String nonce() {
        StringBuilder sb = new StringBuilder();
        SecureRandom r = new SecureRandom();
        for (int i = 0; i < 32; i++) sb.append("0123456789abcdef".charAt(r.nextInt(16)));
        return sb.toString();
    }

    private static String errName(Exception e) {
        String m = String.valueOf(e.getMessage());
        if (e instanceof SocketTimeoutException) return "超时";
        if (e instanceof UnknownHostException) return "域名解析失败";
        if (e instanceof ConnectException) return "连接失败";
        if (e instanceof SSLException) return "HTTPS握手失败";
        if (e instanceof IOException && m.contains("超过")) return m;
        return e.getClass().getSimpleName() + (m.equals("null") ? "" : ": " + m);
    }

    private static int indexOfHeaderEnd(byte[] data) {
        for (int i = 0; i + 3 < data.length; i++) {
            if (data[i] == '\r' && data[i + 1] == '\n' && data[i + 2] == '\r' && data[i + 3] == '\n')
                return i;
        }
        return -1;
    }

    private static byte[] dechunk(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int i = 0;
        while (i < data.length) {
            int p = -1;
            for (int j = i; j + 1 < data.length; j++) {
                if (data[j] == '\r' && data[j + 1] == '\n') { p = j; break; }
            }
            if (p < 0) break;
            String sizeLine = new String(data, i, p - i, StandardCharsets.UTF_8).trim();
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi).trim();
            int n;
            try { n = Integer.parseInt(sizeLine, 16); } catch (Exception e) { break; }
            if (n <= 0) break;
            int start = p + 2;
            int len = Math.min(n, Math.max(0, data.length - start));
            out.write(data, start, len);
            i = start + n + 2;
        }
        return out.toByteArray();
    }

    private static byte[] gunzip(byte[] data) throws IOException {
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(data))) {
            return readBytes(gz, 64 * 1024 * 1024, Long.MAX_VALUE);
        }
    }

    private static byte[] readBytes(InputStream is, int cap, long deadlineAt) throws IOException {
        if (is == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > cap) throw new IOException("响应超过大小上限，已停止读取");
            if (System.currentTimeMillis() > deadlineAt)
                throw new IOException("总时限已到，已停止读取");
        }
        is.close();
        return bos.toByteArray();
    }

    private static synchronized void mergeCookie(String setCookie) {
        String pair = setCookie.split(";", 2)[0].trim();
        if (pair.isEmpty() || !pair.contains("=")) return;
        String name = pair.substring(0, pair.indexOf('='));
        StringBuilder sb = new StringBuilder();
        if (cookie != null && !cookie.isEmpty()) {
            for (String p : cookie.split(";")) {
                String t = p.trim();
                if (!t.isEmpty() && !t.startsWith(name + "=")) {
                    if (sb.length() > 0) sb.append("; ");
                    sb.append(t);
                }
            }
        }
        if (sb.length() > 0) sb.append("; ");
        sb.append(pair);
        cookie = sb.toString();
    }

    private static void deliver(final Callback cb, final JSONObject data,
                                final String error, final boolean challenge) {
        UI.post(() -> cb.onResult(data, error, challenge));
    }

    private static void deliverBytes(final BytesCallback cb, final byte[] data,
                                     final String error, final boolean challenge) {
        UI.post(() -> cb.onResult(data, error, challenge));
    }
}
