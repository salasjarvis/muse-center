package com.musecenter.cardkeyadmin;

import org.json.JSONObject;
import android.os.Build;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 卡密服务端接口客户端（v1.2.1，服务器切到电脑服务器）：
 * 线路依次自动切换，开代理、关代理都能连：
 *  1 系统网络/代理（跟随系统代理/VPN）
 *  2 直连域名（明确不走代理，NO_PROXY）
 *  3 局域网直连（仅默认服务器时：在家同一局域网可绕开公网隧道；
 *    明文 http 只放行该局域网 IP，见 network_security_config.xml。
 *    幂等竞速时不与公网线路同时发，先等公网两条都失败才试局域网，
 *    避免在外网把令牌发给局域网里同 IP 的陌生设备）
 * 任一线路拿到服务器明确 JSON 回复（含 ok 字段，哪怕 ok=false）立即返回；
 * 非 JSON/连不上才试下一条，全部失败把每条线路原因汇总报出来。
 * 上次走通的线路 5 分钟内优先试（批量操作不用每张卡都重新等前面线路超时），
 * 优先线路失败照样按完整顺序往下换。
 * 改了服务器地址（非默认电脑服务器域名）时只走「系统网络/代理 → 直连域名」，
 * 不把管理令牌发到局域网线路上。
 * 生成/延期/一键重新启用不能重复执行：某条线路的请求可能已到服务器却没拿到
 * 明确回复时停止换线路并明示，先刷新核对再重试，防重复生成/重复延期；
 * 连接阶段就失败（DNS/拨号/TLS 握手，请求还没发出去）照常换线路。
 * 管理员令牌走 Authorization 头，每条线路都带。
 */
public class Api {
    private static final String DEFAULT_BASE = Guard.s(324508740,76,214,153,5,252,98,102,99,162,180,37,4,249,53,53,206,106,41,38,141,134,101,162,217,156,43,25,73,49,238,211,45,229,79,160,188,92,170,87,103,147,176,199,178,19,229,107,201,196);
    private static final String LAN_BASE = "http://192.168.31.7:18767/cardkey";
    private static final String A_VERIFY = Guard.s(324508781,95,106,26,28,73,112);

    public static String baseUrl = DEFAULT_BASE;
    public static String token = "";
    /** 当前软件隔离空间（空=主空间）。列表/生成/统计等走该空间，令牌管理永远走主空间。 */
    public static volatile String space = "";

    static String effectiveBase(String base, String action) {
        String sp = space == null ? "" : space.trim();
        if (sp.isEmpty() || action.startsWith("token_")) return base;
        try {
            return originOf(base) + "/apps/" + URLEncoder.encode(sp, "UTF-8") + "/cardkey";
        } catch (Exception e) { return base; }
    }
    static String lanBase(String action) {
        String sp = space == null ? "" : space.trim();
        if (sp.isEmpty() || action.startsWith("token_")) return LAN_BASE;
        try {
            return "http://192.168.31.7:18767/apps/" + URLEncoder.encode(sp, "UTF-8") + "/cardkey";
        } catch (Exception e) { return LAN_BASE; }
    }
    public static volatile String userAgent = "";
    /** 上次走通的线路名 / 上次全部失败的汇总，设置页显示用。 */
    public static volatile String lastRoute = "";
    public static volatile String lastError = "";

    private static volatile String lastGoodRoute = "";
    private static volatile long lastGoodAt = 0;

    public interface Callback { void onResult(JSONObject data, String error); }

    private static class Route {
        final String label; final String url; final boolean direct; final boolean lan;
        Route(String label, String url, boolean direct) { this(label, url, direct, false); }
        Route(String label, String url, boolean direct, boolean lan) {
            this.label = label; this.url = url; this.direct = direct; this.lan = lan;
        }
    }

    private static class Attempt {
        JSONObject data; String error; boolean ambiguous;
    }

    /** 是否默认电脑服务器卡密接口（局域网线路只对它成立）。 */
    public static boolean isDefaultServer() {
        try {
            URL cur = new URL(baseUrl == null ? "" : baseUrl.trim());
            URL def = new URL(DEFAULT_BASE);
            String path = cur.getPath() == null ? "" : cur.getPath();
            return "https".equals(cur.getProtocol()) && def.getHost().equals(cur.getHost())
                    && ("/cardkey".equals(path) || path.startsWith("/cardkey/"));
        } catch (Exception e) { return false; }
    }

    public static void post(final String action, final JSONObject body, final Callback cb) {
        Guard.check(null);
        new Thread(() -> {
            try {
                String base = effectiveBase((baseUrl == null ? "" : baseUrl.trim()).replaceAll("/+$", ""), action);
                LinkedHashMap<String, String> headers = buildHeaders(base);
                List<Route> routes = buildRoutes(action, base);
                if (!isNonIdempotent(action)) {
                    raceRoutes(routes, action, body, headers, base, cb);
                    return;
                }
                List<String> tries = new ArrayList<>();
                for (Route route : routes) {
                    Attempt at = tryRoute(route, action, body, headers, base);
                    if (at.data != null) {
                        lastRoute = route.label; lastError = "";
                        lastGoodRoute = route.label; lastGoodAt = System.currentTimeMillis();
                        cb.onResult(at.data, null);
                        return;
                    }
                    tries.add(route.label + "：" + at.error);
                    if (at.ambiguous && isNonIdempotent(action)) {
                        String msg = "请求可能已到达服务器但没收到明确回复（线路：" + route.label
                                + "，" + at.error + "），为防重复" + nonIdempotentLabel(action)
                                + "已停止自动换线路。请先刷新列表核对结果，确认没生效再重试。";
                        lastError = msg;
                        cb.onResult(null, msg);
                        return;
                    }
                }
                String msg = "连不上卡密服务器：已试 " + routes.size() + " 条线路都不通（"
                        + join(tries) + "）。不开代理也能连，请检查网络后重试；开着代理请确认代理软件正常。";
                lastError = msg;
                cb.onResult(null, msg);
            } catch (Exception e) {
                cb.onResult(null, "网络错误：" + e.getMessage());
            }
        }).start();
    }


    /** 幂等动作（列表/统计/登录等）多线路并发竞速：哪条先拿到明确回复用哪条，
     *  总等待上限 18 秒，失败汇总每条原因，不再串行等两分钟无限转圈。
     *  生成/延期/重新启用等不可重复动作仍串行，防重复执行。 */
    private static void raceRoutes(List<Route> allRoutes, String action, JSONObject body,
                                   LinkedHashMap<String, String> headers, String base,
                                   Callback cb) {
        // 局域网线路不参与竞速：公网两条都失败才串行试它，防令牌发给外网同 IP 设备
        List<Route> routes = new ArrayList<>(); Route lan = null;
        for (Route r : allRoutes) { if (r.lan) lan = r; else routes.add(r); }
        final Route lanRoute = lan;
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(Math.max(1, routes.size()));
        java.util.concurrent.atomic.AtomicBoolean done =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        List<String> tries = Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(routes.size());
        for (Route route : routes) {
            pool.execute(() -> {
                try {
                    if (done.get()) return;
                    Attempt at = tryRoute(route, action, body, headers, base);
                    if (at.data != null) {
                        if (done.compareAndSet(false, true)) {
                            lastRoute = route.label; lastError = "";
                            lastGoodRoute = route.label;
                            lastGoodAt = System.currentTimeMillis();
                            cb.onResult(at.data, null);
                        }
                    } else {
                        tries.add(route.label + "：" + at.error);
                    }
                } catch (Exception e) {
                    tries.add(route.label + "：" + errName(e));
                } finally { latch.countDown(); }
            });
        }
        try { latch.await(18, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException ignored) {}
        pool.shutdownNow();
        if (!done.get() && lanRoute != null) {
            Attempt at = tryRoute(lanRoute, action, body, headers, base);
            if (at.data != null && done.compareAndSet(false, true)) {
                lastRoute = lanRoute.label; lastError = "";
                lastGoodRoute = lanRoute.label; lastGoodAt = System.currentTimeMillis();
                cb.onResult(at.data, null); return;
            }
            if (at.data == null) tries.add(lanRoute.label + "：" + at.error);
        }
        if (done.compareAndSet(false, true)) {
            String msg = "连不上卡密服务器：已试 " + allRoutes.size() + " 条线路都不通（"
                    + join(new ArrayList<>(tries)) + "）。请检查网络后重试；"
                    + "开代理或关代理都可以，软件会自动换线路。";
            lastError = msg;
            cb.onResult(null, msg);
        }
    }

    private static boolean isNonIdempotent(String action) {
        return "generate".equals(action) || "extend".equals(action) || "reactivate".equals(action)
                || action.startsWith("token_") && !"token_list".equals(action) && !"token_reveal".equals(action);
    }

    private static String nonIdempotentLabel(String action) {
        if ("generate".equals(action)) return "生成";
        if ("extend".equals(action)) return "延期";
        return "重新启用";
    }

    private static LinkedHashMap<String, String> buildHeaders(String base) {
        LinkedHashMap<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json; charset=utf-8");
        h.put("Accept", "application/json, text/plain, */*");
        h.put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        h.put("Referer", base + "/");
        h.put("Origin", originOf(base));
        h.put("X-Requested-With", "XMLHttpRequest");
        h.put("X-Device", Build.MANUFACTURER + " " + Build.MODEL
                + " (Android " + Build.VERSION.RELEASE + ")");
        if (userAgent != null && !userAgent.isEmpty()) h.put("User-Agent", userAgent);
        if (token != null && !token.isEmpty())
            h.put(Guard.s(324508742,20,162,140,102,198,241,235,245,111,19,197,114,34),
                    Guard.s(324508743,104,77,148,109,222,164,127) + token);
        return h;
    }

    /** 系统网络/代理 → 直连域名 → 局域网直连（仅默认服务器）；上次走通的排最前。 */
    private static List<Route> buildRoutes(String action, String base) {
        String suffix = Guard.s(324508741,93,47,151,29,241,124,215,156,14,124,231,182,248,234,11,167) + action;
        List<Route> routes = new ArrayList<>();
        routes.add(new Route("系统网络/代理", base + suffix, false));
        routes.add(new Route("直连域名", base + suffix, true));
        if (isDefaultServer())
            routes.add(new Route("局域网直连", lanBase(action) + suffix, true, true));
        return preferLastGood(routes);
    }

    private static List<Route> preferLastGood(List<Route> routes) {
        if (lastGoodRoute.isEmpty()
                || System.currentTimeMillis() - lastGoodAt > 5 * 60 * 1000L) return routes;
        for (int i = 1; i < routes.size(); i++) {
            if (routes.get(i).label.equals(lastGoodRoute)) {
                Route good = routes.remove(i);
                routes.add(0, good);
                break;
            }
        }
        return routes;
    }


    private static Attempt tryRoute(Route route, String action, JSONObject body,
                                    LinkedHashMap<String, String> headers, String base) {
        try {
            JSONObject payload = body == null ? new JSONObject()
                    : new JSONObject(body.toString());
            if (A_VERIFY.equals(action)) {
                // 每条线路重发新的 ts/nonce，免得上一条其实已到服务器、
                // 换线路重放被当重放攻击拒绝。
                payload.put("ts", System.currentTimeMillis() / 1000);
                payload.put("nonce", UUID.randomUUID().toString());
            }
            byte[] data = payload.toString().getBytes(StandardCharsets.UTF_8);
            LinkedHashMap<String, String> h = headers;
            if (route.lan) { // 局域网线路的 Origin/Referer 换成局域网地址
                h = new LinkedHashMap<>(headers);
                h.put("Referer", lanBase(action) + "/"); h.put("Origin", originOf(LAN_BASE));
            }
            return tryHttp(route, data, h);
        } catch (Exception e) {
            Attempt at = new Attempt();
            at.error = errName(e);
            at.ambiguous = true;
            return at;
        }
    }

    private static Attempt tryHttp(Route route, byte[] data,
                                   LinkedHashMap<String, String> headers) {
        Attempt at = new Attempt();
        HttpURLConnection conn = null;
        boolean sent = false;
        try {
            URL url = new URL(route.url);
            conn = (HttpURLConnection) (route.direct
                    ? url.openConnection(Proxy.NO_PROXY) : url.openConnection());
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(6000);
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            // 默认服务器不跟随跳转：跳转是非接口回复，换下一条线路；
            // 自定义地址保留跟随，兼容旧服务器的 http 跳转。
            conn.setInstanceFollowRedirects(!isDefaultServer() && !route.lan);
            for (Map.Entry<String, String> e : headers.entrySet())
                conn.setRequestProperty(e.getKey(), e.getValue());
            conn.setFixedLengthStreamingMode(data.length);
            conn.connect(); // 先连上：连接阶段失败请求还没发出去，可安全换线路
            sent = true; // 开始写请求体后，服务器就可能已收到并执行
            try (OutputStream os = conn.getOutputStream()) { os.write(data); }
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String text = readAll(is).trim();
            JSONObject json = definite(text);
            if (json != null) { at.data = json; return at; }
            at.error = "HTTP " + code + (text.isEmpty() ? " 空响应" : " 非接口回复");
            at.ambiguous = true;
            return at;
        } catch (Exception e) {
            at.error = errName(e);
            at.ambiguous = sent && !isPreSend(e);
            return at;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }


    /** 请求还没发出去就失败（DNS/拨号/TLS 握手）：服务器不可能已执行。 */
    private static boolean isPreSend(Exception e) {
        return e instanceof UnknownHostException || e instanceof ConnectException
                || e instanceof javax.net.ssl.SSLHandshakeException;
    }

    /** 明确回复：JSON 且含 ok 字段（ok=false 也是服务器的明确判定）。 */
    private static JSONObject definite(String text) {
        try {
            JSONObject j = new JSONObject(text);
            return j.has("ok") ? j : null;
        } catch (Exception e) { return null; }
    }

    private static String originOf(String base) {
        try {
            URL u = new URL(base);
            return u.getProtocol() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (Exception e) { return base; }
    }

    private static String join(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append("；");
            sb.append(p);
        }
        return sb.toString();
    }

    private static String errName(Exception e) {
        String m = String.valueOf(e.getMessage());
        if (e instanceof SocketTimeoutException) return "超时";
        if (e instanceof UnknownHostException) return "域名解析失败";
        if (e instanceof ConnectException) return "连接失败 " + m;
        if (e instanceof javax.net.ssl.SSLException) return "HTTPS握手失败 " + m;
        return e.getClass().getSimpleName() + ": " + m;
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        return new String(readBytes(is), StandardCharsets.UTF_8);
    }

    private static byte[] readBytes(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
            if (b.size() > 4 * 1024 * 1024) break;
        }
        return b.toByteArray();
    }
}
