package com.musecenter.musedashboard;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Native-protocol Muse chat: HTTPS credential fetch + Noise XX over
 * WebSocket, mirroring protocol_muse.rs from the Apache-2.0 "diehao"
 * project (fetch_gateway_creds, connect_muse_noise, encrypt_noise_request,
 * read_next_event, send_on_connected_muse, process_muse_event_line).
 *
 * <p>Deliberate simplifications versus the reference: main session only (no
 * session_id), generated media/files are collected from events and fetched
 * via the daemon fs endpoints, no history-recovery
 * polling, and approvals are never auto-approved — a pending approval throws
 * {@link NeedsApprovalException} so the caller can fall back to the isolated
 * WebView page where the user decides.
 *
 * <p>The cookie is used in memory only: never written to disk, never logged,
 * never included in exception messages. Gateway tokens travel in the
 * WebSocket query string exactly like the reference; URLs are likewise kept
 * out of exception messages.
 *
 * <p>Timeouts: each connect/handshake step 15s, streaming idle 180s, total
 * 15 minutes. {@link #chat} blocks; call it off the UI thread. onText and
 * onStatus are invoked on the calling thread; onMedia for daemon files is
 * invoked from a single bounded media worker so downloads never stall the
 * streaming loop, so callbacks must be thread-safe.
 *
 * <p>Execution binding: subscribe-stream events are quarantined until this
 * turn is bound by node_id / prompt echo on message.user, or by an event on
 * the request-specific /chat/stream. Foreign executions are then dropped
 * (including their media, approvals and settle signals) instead of being
 * merged into this reply. A single-candidate grace fallback preserves
 * servers that echo no binding fields at all; multiple unbound candidates
 * are never merged.
 */
public final class MuseNativeChat {

    public interface Callback {
        /** Human-readable progress, e.g. connecting / thinking / tool use. */
        void onStatus(String status);
        /** Full reply text so far (throttled while streaming, final on return). */
        void onText(String fullText);
        /** Generated media/files: [{kind,name,mime,url?,data?(base64),error?}] */
        default void onMedia(JSONArray media) {}
    }

    /** Cooperative cancellation handle; cancelling closes the session. */
    public static final class Cancellation {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile Session session;
        public void cancel() {
            cancelled.set(true);
            Session s = session;
            if (s != null) s.ws.close();
        }
        public boolean isCancelled() { return cancelled.get(); }
        void attach(Session s) {
            session = s;
            if (cancelled.get()) s.ws.close();
        }
        void detach(Session s) { if (session == s) session = null; }
    }

    public static final class CancelledException extends Exception {
        CancelledException() { super("已取消"); }
    }

    /** A tool/egress approval is waiting; caller should fall back to the isolated page. */
    public static final class NeedsApprovalException extends Exception {
        public final String approvalId;
        NeedsApprovalException(String approvalId, String detail) {
            super("需要审批，请回退隔离页处理（未自动批准）"
                    + (detail == null || detail.isEmpty() ? "" : "：" + detail));
            this.approvalId = approvalId;
        }
    }

    private static final String ORIGIN = "https://muse.ai";
    private static final String DEFAULT_WS = "wss://hatch.metaaivm.com/v1/noise";
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final long IDLE_TIMEOUT_MS = 180_000L;
    private static final long TOTAL_TIMEOUT_MS = 15L * 60_000L;
    private static final int MAX_NOISE_CHUNK = 60_000;
    private static final long SERVICE_DAEMON = 0L;
    private static final long SERVICE_SENTINEL = 1L;
    private static final SecureRandom RNG = new SecureRandom();
    // Binding quarantine / media bounds (see class doc).
    private static final long BIND_GRACE_MS = 12_000L;
    private static final long BIND_AMBIGUOUS_MS = 45_000L;
    private static final int MAX_PENDING_UNBOUND = 600;
    private static final int MAX_PENDING_UNBOUND_BYTES = 4 * 1024 * 1024;
    private static final int MAX_MEDIA_CANDIDATES = 24;
    private static final long MAX_MEDIA_TOTAL_BYTES = 64L * 1024 * 1024;
    private static final int MAX_MEDIA_ATTEMPTS_MID = 3;

    private MuseNativeChat() {}

    // 连接复用：缓存 lease/token 凭据（仅本槽位进程内存，8 分钟），
    // 重复发送跳过 wake/lease/token 三步；连接被拒时立即失效换新凭据重试。
    private static Creds cachedCreds;
    private static String cachedKey;
    private static long cachedAt;
    private static final long CREDS_TTL_MS = 8L * 60_000L;

    private static String credsKey(Ctx ctx) {
        return Integer.toHexString((ctx.cookie + "|" + ctx.proxy).hashCode());
    }

    private static synchronized Creds cachedCreds(Ctx ctx) {
        if (cachedCreds != null && credsKey(ctx).equals(cachedKey)
                && System.currentTimeMillis() - cachedAt < CREDS_TTL_MS) {
            return cachedCreds;
        }
        return null;
    }

    private static synchronized void storeCreds(Ctx ctx, Creds c) {
        cachedCreds = c; cachedKey = credsKey(ctx); cachedAt = System.currentTimeMillis();
    }

    private static synchronized void invalidateCreds() {
        cachedCreds = null; cachedKey = null; cachedAt = 0;
    }

    /**
     * Sends one prompt to the account's main Muse session and streams the
     * reply through {@code cb}. Returns when the reply settles.
     *
     * @param cookie Cookie header value for muse.ai (memory only)
     * @param proxy  proxy string as accepted by {@link WsClient}, or null
     * @param ua     User-Agent to present, or null for a default
     * @param lang   Accept-Language to present, or null for a default
     */
    public static void chat(String cookie, String proxy, String ua, String lang,
                            String prompt, Callback cb) throws Exception {
        chat(cookie, proxy, ua, lang, prompt, cb, null);
    }

    public static void chat(String cookie, String proxy, String ua, String lang,
                            String prompt, Callback cb,
                            Cancellation cancellation) throws Exception {
        if (cookie == null || cookie.trim().isEmpty()) {
            throw new Exception("缺少 Muse 登录 Cookie，请回退隔离页");
        }
        if (prompt == null || prompt.trim().isEmpty()) {
            throw new Exception("消息为空");
        }
        long totalDeadline = System.currentTimeMillis() + TOTAL_TIMEOUT_MS;
        Ctx ctx = new Ctx(cookie.trim(), proxy, ua, lang, cb, cancellation);
        checkCancelled(ctx);

        Creds creds = cachedCreds(ctx);
        if (creds != null) {
            status(ctx, "复用已建立连接凭据…");
        } else {
            status(ctx, "正在唤醒 Muse…");
            creds = fetchGatewayCreds(ctx, totalDeadline);
            storeCreds(ctx, creds);
        }

        Session session = null;
        Exception lastError = null;
        // Mirrors the reference: up to 3 attempts, fresh lease/token each
        // retry (a stale lease/token is the usual upgrade-refusal cause),
        // attempt 2+ goes to the default gateway host.
        for (int attempt = 0; attempt < 3 && session == null; attempt++) {
            checkCancelled(ctx);
            try {
                if (attempt > 0) {
                    status(ctx, "连接被拒，换新凭据重试（第" + (attempt + 1) + "次）…");
                    Thread.sleep(800);
                    invalidateCreds();
                    creds = fetchGatewayCreds(ctx, totalDeadline);
                    storeCreds(ctx, creds);
                }
                session = connectNoise(ctx, creds, attempt > 0);
            } catch (NeedsApprovalException | CancelledException e) {
                throw e;
            } catch (Exception e) {
                if (ctx.isCancelled()) throw new CancelledException();
                lastError = e;
                if (System.currentTimeMillis() >= totalDeadline) break;
                // Hard auth failures will not heal by retrying.
                String m = e.getMessage() == null ? "" : e.getMessage();
                if (m.contains("登录已过期") || m.contains("CVM")
                        || m.contains("机密")) break;
            }
        }
        if (session == null && lastError instanceof WsClient.UpgradeRejected) {
            int code = ((WsClient.UpgradeRejected) lastError).code;
            String hint = code == 401 || code == 403
                    ? "网关拒绝凭据（HTTP " + code + "）：该号登录/lease 可能失效，请点隔离页打开确认登录后重试"
                    : code == 404
                    ? "网关找不到该号 VM（HTTP 404）：VM 可能未就绪，稍后重试或点隔离页唤醒"
                    : code == 429
                    ? "网关限流（HTTP 429）：稍后再发"
                    : code >= 500
                    ? "网关暂时异常（HTTP " + code + "）：稍后重试"
                    : "网关拒绝连接（HTTP " + code + "）";
            if (ctx.proxy != null && !ctx.proxy.trim().isEmpty()) {
                hint += "；该号配了代理，也可能是代理出口被拦";
            }
            throw new Exception(hint + "。原始错误：" + lastError.getMessage(), lastError);
        }
        if (session == null) {
            throw lastError != null ? lastError
                    : new Exception("Muse 网关连接失败，请回退隔离页");
        }

        if (ctx.cancellation != null) ctx.cancellation.attach(session);
        try {
            checkCancelled(ctx);
            runChat(ctx, session, prompt, totalDeadline);
        } finally {
            if (ctx.cancellation != null) ctx.cancellation.detach(session);
            session.ws.close();
        }
    }

    // ------------------------------------------------------------- run / loop

    private static void runChat(Ctx ctx, Session session, String prompt,
                                long totalDeadline) throws Exception {
        // /chat/subscribe on stream 1, delta_stream on.
        JSONObject sub = new JSONObject();
        sub.put("delta_stream", true);
        session.sendRequest(1, SERVICE_DAEMON, "POST", "/chat/subscribe",
                sub.toString().getBytes(StandardCharsets.UTF_8));
        session.awaitSubscribeAck(1200);

        // Baseline approvals that already existed before this prompt, so a
        // stale pending approval does not block an unrelated reply.
        Set<String> baselineApprovals = fetchPendingApprovalIds(session);

        String nodeId = UUID.randomUUID().toString();
        JSONArray items = new JSONArray();
        JSONObject textItem = new JSONObject();
        textItem.put("type", "text");
        textItem.put("text", prompt);
        items.put(textItem);
        JSONObject chatJson = new JSONObject();
        chatJson.put("items", items);
        chatJson.put("node_id", nodeId);
        chatJson.put("capabilities", new JSONArray().put("delta_stream"));
        long chatStreamId = session.allocStreamId();

        StreamState st = new StreamState();
        st.nodeId = nodeId;
        st.promptText = prompt;
        st.chatStreamId = chatStreamId;
        st.sentAt = System.currentTimeMillis();
        st.lastMeaningfulAt = st.sentAt;
        // One media worker per turn: daemon-file downloads are serialised
        // (rate limit) and never run on the streaming thread.
        ExecutorService mediaExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "muse-media-download");
            t.setDaemon(true);
            return t;
        });
        st.mediaExec = mediaExec;
        long settleDeadline = 0;
        try {
            // Anything the subscribe stream delivered before our prompt was
            // sent belongs to another turn / history replay. Discarding it
            // here is the first crosstalk barrier; execution binding below
            // is the second.
            session.discardQueuedLines();
            checkCancelled(ctx);
            session.sendRequest(chatStreamId, SERVICE_DAEMON, "POST", "/chat/stream",
                    chatJson.toString().getBytes(StandardCharsets.UTF_8));
            status(ctx, "已发送，等待回复…");

            while (true) {
                checkCancelled(ctx);
                long now = System.currentTimeMillis();
                if (now >= totalDeadline) {
                    if (!st.text.toString().trim().isEmpty()) break;
                    throw new Exception("Muse 回复总时长超时（15 分钟），请回退隔离页查看");
                }

                boolean checkApproval = false;
                Session.Line line;
                while ((line = session.lines.poll()) != null) {
                    if (processLine(ctx, st, line)) checkApproval = true;
                }
                if (checkBindFallback(ctx, st, false)) checkApproval = true;
                // Realtime: url/data media sync immediately; daemon files
                // are scheduled on the media worker, not fetched here.
                emitReadyMedia(ctx, session, st, false);
                if (st.settleDelayMs > 0) {
                    settleDeadline = System.currentTimeMillis() + st.settleDelayMs;
                    st.settleDelayMs = 0;
                }
                if (st.clearSettle) {
                    settleDeadline = 0;
                    st.clearSettle = false;
                }
                if (checkApproval || st.approvalSignal) {
                    Approval pending = fetchPendingApproval(session, baselineApprovals, st);
                    if (st.approvalCheckDeferred) {
                        // Media worker owns the session; retry next loop
                        // instead of blocking text sync on the session lock.
                        st.approvalSignal = true;
                    } else {
                        st.approvalSignal = false;
                        if (pending != null) {
                            throw new NeedsApprovalException(pending.id, pending.title);
                        }
                        if (st.unmatchedApprovalSignal) {
                            st.unmatchedApprovalSignal = false;
                            throw new NeedsApprovalException(null,
                                    "服务端等待审批但未查到审批单");
                        }
                        // Lines may have queued during the approvals call.
                        continue;
                    }
                }

                now = System.currentTimeMillis();
                if (settleDeadline > 0 && now >= settleDeadline) {
                    if (st.mediaPending && mediaCandidateCount(st) == 0
                            && st.mediaInFlight.get() == 0
                            && now - st.mediaWaitStart < 90_000L) {
                        status(ctx, "生成中，等待文件…");
                        settleDeadline = now + 8000;
                        continue;
                    }
                    Approval pending = fetchPendingApproval(session, baselineApprovals, st);
                    if (st.approvalCheckDeferred) {
                        settleDeadline = now + 1000;
                        continue;
                    }
                    if (pending != null) {
                        throw new NeedsApprovalException(pending.id, pending.title);
                    }
                    if (!st.text.toString().trim().isEmpty()) break;
                    // Media-only reply: hand over to the final media pass
                    // instead of waiting for the idle timeout.
                    if (mediaEmittedCount(st) > 0
                            || mediaCandidateCount(st) > 0) break;
                    if (st.mediaPending
                            && now - st.mediaWaitStart >= 90_000L) break;
                    settleDeadline = 0;
                }
                if (now - st.lastMeaningfulAt >= IDLE_TIMEOUT_MS
                        && st.mediaInFlight.get() == 0) {
                    if (st.sawMessageDone && !st.text.toString().trim().isEmpty()) break;
                    throw new Exception("Muse 回复空闲超时（180 秒无进展），请回退隔离页查看");
                }

                long readDeadline = Math.min(
                        now + (mediaCandidateCount(st) > 0 ? 700 : 2500), totalDeadline);
                readDeadline = Math.min(readDeadline,
                        st.lastMeaningfulAt + IDLE_TIMEOUT_MS);
                if (settleDeadline > 0) readDeadline = Math.min(readDeadline, settleDeadline);
                if (st.approvalSignal) readDeadline = Math.min(readDeadline, now + 300);
                Event ev;
                if (!session.ioLock.tryLock()) {
                    // Media worker is reading the session and queueing any
                    // interleaved stream lines; drain them next loop.
                    Thread.sleep(40);
                    continue;
                }
                try {
                    ev = session.readEvent(readDeadline);
                } catch (WsClient.Timeout e) {
                    continue;
                } catch (IOException e) {
                    if (ctx.isCancelled()) throw new CancelledException();
                    throw e;
                } finally {
                    session.ioLock.unlock();
                }
                if (ev.kind == Event.RESET) {
                    if (ev.streamId == chatStreamId || ev.streamId == 1) {
                        if (st.sawMessageDone && !st.text.toString().trim().isEmpty()) break;
                        throw new Exception("Muse 连接被重置（" + ev.status + "）"
                                + (ev.reason.isEmpty() ? "" : "：" + ev.reason)
                                + "，请回退隔离页");
                    }
                    continue;
                }
                if (ev.streamId == chatStreamId && ev.kind == Event.RESPONSE
                        && (ev.status < 200 || ev.status >= 300)) {
                    throw new Exception("Muse /chat/stream 返回 HTTP " + ev.status
                            + snippet(ev.body) + "，请回退隔离页");
                }
                if (ev.streamId == 1 && ev.kind == Event.RESPONSE
                        && (ev.status < 200 || ev.status >= 300)) {
                    throw new Exception("Muse /chat/subscribe 返回 HTTP " + ev.status
                            + snippet(ev.body) + "，请回退隔离页");
                }
                if (ev.body.length > 0) {
                    session.pushBytes(ev.streamId, ev.body, ev.endBody);
                } else if (ev.endBody) {
                    session.pushBytes(ev.streamId, ev.body, true);
                    if (ev.streamId == chatStreamId) st.chatStreamEnded = true;
                }
            }

            // Drain queued lines so late media events are collected too,
            // then resolve the binding quarantine one last time: a single
            // candidate is adopted, multiple candidates are dropped rather
            // than merged into this reply.
            Session.Line queued;
            while ((queued = session.lines.poll()) != null) {
                try { processLine(ctx, st, queued); } catch (Exception ignored) {}
            }
            try { checkBindFallback(ctx, st, true); } catch (Exception ignored) {}
            finishMedia(ctx, session, st, totalDeadline);
            String finalText = st.text.toString();
            if (finalText.trim().isEmpty() && mediaEmittedCount(st) == 0) {
                throw new Exception("Muse 未返回文本内容，请回退隔离页查看");
            }
            if (finalText.trim().isEmpty()) finalText = "生成内容在这里：";
            if (ctx.cb != null) ctx.cb.onText(finalText);
            status(ctx, "回复完成");
        } finally {
            // Orphan cleanup: no media callback may fire after this turn
            // returns/throws, and a download still blocked on the session
            // is unblocked by closing it (chat() closes it again).
            st.cancelled = true;
            mediaExec.shutdownNow();
            if (st.mediaInFlight.get() > 0) session.ws.close();
            try {
                mediaExec.awaitTermination(300, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void checkCancelled(Ctx ctx) throws CancelledException {
        if (ctx.isCancelled()) throw new CancelledException();
    }

    /** Binds this turn to an execution and replays quarantined lines. */
    private static boolean bindExecution(Ctx ctx, StreamState st,
                                         String exec, String origin)
            throws Exception {
        if (exec != null) {
            if (st.ignoredExecutions.contains(exec)) return false;
            if (st.executionId != null && !st.executionId.equals(exec)) {
                st.ignoredExecutions.add(exec);
                return false;
            }
            st.executionId = exec;
        }
        if (origin != null && st.originId == null) st.originId = origin;
        if (st.bound) return false;
        st.bound = true;
        st.candidateExecs.clear();
        st.suspectUserExecs.clear();
        boolean approval = false;
        java.util.List<Session.Line> replay =
                new ArrayList<Session.Line>(st.pendingUnbound);
        st.pendingUnbound.clear();
        st.pendingUnboundBytes = 0;
        st.firstPendingAt = 0;
        for (Session.Line l : replay) {
            if (processLine(ctx, st, l)) approval = true;
        }
        return approval;
    }

    private static void quarantine(StreamState st, Session.Line line, String exec) {
        if (exec != null) st.candidateExecs.add(exec);
        if (st.pendingUnbound.size() >= MAX_PENDING_UNBOUND
                || st.pendingUnboundBytes + line.text.length()
                        > MAX_PENDING_UNBOUND_BYTES) {
            st.pendingOverflow = true;
            return;
        }
        if (st.pendingUnbound.isEmpty()) {
            st.firstPendingAt = System.currentTimeMillis();
        }
        st.pendingUnbound.add(line);
        st.pendingUnboundBytes += line.text.length();
        st.lastMeaningfulAt = System.currentTimeMillis();
    }

    /**
     * Grace fallback for servers that echo no binding fields: adopt only a
     * single candidate execution (or no-exec events); never merge several.
     * force=true at turn end drops ambiguous leftovers instead of waiting.
     */
    private static boolean checkBindFallback(Ctx ctx, StreamState st, boolean force)
            throws Exception {
        if (st.bound || st.pendingUnbound.isEmpty()) return false;
        long age = System.currentTimeMillis() - st.firstPendingAt;
        if (!force && age < BIND_GRACE_MS) return false;
        Set<String> candidates = new HashSet<String>(st.candidateExecs);
        candidates.removeAll(st.ignoredExecutions);
        if (candidates.size() <= 1) {
            String only = candidates.isEmpty() ? null : candidates.iterator().next();
            if (only == null) st.boundFallback = true;
            if (st.pendingOverflow) {
                status(ctx, "绑定延迟且回复过长，部分内容可能缺失，可点隔离页查看");
            }
            return bindExecution(ctx, st, only, null);
        }
        if (force) {
            st.pendingUnbound.clear();
            st.pendingUnboundBytes = 0;
            st.candidateExecs.clear();
            st.suspectUserExecs.clear();
            st.boundFallback = true;
            st.rejectUnboundExec = true;
            st.bound = true;
            return false;
        }
        if (age > BIND_AMBIGUOUS_MS) {
            throw new Exception("同时有多路回复且无法绑定执行ID，为防串话已停止，"
                    + "请回退隔离页查看");
        }
        return false;
    }

    // ---------------------------------------------------------- event parsing

    private static final class StreamState {
        final StringBuilder text = new StringBuilder();
        String nodeId = "";
        String promptText = "";
        long chatStreamId;
        long sentAt;
        volatile long lastMeaningfulAt;
        String executionId;
        String originId;
        boolean bound;
        boolean boundFallback;
        boolean rejectUnboundExec;
        final Set<String> ignoredExecutions = new HashSet<String>();
        final Set<String> ignoredOrigins = new HashSet<String>();
        final Set<String> candidateExecs = new HashSet<String>();
        final Set<String> suspectUserExecs = new HashSet<String>();
        final ArrayDeque<Session.Line> pendingUnbound = new ArrayDeque<Session.Line>();
        int pendingUnboundBytes;
        long firstPendingAt;
        boolean pendingOverflow;
        boolean curMsgHasText;
        boolean needParagraphSep;
        boolean sawMessageDone;
        boolean segmentDone;
        boolean chatStreamEnded;
        String lastActivity = "";
        long activeSubagents;
        long settleDelayMs;
        boolean clearSettle;
        boolean approvalSignal;
        boolean unmatchedApprovalSignal;
        boolean approvalCheckDeferred;
        long lastEmitAt;
        String lastStatusSent = "";
        int collectBudget;
        // Media state is touched by the streaming thread (collect) and the
        // media worker (fetch/emit); all of it is guarded by mediaLock.
        final Object mediaLock = new Object();
        final LinkedHashMap<String, JSONObject> mediaCands =
                new LinkedHashMap<String, JSONObject>();
        final Set<String> mediaEmitted = new HashSet<String>();
        final Set<String> mediaInFlightKeys = new HashSet<String>();
        final AtomicInteger mediaInFlight = new AtomicInteger(0);
        final java.util.HashMap<String, Long> mediaTryAt =
                new java.util.HashMap<String, Long>();
        final java.util.HashMap<String, Integer> mediaAttempts =
                new java.util.HashMap<String, Integer>();
        long mediaEmittedBytes;
        ExecutorService mediaExec;
        volatile boolean cancelled;
        volatile boolean mediaCancelled;
        boolean mediaPending;
        long mediaWaitStart;
    }

    /**
     * Handles one subscribe/chat JSON line. Returns true when pending
     * approvals should be checked (approval activity / pending work).
     * Unbound subscribe events are quarantined (see class doc).
     */
    private static boolean processLine(Ctx ctx, StreamState st, Session.Line lineObj)
            throws Exception {
        JSONObject ev;
        try {
            ev = new JSONObject(lineObj.text);
        } catch (Exception e) {
            return false;
        }
        String name = field(ev, "event");
        if (name == null) name = field(ev, "event_name");
        if (name == null) name = "";
        String low = name.toLowerCase(Locale.US);
        JSONObject payload = ev.optJSONObject("payload");
        if (payload == null) payload = new JSONObject();
        boolean subagent = isSubagent(ev, payload);
        boolean fromChatStream = lineObj.streamId == st.chatStreamId
                && st.chatStreamId != 0;
        String exec = bindingExecutionId(ev, subagent);
        String origin = originId(ev);

        if ("message.user".equals(name) && !subagent) {
            String userText = userText(ev);
            boolean promptKnown = userText != null && !userText.trim().isEmpty();
            boolean promptMatch = promptKnown
                    && userText.trim().equals(st.promptText.trim());
            if (userMatches(ev, st.nodeId) || promptMatch || fromChatStream) {
                boolean approval = bindExecution(ctx, st, exec, origin);
                st.lastMeaningfulAt = System.currentTimeMillis();
                return approval;
            }
            if (promptKnown) {
                // Echoed prompt differs: definitely another turn. (The old
                // code also treated a missing echo as foreign, which could
                // blacklist our own execution and unbind the whole reply.)
                if (exec != null) st.ignoredExecutions.add(exec);
                if (origin != null) st.ignoredOrigins.add(origin);
                return false;
            }
            if (st.bound) {
                if (exec != null && st.executionId != null
                        && !exec.equals(st.executionId)) {
                    st.ignoredExecutions.add(exec);
                }
                return false;
            }
            if (exec != null) st.suspectUserExecs.add(exec);
            quarantine(st, lineObj, exec);
            return false;
        }
        if (exec != null && st.ignoredExecutions.contains(exec)) return false;
        if (!subagent && origin != null && st.ignoredOrigins.contains(origin)) {
            return false;
        }
        if (!st.bound) {
            if (fromChatStream && exec != null) {
                // Request-specific stream: trustworthy binding source.
                boolean approval = bindExecution(ctx, st, exec, origin);
                if (approval) st.approvalSignal = true;
            } else if (!fromChatStream) {
                quarantine(st, lineObj, exec);
                return false;
            }
            // fromChatStream without an execution id: process this line
            // only; subscribe events stay quarantined until bound.
        } else {
            if (st.rejectUnboundExec && exec != null) return false;
            if (st.boundFallback && st.executionId == null && exec != null
                    && !st.ignoredExecutions.contains(exec)) {
                // No-exec fallback adopted earlier; first execution id to
                // appear afterwards becomes the bound one for filtering.
                st.executionId = exec;
            }
            // Bound: foreign executions are dropped even for subagents
            // (root_message_execution_id is the root turn). Origin is not
            // applied to subagents, whose device id may legitimately vary.
            if (exec != null && st.executionId != null
                    && !exec.equals(st.executionId)) {
                return false;
            }
            if (!subagent && origin != null && st.originId != null
                    && !origin.equals(st.originId)) {
                return false;
            }
        }
        st.lastMeaningfulAt = System.currentTimeMillis();

        // Embedded approval object: never auto-approve.
        Approval embedded = embeddedApproval(ev, payload, st);
        if (embedded != null) {
            throw new NeedsApprovalException(embedded.id, embedded.title);
        }
        if (low.contains("approval") || low.contains("permission_request")) {
            return true;
        }
        // Generated media/files ride in event payloads (attachments, media
        // parts, sandbox paths, widgets); collect before text handling so
        // subagent-generated files are not dropped either.
        st.collectBudget = 4000;
        collectMedia(ev, 0, st, "", "", "", 50);
        JSONArray placeholders = payload.optJSONArray("placeholders");
        if (placeholders != null) {
            for (int i = 0; i < placeholders.length(); i++) {
                JSONObject ph = placeholders.optJSONObject(i);
                if (ph == null) continue;
                String ps = ph.optString("status", "").toLowerCase(Locale.US);
                if ((ph.has("resolved") && !ph.optBoolean("resolved", true))
                        || "pending".equals(ps) || "running".equals(ps)
                        || "generating".equals(ps) || "loading".equals(ps)) {
                    if (!st.mediaPending) st.mediaWaitStart = System.currentTimeMillis();
                    st.mediaPending = true;
                }
            }
        }

        if ("delta.message_start".equals(name)) {
            if (!subagent) { st.curMsgHasText = false; st.segmentDone = false; }
            st.clearSettle = true;
            return false;
        }
        if ("delta.text_append".equals(name)) {
            if (subagent) return false;
            String t = payload.optString("text", "");
            if (!t.isEmpty()) {
                st.segmentDone = false;
                if (st.needParagraphSep && st.text.toString().trim().length() > 0) {
                    if (!endsWith(st.text, "\n") && !t.startsWith("\n")) {
                        st.text.append("\n\n");
                    } else if (!endsWith(st.text, "\n\n") && !t.startsWith("\n")) {
                        st.text.append("\n");
                    }
                    st.needParagraphSep = false;
                }
                st.text.append(t);
                if (t.contains("正在生成") || t.contains("生成中")
                        || t.contains("渲染中") || t.contains("制作中")
                        || t.contains("生成好后") || t.contains("稍后发")) {
                    if (!st.mediaPending) st.mediaWaitStart = System.currentTimeMillis();
                    st.mediaPending = true;
                }
                st.curMsgHasText = true;
                st.clearSettle = true;
                long now = System.currentTimeMillis();
                if (ctx.cb != null && now - st.lastEmitAt >= 40) {
                    st.lastEmitAt = now;
                    ctx.cb.onText(st.text.toString());
                }
            }
            return false;
        }
        if ("agent.status".equals(name)) {
            String code = firstNonEmpty(
                    payload.optString("activity_code", ""),
                    payload.optString("status", ""),
                    payload.optString("state", ""),
                    payload.optString("phase", ""),
                    payload.optString("activity", "")).trim().toLowerCase(Locale.US);
            if (!subagent) {
                st.activeSubagents = payload.optLong("count",
                        payload.optLong("subagent_count", 0));
                st.lastActivity = code;
                String human = humanStatus(code);
                if (human != null && !human.equals(st.lastStatusSent)) {
                    st.lastStatusSent = human;
                    status(ctx, human);
                }
            }
            if (isApprovalActivity(code)) {
                st.clearSettle = true;
                return true;
            }
            if ("waiting_for_user".equals(code) || "waiting_input".equals(code)) {
                if (!st.sawMessageDone) {
                    st.clearSettle = true;
                    return true;
                }
                if (!st.text.toString().trim().isEmpty()) st.settleDelayMs = 2500;
                return false;
            }
            if (isActiveActivity(code) || st.activeSubagents > 0) {
                st.clearSettle = true;
                return false;
            }
            if (isIdleActivity(code) && st.activeSubagents == 0
                    && st.sawMessageDone && !st.text.toString().trim().isEmpty()) {
                st.settleDelayMs = 2500;
            }
            return false;
        }
        if ("delta.message_done".equals(name) || "message.assistant".equals(name)) {
            if (subagent) return false;
            boolean appended = false;
            if ("message.assistant".equals(name)) {
                String txt = firstNonEmpty(ev.optString("display_text", ""),
                        payload.optString("display_text", ""),
                        payload.optString("content", "")).trim();
                if (!txt.isEmpty() && !st.text.toString().contains(txt)) {
                    appendBubble(st, txt);
                    appended = true;
                }
            } else if (!st.curMsgHasText) {
                String msgText = transcriptAssistantText(payload);
                if (!msgText.trim().isEmpty()
                        && !msgText.trim().equals(st.text.toString().trim())) {
                    appendBubble(st, msgText);
                    appended = true;
                }
            }
            if (appended && ctx.cb != null) {
                st.lastEmitAt = System.currentTimeMillis();
                ctx.cb.onText(st.text.toString());
            }
            st.sawMessageDone = true;
            st.segmentDone = true;
            st.curMsgHasText = false;
            st.needParagraphSep = !st.text.toString().trim().isEmpty();
            boolean pendingWork = messageDoneHasPendingWork(payload)
                    || st.activeSubagents > 0 || isWaitingActivity(st.lastActivity);
            if (!pendingWork && (!st.text.toString().trim().isEmpty()
                    || mediaCandidateCount(st) > 0 || st.mediaPending)) {
                st.settleDelayMs = (isIdleActivity(st.lastActivity) || st.chatStreamEnded)
                        ? 2500 : 4500;
            }
            if (pendingWork) {
                String stop = firstNonEmpty(payload.optString("stop_reason", ""),
                        payload.optString("status", "")).toLowerCase(Locale.US);
                if (stop.contains("approv") || stop.contains("requires_action")) {
                    st.unmatchedApprovalSignal = true;
                }
                return true;
            }
            // Even a clean finish may hide a pending approval (reference
            // checks /approvals at settle time, which the loop also does).
            return false;
        }
        if (low.startsWith("tool.") || low.contains("tool_call") || low.contains("tool_use")) {
            st.segmentDone = false;
            st.clearSettle = true;
            if (!"正在使用工具…".equals(st.lastStatusSent)) {
                st.lastStatusSent = "正在使用工具…";
                status(ctx, "正在使用工具…");
            }
        }
        return false;
    }

    private static void appendBubble(StreamState st, String txt) {
        if (!st.text.toString().trim().isEmpty()) st.text.append("\n\n");
        st.text.append(txt);
    }

    private static boolean endsWith(StringBuilder sb, String suffix) {
        int n = sb.length(), m = suffix.length();
        return n >= m && sb.substring(n - m).equals(suffix);
    }

    private static String humanStatus(String code) {
        if (code.isEmpty() || isIdleActivity(code)) return null;
        if (code.contains("tool")) return "正在使用工具…";
        if (code.contains("subagent")) return "子任务处理中…";
        if (code.contains("think") || code.contains("reason")) return "思考中…";
        if (code.contains("respond") || code.contains("generat")
                || code.contains("writ") || code.contains("stream")) return "正在回复…";
        if (isApprovalActivity(code)) return "等待审批…";
        return "处理中（" + code + "）…";
    }

    private static boolean isIdleActivity(String code) {
        return code.isEmpty() || "idle".equals(code) || "ready".equals(code)
                || "done".equals(code) || "completed".equals(code)
                || "finished".equals(code) || "stopped".equals(code)
                || "error".equals(code) || "failed".equals(code)
                || "available".equals(code) || "standby".equals(code)
                || "online".equals(code) || "sleeping".equals(code)
                || "waiting_for_user".equals(code) || "waiting_input".equals(code);
    }

    private static boolean isWaitingActivity(String code) {
        return "waiting_for_subagents".equals(code) || "waiting_subagent".equals(code)
                || "running_tool".equals(code) || "executing".equals(code)
                || "tool_use".equals(code) || "tool_call".equals(code)
                || "subagent_running".equals(code);
    }

    private static boolean isActiveActivity(String code) {
        return !code.isEmpty() && !isIdleActivity(code);
    }

    private static boolean isApprovalActivity(String code) {
        String low = code.toLowerCase(Locale.US);
        return low.contains("approv") || low.contains("permission")
                || low.contains("consent") || low.contains("confirm")
                || low.contains("egress") || low.contains("requires_action")
                || low.contains("action_required");
    }

    private static boolean messageDoneHasPendingWork(JSONObject payload) {
        String stop = firstNonEmpty(payload.optString("stop_reason", ""),
                payload.optString("finish_reason", "")).trim().toLowerCase(Locale.US);
        if ("tool_use".equals(stop) || "tool_calls".equals(stop)
                || "requires_action".equals(stop) || "approval".equals(stop)) {
            return true;
        }
        String status = payload.optString("status", "").trim().toLowerCase(Locale.US);
        if ("waiting_approval".equals(status) || "pending_approval".equals(status)
                || "in_progress".equals(status) || "running".equals(status)) {
            return true;
        }
        JSONArray actions = payload.optJSONArray("actions");
        if (actions != null && actions.length() > 0) return true;
        if (!payload.optString("background_job_id", "").trim().isEmpty()
                || payload.optBoolean("is_background", false)) {
            return true;
        }
        JSONArray placeholders = payload.optJSONArray("placeholders");
        if (placeholders != null) {
            for (int i = 0; i < placeholders.length(); i++) {
                JSONObject p = placeholders.optJSONObject(i);
                if (p == null) continue;
                String ps = p.optString("status", "").trim().toLowerCase(Locale.US);
                if ((p.has("resolved") && !p.optBoolean("resolved", true))
                        || "pending".equals(ps) || "running".equals(ps)
                        || "in_progress".equals(ps) || "generating".equals(ps)
                        || "loading".equals(ps)) {
                    return true;
                }
            }
        }
        JSONObject transcript = parseTranscript(payload);
        if (transcript != null) {
            JSONArray msgs = transcript.optJSONArray("messages");
            if (msgs != null) {
                for (int i = msgs.length() - 1; i >= 0; i--) {
                    JSONObject m = msgs.optJSONObject(i);
                    if (m == null || !"assistant".equals(m.optString("role", ""))) continue;
                    JSONArray parts = m.optJSONArray("content");
                    if (parts != null) {
                        for (int j = 0; j < parts.length(); j++) {
                            JSONObject part = parts.optJSONObject(j);
                            if (part == null) continue;
                            String type = part.optString("type", "")
                                    .toLowerCase(Locale.US);
                            String ps = part.optString("status", "")
                                    .trim().toLowerCase(Locale.US);
                            if ("approval".equals(type) || "permission".equals(type)
                                    || "egress_approval".equals(type)) {
                                return true;
                            }
                            if ("tool_use".equals(type) || "tool_call".equals(type)
                                    || "sub_agent".equals(type)) {
                                boolean terminal = "completed".equals(ps)
                                        || "done".equals(ps) || "succeeded".equals(ps)
                                        || "success".equals(ps) || "failed".equals(ps)
                                        || "error".equals(ps) || "cancelled".equals(ps);
                                boolean explicitPending = "running".equals(ps)
                                        || "pending".equals(ps) || "in_progress".equals(ps);
                                if (explicitPending || (!part.has("result") && !terminal)) {
                                    return true;
                                }
                            }
                        }
                    }
                    break;
                }
            }
        }
        return false;
    }

    private static JSONObject parseTranscript(JSONObject payload) {
        JSONObject t = payload.optJSONObject("transcript");
        if (t != null) return t;
        String s = payload.optString("transcript", "");
        if (!s.isEmpty()) {
            try { return new JSONObject(s); } catch (Exception ignored) {}
        }
        return null;
    }

    private static String transcriptAssistantText(JSONObject payload) {
        JSONObject transcript = parseTranscript(payload);
        if (transcript == null) return "";
        JSONArray msgs = transcript.optJSONArray("messages");
        if (msgs == null) return "";
        int start = 0;
        for (int i = msgs.length() - 1; i >= 0; i--) {
            JSONObject m = msgs.optJSONObject(i);
            if (m != null && "user".equals(m.optString("role", ""))) {
                start = i + 1;
                break;
            }
        }
        StringBuilder out = new StringBuilder();
        for (int i = msgs.length() - 1; i >= start; i--) {
            JSONObject m = msgs.optJSONObject(i);
            if (m == null || !"assistant".equals(m.optString("role", ""))) continue;
            JSONArray parts = m.optJSONArray("content");
            if (parts != null) {
                for (int j = 0; j < parts.length(); j++) {
                    JSONObject part = parts.optJSONObject(j);
                    if (part != null) out.append(part.optString("text", ""));
                }
            }
            break;
        }
        return out.toString();
    }

    // ------------------------------------------------- generated media/files
    // Mirrors collect_muse_media_recursive / fetch_daemon_file_bytes from the
    // reference: media candidates hide in event payloads as attachment/media
    // parts, sandbox:// or workspace paths, markdown links, bracket tags and
    // base64 parts. Daemon paths are fetched over the same Noise session via
    // GET /fs/raw/<path>, POST /fs/read, GET /fs/thumbnail/<path>.

    private static final java.util.regex.Pattern P_SANDBOX =
            java.util.regex.Pattern.compile("sandbox://[^\\s<>\"'）)\\]]+");
    private static final java.util.regex.Pattern P_MD_LINK =
            java.util.regex.Pattern.compile("!?\\[([^\\]]*)\\]\\(([^)\\s]+)\\)");
    private static final java.util.regex.Pattern P_BRACKET =
            java.util.regex.Pattern.compile("\\[(image|video|audio|file):([^\\]]+)\\]",
                    java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern P_WS_PATH =
            java.util.regex.Pattern.compile(
                    "(?:/home/hatch/)?workspace/[^\\s<>\"'）)\\]]+\\.[A-Za-z0-9]{2,5}");
    private static final java.util.regex.Pattern P_HTTP =
            java.util.regex.Pattern.compile("https?://[^\\s<>\"'）)\\]]+");

    private static String mediaKindOf(String nameOrUrl, String mime, String hint) {
        String m = mime == null ? "" : mime.toLowerCase(Locale.US);
        if (m.contains("svg")) return "svg";
        if (m.startsWith("image/")) return "image";
        if (m.startsWith("video/")) return "video";
        if (m.startsWith("audio/")) return "audio";
        if (m.contains("html")) return "html";
        String u = nameOrUrl == null ? "" : nameOrUrl.toLowerCase(Locale.US);
        int q = u.indexOf('?'); if (q > 0) u = u.substring(0, q);
        if (u.endsWith(".svg")) return "svg";
        if (u.matches(".*\\.(png|jpe?g|gif|webp|bmp|avif)$")) return "image";
        if (u.matches(".*\\.(html?|xhtml)$")) return "html";
        if (u.matches(".*\\.(mp4|webm|mov|mkv|avi|m4v)$")) return "video";
        if (u.matches(".*\\.(mp3|wav|ogg|m4a|aac|flac|opus)$")) return "audio";
        if (u.matches(".*\\.(pdf|docx?|xlsx?|pptx?|md|txt|csv|json|xml)$")) return "document";
        if (u.matches(".*\\.(zip|rar|7z|tar|gz|apk)$")) return "archive";
        String h = hint == null ? "" : hint.toLowerCase(Locale.US);
        if (h.contains("image") || h.contains("media")) return "image";
        if (h.contains("video")) return "video";
        if (h.contains("audio")) return "audio";
        if (h.contains("html") || h.contains("widget") || h.contains("artifact")) return "html";
        return "file";
    }

    private static String mimeOf(String name, String kind) {
        String u = name == null ? "" : name.toLowerCase(Locale.US);
        if (u.endsWith(".png")) return "image/png";
        if (u.endsWith(".jpg") || u.endsWith(".jpeg")) return "image/jpeg";
        if (u.endsWith(".gif")) return "image/gif";
        if (u.endsWith(".webp")) return "image/webp";
        if (u.endsWith(".svg")) return "image/svg+xml";
        if (u.endsWith(".html") || u.endsWith(".htm")) return "text/html";
        if (u.endsWith(".mp4") || u.endsWith(".m4v")) return "video/mp4";
        if (u.endsWith(".webm")) return "video/webm";
        if (u.endsWith(".mov")) return "video/quicktime";
        if (u.endsWith(".mp3")) return "audio/mpeg";
        if (u.endsWith(".wav")) return "audio/wav";
        if (u.endsWith(".ogg") || u.endsWith(".opus")) return "audio/ogg";
        if (u.endsWith(".m4a")) return "audio/mp4";
        if (u.endsWith(".pdf")) return "application/pdf";
        if ("image".equals(kind)) return "image/png";
        if ("video".equals(kind)) return "video/mp4";
        if ("audio".equals(kind)) return "audio/mpeg";
        if ("html".equals(kind)) return "text/html";
        if ("svg".equals(kind)) return "image/svg+xml";
        return "application/octet-stream";
    }

    private static String baseName(String path) {
        String p = path == null ? "" : path;
        int q = p.indexOf('?'); if (q > 0) p = p.substring(0, q);
        int s = p.lastIndexOf('/');
        String n = s >= 0 ? p.substring(s + 1) : p;
        try { n = java.net.URLDecoder.decode(n, "UTF-8"); } catch (Exception ignored) {}
        return n.isEmpty() ? "生成文件" : n;
    }

    private static String normalizeDaemonPath(String raw) {
        if (raw == null) return null;
        String p = raw.trim();
        if (p.isEmpty() || p.length() > 4096 || p.contains("\\")) return null;
        if (p.startsWith("sandbox://")) p = p.substring(10);
        for (String marker : new String[]{"/fs/raw/", "fs/raw/", "/media/raw/", "media/raw/"}) {
            int i = p.indexOf(marker);
            if (i >= 0) { p = p.substring(i + marker.length()); break; }
        }
        int q = p.indexOf('?'); if (q > 0) p = p.substring(0, q);
        int h = p.indexOf('#'); if (h > 0) p = p.substring(0, h);
        if (p.startsWith("/home/hatch/workspace/")) p = "workspace/" + p.substring(22);
        else if (p.startsWith("/home/hatch/")) p = "workspace/" + p.substring(12);
        while (p.startsWith("/")) p = p.substring(1);
        if (p.isEmpty() || p.contains("..")) return null;
        if (p.toLowerCase(Locale.US).startsWith("workspace/user/files/")) return null;
        return p;
    }

    /**
     * Adds a media candidate under a priority cap. The old first-come cap
     * of 12 let thumbnails and workspace paths mentioned in tool output
     * occupy every slot, so the real generated file arriving later was
     * silently dropped. Now: explicit attachments/data and sandbox links
     * outrank text mentions and thumbnails, a full table evicts its
     * lowest-priority pending candidate, emitted candidates free their
     * slot (dedupe lives in mediaEmitted), and the same file seen as both
     * path and URL merges into one candidate.
     */
    private static void addCandidate(StreamState st, String sourceType, String value,
                                     String hintType, String hintName, String hintMime,
                                     String fallbackUrl, int prio) {
        if (value == null || value.trim().isEmpty()) return;
        value = value.trim();
        if ("data".equals(sourceType)
                && value.length() > 36 * 1024 * 1024) return; // >~27MB decoded
        String kind, name, mime = hintMime == null ? "" : hintMime;
        String key;
        if ("path".equals(sourceType)) {
            String rel = normalizeDaemonPath(value);
            if (rel == null) return;
            value = rel;
            kind = mediaKindOf(rel, mime, hintType);
            name = hintName != null && !hintName.trim().isEmpty()
                    ? hintName.trim() : baseName(rel);
            key = "path:" + rel;
        } else if ("url".equals(sourceType)) {
            kind = mediaKindOf(value, mime, hintType);
            name = hintName != null && !hintName.trim().isEmpty()
                    ? hintName.trim() : baseName(value);
            key = "url:" + value;
        } else { // data base64
            kind = mediaKindOf(hintName, mime, hintType);
            name = hintName != null && !hintName.trim().isEmpty()
                    ? hintName.trim() : "生成文件";
            key = "data:" + value.length() + ":" + value.hashCode();
        }
        if (mime.isEmpty()) mime = mimeOf(name, kind);
        if ("file".equals(kind)) prio -= 20;
        synchronized (st.mediaLock) {
            if (st.mediaEmitted.contains(key)) return;
            JSONObject old = st.mediaCands.get(key);
            if (old != null) {
                try {
                    if (fallbackUrl != null && !old.has("fallback")) {
                        old.put("fallback", fallbackUrl);
                    }
                    if (prio > old.optInt("prio", 0)) old.put("prio", prio);
                } catch (Exception ignored) {}
                return;
            }
            // Same file via another source (path + URL): merge, don't
            // spend two slots or show it twice.
            if (!"data".equals(sourceType) && !"生成文件".equals(name)) {
                for (JSONObject c : st.mediaCands.values()) {
                    if (name.equals(c.optString("name"))
                            && kind.equals(c.optString("kind"))
                            && !sourceType.equals(c.optString("source"))) {
                        try {
                            if ("url".equals(sourceType) && !c.has("fallback")) {
                                c.put("fallback", value);
                            }
                            if (prio > c.optInt("prio", 0)) c.put("prio", prio);
                        } catch (Exception ignored) {}
                        return;
                    }
                }
            }
            if (st.mediaCands.size() >= MAX_MEDIA_CANDIDATES) {
                String evictKey = null;
                int evictPrio = Integer.MAX_VALUE;
                for (java.util.Map.Entry<String, JSONObject> e
                        : st.mediaCands.entrySet()) {
                    if (st.mediaInFlightKeys.contains(e.getKey())) continue;
                    int ep = e.getValue().optInt("prio", 0);
                    if (ep < evictPrio) { evictPrio = ep; evictKey = e.getKey(); }
                }
                if (evictKey == null || prio <= evictPrio) return;
                st.mediaCands.remove(evictKey);
                st.mediaTryAt.remove(evictKey);
                st.mediaAttempts.remove(evictKey);
            }
            JSONObject c = new JSONObject();
            try {
                c.put("source", sourceType); c.put("value", value);
                c.put("kind", kind); c.put("name", name); c.put("mime", mime);
                c.put("prio", prio);
                if (fallbackUrl != null) c.put("fallback", fallbackUrl);
            } catch (Exception ignored) {}
            st.mediaCands.put(key, c);
        }
        if (!"file".equals(kind) && prio >= 70) st.mediaPending = false;
    }

    private static int mediaCandidateCount(StreamState st) {
        synchronized (st.mediaLock) { return st.mediaCands.size(); }
    }

    private static int mediaEmittedCount(StreamState st) {
        synchronized (st.mediaLock) { return st.mediaEmitted.size(); }
    }

    private static void scanTextForMedia(String text, StreamState st, int basePrio) {
        if (text == null || text.isEmpty()) return;
        // Bound regex work per event; generated-file links sit at the end
        // of long tool output as often as at the start, so scan both ends.
        String scan = text.length() <= 120_000 ? text
                : text.substring(0, 40_000) + "\n"
                        + text.substring(text.length() - 80_000);
        java.util.regex.Matcher m = P_SANDBOX.matcher(scan);
        while (m.find()) {
            addCandidate(st, "path", m.group(), "", "", "", null,
                    Math.min(basePrio, 90));
        }
        m = P_MD_LINK.matcher(scan);
        while (m.find()) {
            String target = m.group(2);
            if (target.startsWith("http://") || target.startsWith("https://")) {
                if (!"file".equals(mediaKindOf(target, "", ""))
                        || target.contains("media_grant=")) {
                    addCandidate(st, "url", target, "", m.group(1), "", null,
                            Math.min(basePrio, 85));
                }
            } else if (target.startsWith("sandbox://") || target.startsWith("workspace/")
                    || target.startsWith("/")) {
                addCandidate(st, "path", target, "", m.group(1), "", null,
                        Math.min(basePrio, 90));
            }
        }
        m = P_BRACKET.matcher(scan);
        while (m.find()) {
            String inner = m.group(2).trim();
            if (inner.startsWith("http")) {
                addCandidate(st, "url", inner, m.group(1), "", "", null,
                        Math.min(basePrio, 90));
            } else {
                addCandidate(st, "path", inner, m.group(1), "", "", null,
                        Math.min(basePrio, 90));
            }
        }
        m = P_WS_PATH.matcher(scan);
        while (m.find()) {
            // Bare workspace paths are usually tool-output mentions, not
            // the generated deliverable: lowest useful priority.
            addCandidate(st, "path", m.group(), "", "", "", null,
                    Math.min(basePrio, 35));
        }
        m = P_HTTP.matcher(scan);
        while (m.find()) {
            String u = m.group();
            while (u.endsWith(".") || u.endsWith(",") || u.endsWith("。")) {
                u = u.substring(0, u.length() - 1);
            }
            if (u.contains("/fs/raw/") || u.contains("/media/raw/")) {
                addCandidate(st, "path", u, "", "", "", u,
                        Math.min(basePrio, 80));
            } else if (u.contains("media_grant=")
                    || !"file".equals(mediaKindOf(u, "", ""))) {
                addCandidate(st, "url", u, "", "", "", null,
                        Math.min(basePrio, 60));
            }
        }
    }

    private static void collectMedia(Object node, int depth, StreamState st,
                                     String hintType, String hintName,
                                     String hintMime, int prio) {
        if (node == null || depth > 8 || st.collectBudget-- <= 0) return;
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            // Latest entries matter most (transcript tail); bound the scan.
            int start = Math.max(0, a.length() - 300);
            for (int i = start; i < a.length(); i++) {
                collectMedia(a.opt(i), depth + 1, st, hintType, hintName,
                        hintMime, prio);
            }
            return;
        }
        if (node instanceof String) {
            scanTextForMedia((String) node, st, prio);
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        String type = firstNonEmpty(o.optString("type", ""), o.optString("kind", ""),
                hintType);
        String name = firstNonEmpty(o.optString("filename", ""),
                o.optString("file_name", ""), o.optString("name", ""),
                o.optString("title", ""), hintName);
        String mime = firstNonEmpty(o.optString("mime_type", ""),
                o.optString("content_type", ""), hintMime);
        if (mime.isEmpty() && o.optString("media_type", "").contains("/")) {
            mime = o.optString("media_type", "");
        }
        boolean mediaTyped = type.toLowerCase(Locale.US).matches(
                ".*(image|video|audio|file|attachment|artifact|media|widget).*");
        int childPrio = mediaTyped ? Math.max(prio, 70) : Math.max(10, prio - 5);
        for (String k : new String[]{"url", "image_url", "file_url", "media_url",
                "download_url", "src", "href", "thumbnail_url", "preview_url"}) {
            int kp = "thumbnail_url".equals(k) ? 15
                    : "preview_url".equals(k) ? 25
                    : mediaTyped ? 85 : 60;
            Object v = o.opt(k);
            if (v instanceof String) {
                String u = ((String) v).trim();
                if (u.startsWith("data:") && u.contains(",")) {
                    String dm = u.substring(5, u.indexOf(';') > 0 ? u.indexOf(';')
                            : u.indexOf(','));
                    addCandidate(st, "data", u.substring(u.indexOf(',') + 1),
                            type, name, dm.isEmpty() ? mime : dm, null, 95);
                } else if (u.startsWith("http://") || u.startsWith("https://")) {
                    if (u.contains("/fs/raw/") || u.contains("/media/raw/")) {
                        addCandidate(st, "path", u, type, name, mime, u,
                                Math.max(kp, 80));
                    } else if (mediaTyped || u.contains("media_grant=")
                            || !"file".equals(mediaKindOf(u, mime, type))) {
                        addCandidate(st, "url", u, type, name, mime, null, kp);
                    }
                } else if (u.startsWith("sandbox://") || u.startsWith("workspace/")
                        || u.startsWith("/")) {
                    addCandidate(st, "path", u, type, name, mime, null,
                            Math.max(kp, 80));
                }
            } else if (v instanceof JSONObject) {
                collectMedia(v, depth + 1, st, type, name, mime, childPrio);
            }
        }
        for (String k : new String[]{"path", "file_path", "image_path", "media_path",
                "local_path", "sandbox_path", "rel_path", "thumbnail_path"}) {
            String v = o.optString(k, "").trim();
            int kp = "thumbnail_path".equals(k) ? 15 : mediaTyped ? 85 : 55;
            if (!v.isEmpty() && (mediaTyped || v.startsWith("sandbox://")
                    || v.startsWith("workspace/") || v.startsWith("/")
                    || !"file".equals(mediaKindOf(v, mime, type)))) {
                addCandidate(st, "path", v, type, name, mime, null, kp);
            }
        }
        for (String k : new String[]{"data_base64", "content_base64", "base64"}) {
            String v = o.optString(k, "").trim();
            if (v.length() > 100) {
                addCandidate(st, "data", v, type, name, mime, null, 95);
            }
        }
        if (mediaTyped) {
            String v = o.optString("data", "").trim();
            if (v.length() > 1000 && v.length() < 36 * 1024 * 1024
                    && v.matches("[A-Za-z0-9+/=\\s]+")) {
                addCandidate(st, "data", v, type, name, mime, null, 95);
            }
            JSONArray paths = o.optJSONArray("media_paths");
            if (paths == null) paths = o.optJSONArray("file_paths");
            if (paths != null) {
                for (int i = 0; i < paths.length(); i++) {
                    addCandidate(st, "path", paths.optString(i, ""), type, name,
                            mime, null, 85);
                }
            }
        }
        java.util.Iterator<String> keys = o.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object v = o.opt(k);
            if (v instanceof JSONObject || v instanceof JSONArray) {
                collectMedia(v, depth + 1, st, type, name, mime, childPrio);
            } else if (v instanceof String
                    && ("text".equals(k) || "content".equals(k)
                        || "display_text".equals(k) || "output".equals(k)
                        || "result".equals(k) || "html".equals(k))) {
                String sv = (String) v;
                if ("html".equals(k) && sv.contains("<") && sv.length() > 50
                        && sv.length() < 8 * 1024 * 1024) {
                    String b64 = java.util.Base64.getEncoder().encodeToString(
                            sv.getBytes(StandardCharsets.UTF_8));
                    addCandidate(st, "data", b64, "html",
                            name.isEmpty() ? "生成网页.html" : name, "text/html",
                            null, 90);
                } else {
                    // Tool output/result mentions rank below reply text.
                    int tp = ("output".equals(k) || "result".equals(k))
                            ? Math.min(childPrio, 40) : childPrio;
                    scanTextForMedia(sv, st, tp);
                    String t = sv.trim();
                    if ((t.startsWith("{") || t.startsWith("[")) && t.length() < 200_000) {
                        try {
                            collectMedia(t.startsWith("{") ? new JSONObject(t)
                                    : new JSONArray(t), depth + 1, st, type, name,
                                    mime, tp);
                        } catch (Exception ignored) {}
                    }
                }
            }
        }
    }

    private static String encodePath(String rel) {
        StringBuilder sb = new StringBuilder();
        for (String seg : rel.split("/")) {
            if (seg.isEmpty()) continue;
            if (sb.length() > 0) sb.append('/');
            for (byte b : seg.getBytes(StandardCharsets.UTF_8)) {
                int c = b & 0xFF;
                if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                        || (c >= '0' && c <= '9') || c == '-' || c == '_'
                        || c == '.' || c == '~') {
                    sb.append((char) c);
                } else {
                    sb.append('%').append(String.format(Locale.US, "%02X", c));
                }
            }
        }
        return sb.toString();
    }

    /** Extracts file bytes from a daemon response (raw or JSON/base64 wrapper). */
    private static byte[] extractPayload(byte[] bytes, int maxBytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > maxBytes) return null;
        if (bytes[0] == '{') {
            JSONObject v = parseJsonObject(new String(bytes, StandardCharsets.UTF_8));
            if (v != null) {
                JSONObject inner = v.optJSONObject("result");
                if (inner == null) inner = v;
                for (String k : new String[]{"data_base64", "content_base64"}) {
                    String b64 = firstNonEmpty(inner.optString(k, ""),
                            v.optString(k, "")).trim();
                    if (!b64.isEmpty()) {
                        if (b64.startsWith("data:") && b64.contains(",")) {
                            b64 = b64.substring(b64.indexOf(',') + 1);
                        }
                        try {
                            byte[] d = java.util.Base64.getDecoder().decode(
                                    b64.replaceAll("\\s", ""));
                            if (d.length > 0 && d.length <= maxBytes) return d;
                        } catch (Exception ignored) {}
                    }
                }
                String enc = firstNonEmpty(inner.optString("encoding", ""),
                        v.optString("encoding", "")).toLowerCase(Locale.US);
                String content = firstNonEmpty(inner.optString("content", ""),
                        inner.optString("data", ""), v.optString("content", ""));
                if (!content.isEmpty()) {
                    if ("base64".equals(enc)) {
                        try {
                            byte[] d = java.util.Base64.getDecoder().decode(
                                    content.replaceAll("\\s", ""));
                            if (d.length > 0 && d.length <= maxBytes) return d;
                        } catch (Exception ignored) {}
                    } else if (content.contains("<") || content.contains("\n")
                            || "utf8".equals(enc) || "utf-8".equals(enc)
                            || "text".equals(enc)) {
                        return content.getBytes(StandardCharsets.UTF_8);
                    }
                }
                // A JSON error/status wrapper is not file content.
                if (v.has("error") || v.has("status") || v.has("ok")) return null;
            }
        }
        return bytes;
    }

    private static String detectMime(byte[] b, String fallback) {
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P') return "image/png";
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return "image/jpeg";
        }
        if (b.length >= 12 && b[0] == 'R' && b[8] == 'W') return "image/webp";
        if (b.length >= 6 && b[0] == 'G' && b[1] == 'I') return "image/gif";
        if (b.length >= 12 && b[4] == 'f' && b[5] == 't') return "video/mp4";
        if (b.length >= 5 && b[0] == '%' && b[1] == 'P') return "application/pdf";
        String head = new String(b, 0, Math.min(b.length, 512),
                StandardCharsets.UTF_8).trim().toLowerCase(Locale.US);
        if (head.startsWith("<svg") || head.contains("<svg")) return "image/svg+xml";
        if (head.startsWith("<!doctype html") || head.startsWith("<html")) {
            return "text/html";
        }
        return fallback;
    }

    /**
     * Fetches one daemon file within a hard per-candidate deadline.
     * The old version could spend 2 variants x (35s + 35s + 35s + 20s)
     * per candidate, sequentially, on the streaming thread.
     */
    private static byte[] fetchDaemonBytes(Session session, String rel, String kind,
                                           StreamState st, long deadline,
                                           int perCallMs) {
        int maxBytes = "image".equals(kind) || "svg".equals(kind)
                ? 12 * 1024 * 1024 : 25 * 1024 * 1024;
        List<String> variants = new ArrayList<String>();
        variants.add(rel);
        if (!rel.startsWith("workspace/")) variants.add("workspace/" + rel);
        else if (rel.length() > 10) variants.add(rel.substring(10));
        for (String cand : variants) {
            String enc = encodePath(cand);
            // Endpoint order: raw, fs/read (two path spellings), thumbnail.
            for (int step = 0; step < 4; step++) {
                if (st.cancelled || st.mediaCancelled
                        || System.currentTimeMillis() >= deadline) return null;
                if (step == 3 && !"image".equals(kind)) break;
                int timeout = (int) Math.max(1, Math.min(perCallMs,
                        deadline - System.currentTimeMillis()));
                try {
                    Object[] r;
                    if (step == 0) {
                        r = session.unaryRaw(SERVICE_DAEMON, "GET",
                                "/fs/raw/" + enc, new byte[0], timeout,
                                maxBytes + 1024 * 1024);
                    } else if (step == 3) {
                        r = session.unaryRaw(SERVICE_DAEMON, "GET",
                                "/fs/thumbnail/" + enc, new byte[0], timeout,
                                maxBytes + 1024 * 1024);
                    } else {
                        JSONObject body = new JSONObject();
                        body.put("path", step == 1 ? "/" + cand : cand);
                        r = session.unaryRaw(SERVICE_DAEMON, "POST", "/fs/read",
                                body.toString().getBytes(StandardCharsets.UTF_8),
                                timeout, maxBytes + 1024 * 1024);
                    }
                    if (((Number) r[0]).longValue() >= 200
                            && ((Number) r[0]).longValue() < 300) {
                        byte[] d = extractPayload((byte[]) r[1], maxBytes);
                        if (d != null) return d;
                    }
                } catch (Exception e) {
                    if (step == 3) break; // thumbnail is best-effort
                    return null; // transport broken / timed out; do not hammer
                }
            }
        }
        return null;
    }

    private static void emitMediaItems(Ctx ctx, StreamState st, JSONArray items) {
        if (items == null || items.length() == 0 || ctx.cb == null) return;
        if (st.cancelled || st.mediaCancelled || ctx.isCancelled()) return;
        ctx.cb.onMedia(items);
        int total;
        synchronized (st.mediaLock) { total = st.mediaEmitted.size(); }
        status(ctx, "生成文件已同步到叠话（" + total + " 个）");
        st.lastMeaningfulAt = System.currentTimeMillis();
    }

    /** Marks a candidate emitted and frees its candidate slot. */
    private static void markMediaEmitted(StreamState st, String key, long bytes) {
        synchronized (st.mediaLock) {
            st.mediaCands.remove(key);
            st.mediaTryAt.remove(key);
            st.mediaAttempts.remove(key);
            st.mediaEmitted.add(key);
            st.mediaEmittedBytes += Math.max(0, bytes);
        }
    }

    /** URL/data media need no download; resolve them inline, cheaply. */
    private static void resolveCheapMedia(Ctx ctx, StreamState st, boolean finalPass) {
        java.util.List<java.util.Map.Entry<String, JSONObject>> copy;
        synchronized (st.mediaLock) {
            copy = new ArrayList<java.util.Map.Entry<String, JSONObject>>(
                    st.mediaCands.entrySet());
        }
        JSONArray out = new JSONArray();
        for (java.util.Map.Entry<String, JSONObject> e : copy) {
            JSONObject c = e.getValue();
            String source = c.optString("source");
            if ("path".equals(source)) continue;
            String kind = c.optString("kind", "file");
            String name = c.optString("name", "生成文件");
            String mime = c.optString("mime", mimeOf(name, kind));
            JSONObject item = new JSONObject();
            long approxBytes = 0;
            try {
                item.put("kind", kind); item.put("name", name); item.put("mime", mime);
                String value = c.optString("value");
                if ("url".equals(source)) {
                    item.put("url", value);
                } else { // data: pass base64 through, no decode/re-encode
                    approxBytes = (long) value.length() * 3 / 4;
                    if (approxBytes == 0 || approxBytes > 25L * 1024 * 1024) {
                        item.put("error", "生成文件太大或为空，未能显示");
                        approxBytes = 0;
                    } else {
                        synchronized (st.mediaLock) {
                            if (st.mediaEmittedBytes + approxBytes
                                    > MAX_MEDIA_TOTAL_BYTES) {
                                item.put("error", "生成文件总大小超限，未能显示");
                                approxBytes = 0;
                            } else {
                                item.put("data", value);
                            }
                        }
                    }
                }
            } catch (Exception ex) {
                if (!finalPass) continue;
                try { item.put("error", "生成文件处理失败，可点隔离页查看"); }
                catch (Exception ignored) {}
            }
            markMediaEmitted(st, e.getKey(), approxBytes);
            out.put(item);
        }
        emitMediaItems(ctx, st, out);
    }

    private static void fetchOneMedia(Ctx ctx, Session session, StreamState st,
                                      String key, boolean finalPass) {
        try {
            JSONObject c;
            int attempt;
            synchronized (st.mediaLock) {
                c = st.mediaCands.get(key);
                if (c == null) return;
                attempt = st.mediaAttempts.containsKey(key)
                        ? st.mediaAttempts.get(key) + 1 : 1;
                st.mediaAttempts.put(key, attempt);
                st.mediaTryAt.put(key, System.currentTimeMillis());
            }
            String kind = c.optString("kind", "file");
            String name = c.optString("name", "生成文件");
            String mime = c.optString("mime", mimeOf(name, kind));
            long budgetMs = finalPass ? 45_000L : 20_000L;
            byte[] d = null;
            boolean overTotal;
            synchronized (st.mediaLock) {
                overTotal = st.mediaEmittedBytes >= MAX_MEDIA_TOTAL_BYTES;
            }
            if (!overTotal) {
                d = fetchDaemonBytes(session, c.optString("value"), kind, st,
                        System.currentTimeMillis() + budgetMs,
                        finalPass ? 20_000 : 8_000);
            }
            if (st.cancelled || st.mediaCancelled || ctx.isCancelled()) return;
            JSONObject item = new JSONObject();
            item.put("kind", kind); item.put("name", name); item.put("mime", mime);
            if (d != null && d.length > 0) {
                String dm = detectMime(d, mime);
                item.put("mime", dm);
                item.put("kind", mediaKindOf(name, dm, kind));
                item.put("data", java.util.Base64.getEncoder().encodeToString(d));
                markMediaEmitted(st, key, d.length);
                emitMediaItems(ctx, st, new JSONArray().put(item));
            } else if (!finalPass && attempt < MAX_MEDIA_ATTEMPTS_MID) {
                // Still generating / transient failure: keep the candidate
                // for a backed-off retry; placeholder stays visible.
            } else if (c.has("fallback")) {
                item.put("url", c.optString("fallback"));
                markMediaEmitted(st, key, 0);
                emitMediaItems(ctx, st, new JSONArray().put(item));
            } else if (finalPass || attempt >= MAX_MEDIA_ATTEMPTS_MID) {
                item.put("error", "生成文件下载失败：" + c.optString("value")
                        + "，可点隔离页查看");
                markMediaEmitted(st, key, 0);
                emitMediaItems(ctx, st, new JSONArray().put(item));
            }
        } catch (Exception ignored) {
            // A failed download must never kill the reply; final pass
            // reports leftover candidates as error items.
        } finally {
            synchronized (st.mediaLock) { st.mediaInFlightKeys.remove(key); }
            st.mediaInFlight.decrementAndGet();
            st.lastMeaningfulAt = System.currentTimeMillis();
        }
    }

    /**
     * Mid-stream media sync that never blocks text: cheap media resolve
     * inline, daemon files are queued on the single media worker
     * (serial = rate-limited, at most 8 queued, backed-off retries,
     * only once the current message segment is done).
     */
    private static void emitReadyMedia(Ctx ctx, Session session, StreamState st,
                                       boolean finalPass) {
        if (st.cancelled || st.mediaCancelled) return;
        resolveCheapMedia(ctx, st, finalPass);
        if (ctx.cb == null || st.mediaExec == null) return;
        if (!finalPass && !st.segmentDone) return;
        java.util.List<java.util.Map.Entry<String, JSONObject>> copy;
        synchronized (st.mediaLock) {
            copy = new ArrayList<java.util.Map.Entry<String, JSONObject>>(
                    st.mediaCands.entrySet());
        }
        java.util.Collections.sort(copy, (a, b) -> Integer.compare(
                b.getValue().optInt("prio", 0), a.getValue().optInt("prio", 0)));
        long now = System.currentTimeMillis();
        for (java.util.Map.Entry<String, JSONObject> e : copy) {
            final String key = e.getKey();
            if (!"path".equals(e.getValue().optString("source"))) continue;
            synchronized (st.mediaLock) {
                if (!st.mediaCands.containsKey(key)
                        || st.mediaInFlightKeys.contains(key)
                        || st.mediaInFlightKeys.size() >= 8) continue;
                int attempts = st.mediaAttempts.containsKey(key)
                        ? st.mediaAttempts.get(key) : 0;
                if (!finalPass && attempts >= MAX_MEDIA_ATTEMPTS_MID) continue;
                Long last = st.mediaTryAt.get(key);
                if (!finalPass && last != null && now - last < 3000L) continue;
                st.mediaInFlightKeys.add(key);
            }
            st.mediaInFlight.incrementAndGet();
            try {
                st.mediaExec.execute(() -> fetchOneMedia(ctx, session, st, key, finalPass));
            } catch (RejectedExecutionException rejected) {
                synchronized (st.mediaLock) { st.mediaInFlightKeys.remove(key); }
                st.mediaInFlight.decrementAndGet();
                return;
            }
        }
    }

    /**
     * Final media pass: schedule everything left and wait, bounded, while
     * still draining late stream lines. Leftovers become explicit error
     * items and the worker is cancelled so nothing emits after return.
     */
    private static void finishMedia(Ctx ctx, Session session, StreamState st,
                                    long totalDeadline) throws Exception {
        checkCancelled(ctx);
        if (mediaCandidateCount(st) == 0 && st.mediaInFlight.get() == 0) return;
        status(ctx, "正在下载生成文件（" + mediaCandidateCount(st) + " 个）…");
        long deadline = Math.min(totalDeadline,
                System.currentTimeMillis() + 90_000L);
        while (System.currentTimeMillis() < deadline) {
            checkCancelled(ctx);
            Session.Line line;
            while ((line = session.lines.poll()) != null) {
                try { processLine(ctx, st, line); } catch (Exception ignored) {}
            }
            emitReadyMedia(ctx, session, st, true);
            if (mediaCandidateCount(st) == 0 && st.mediaInFlight.get() == 0) return;
            Thread.sleep(50);
        }
        // Timed out: cancel the worker first so it cannot emit after the
        // error items below (or after this turn returns).
        st.mediaCancelled = true;
        java.util.List<java.util.Map.Entry<String, JSONObject>> left;
        synchronized (st.mediaLock) {
            left = new ArrayList<java.util.Map.Entry<String, JSONObject>>(
                    st.mediaCands.entrySet());
        }
        JSONArray out = new JSONArray();
        for (java.util.Map.Entry<String, JSONObject> e : left) {
            JSONObject c = e.getValue();
            JSONObject item = new JSONObject();
            try {
                item.put("kind", c.optString("kind", "file"));
                item.put("name", c.optString("name", "生成文件"));
                item.put("mime", c.optString("mime", "application/octet-stream"));
                if (c.has("fallback")) item.put("url", c.optString("fallback"));
                else item.put("error", "生成文件下载超时，可点隔离页查看");
            } catch (Exception ignored) {}
            markMediaEmitted(st, e.getKey(), 0);
            out.put(item);
        }
        // mediaCancelled suppresses worker emits; deliver errors directly.
        if (ctx.cb != null && out.length() > 0 && !ctx.isCancelled()) {
            ctx.cb.onMedia(out);
        }
    }

    // -------------------------------------------------------------- approvals

    private static final class Approval {
        String id;
        String title;
        String executionId;
    }

    private static String approvalExecutionId(JSONObject... objs) {
        for (JSONObject o : objs) {
            if (o == null) continue;
            String v = firstNonEmpty(
                    o.optString("root_message_execution_id", ""),
                    o.optString("message_execution_id", ""),
                    o.optString("execution_id", "")).trim();
            if (!v.isEmpty()) return v;
            JSONObject meta = o.optJSONObject("metadata");
            if (meta != null) {
                v = firstNonEmpty(
                        meta.optString("root_message_execution_id", ""),
                        meta.optString("message_execution_id", ""),
                        meta.optString("execution_id", "")).trim();
                if (!v.isEmpty()) return v;
            }
        }
        return null;
    }

    private static boolean approvalIsForeign(Approval a, StreamState st) {
        return st != null && a.executionId != null && st.executionId != null
                && !a.executionId.equals(st.executionId);
    }

    private static Approval embeddedApproval(JSONObject ev, JSONObject payload,
                                             StreamState st) {
        JSONObject[] containers = {ev, payload};
        String[] keys = {"approval", "pending_approval"};
        for (JSONObject c : containers) {
            for (String key : keys) {
                JSONObject obj = c.optJSONObject(key);
                if (obj == null) continue;
                String id = firstNonEmpty(obj.optString("approval_id", ""),
                        obj.optString("approvalId", "")).trim();
                String status = obj.optString("status", "").trim().toLowerCase(Locale.US);
                if (!id.isEmpty() && !isTerminalApprovalStatus(status)) {
                    Approval a = new Approval();
                    a.id = id;
                    a.title = approvalTitle(obj);
                    a.executionId = approvalExecutionId(obj, c, ev, payload);
                    if (!approvalIsForeign(a, st)) return a;
                }
            }
        }
        return null;
    }

    private static boolean isTerminalApprovalStatus(String status) {
        return "approved".equals(status) || "denied".equals(status)
                || "rejected".equals(status) || "resolved".equals(status)
                || "expired".equals(status) || "cancelled".equals(status)
                || "canceled".equals(status) || "completed".equals(status)
                || "done".equals(status);
    }

    private static String approvalTitle(JSONObject obj) {
        return firstNonEmpty(obj.optString("title", ""),
                obj.optString("tool_name", ""),
                obj.optString("approval_type", ""),
                obj.optString("action_type", "")).trim();
    }

    private static Set<String> fetchPendingApprovalIds(Session session) {
        Set<String> ids = new HashSet<String>();
        for (Approval a : fetchPendingApprovals(session)) {
            if (a.id != null) ids.add(a.id);
        }
        return ids;
    }

    private static Approval fetchPendingApproval(Session session,
                                                 Set<String> baseline,
                                                 StreamState st) {
        st.approvalCheckDeferred = false;
        if (!session.ioLock.tryLock()) {
            // Media worker owns the session; defer rather than stall text.
            st.approvalCheckDeferred = true;
            return null;
        }
        try {
            for (Approval a : fetchPendingApprovals(session)) {
                if (approvalIsForeign(a, st)) continue;
                if (a.id == null || !baseline.contains(a.id)) return a;
            }
            return null;
        } finally {
            session.ioLock.unlock();
        }
    }

    /** GET /approvals on the sentinel service; any failure reads as "none". */
    private static List<Approval> fetchPendingApprovals(Session session) {
        List<Approval> out = new ArrayList<Approval>();
        try {
            Object[] resp = session.unaryJson(SERVICE_SENTINEL, "GET", "/approvals",
                    new byte[0], 8000);
            long status = (Long) resp[0];
            JSONObject val = (JSONObject) resp[1];
            if (status < 200 || status >= 300 || val == null) return out;
            JSONArray arr = extractApprovalsArray(val);
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                JSONObject inner = item.optJSONObject("approval");
                JSONObject src = inner != null ? inner : item;
                String id = firstNonEmpty(src.optString("approval_id", ""),
                        src.optString("approvalId", ""),
                        item.optString("approval_id", ""),
                        item.optString("approvalId", "")).trim();
                String statusStr = firstNonEmpty(src.optString("status", ""),
                        item.optString("status", "")).trim().toLowerCase(Locale.US);
                if (id.isEmpty() || isTerminalApprovalStatus(statusStr)) continue;
                Approval a = new Approval();
                a.id = id;
                a.title = approvalTitle(src);
                a.executionId = approvalExecutionId(src, item);
                out.add(a);
            }
        } catch (Exception ignored) {
            // Approval probing must never mask the reply itself.
        }
        return out;
    }

    private static JSONArray extractApprovalsArray(JSONObject val) {
        JSONObject[] containers = {val, val.optJSONObject("result"),
                val.optJSONObject("data")};
        for (JSONObject c : containers) {
            if (c == null) continue;
            JSONArray arr = c.optJSONArray("pending_approvals");
            if (arr == null) arr = c.optJSONArray("approvals");
            if (arr != null) return arr;
        }
        return null;
    }

    // ------------------------------------------------------------- credentials

    private static final class Creds {
        String vmId;
        String gatewayUrl;
        String authToken;
        String notaryToken;
    }

    private static Creds fetchGatewayCreds(Ctx ctx, long totalDeadline) throws Exception {
        String vmId = null;
        String vmName = null;
        String gatewayUrl = null;
        String fatalStatus = null;
        String lastLeaseError = null;
        long deadline = Math.min(System.currentTimeMillis() + 50_000L, totalDeadline);
        int consecutiveNetErrs = 0;

        outer:
        for (int round = 0; round < 14; round++) {
            checkCancelled(ctx);
            if (deadline - System.currentTimeMillis() < 2000) break;
            if (round % 3 == 0) {
                try {
                    JSONObject wake = new JSONObject();
                    wake.put("retry_count", round);
                    postJson(ctx, "/api/hatch/vm/wake", wake,
                            (int) Math.min(4000, Math.max(1, deadline - System.currentTimeMillis())));
                } catch (Exception ignored) {
                    // Wake is best-effort; lease below decides.
                }
            }
            String[] vmTypes = {"standard", "hatch_vm"};
            for (String vmType : vmTypes) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining < 2000) break outer;
                JSONObject leaseBody = new JSONObject();
                leaseBody.put("vmType", vmType);
                HttpResp resp;
                try {
                    resp = postJson(ctx, "/api/hatch/lease-vm", leaseBody,
                            (int) Math.min(CONNECT_TIMEOUT_MS, remaining));
                    consecutiveNetErrs = 0;
                } catch (IOException e) {
                    consecutiveNetErrs++;
                    lastLeaseError = e.getMessage();
                    if (consecutiveNetErrs >= 3) break outer;
                    continue;
                }
                if (resp.status == 401 || resp.status == 403) {
                    throw new Exception("Muse 登录已过期，请回退隔离页重新登录");
                }
                if (resp.status < 200 || resp.status >= 300) continue;
                JSONObject v = parseJsonObject(resp.body);
                if (v == null) continue;
                String status = v.optString("status", "");
                String gw = v.optString("gatewayUrl", "");
                String name = v.optString("vmName", "");
                String id = v.optString("vmId", "");
                if (id.isEmpty()) id = name;
                if ("assigned".equals(status) && !gw.isEmpty() && !id.isEmpty()) {
                    vmId = id;
                    vmName = name.isEmpty() ? id : name;
                    gatewayUrl = gw;
                    break outer;
                }
                String low = status.trim().toLowerCase(Locale.US);
                if ("error".equals(low) || "failed".equals(low)
                        || "disconnected".equals(low) || "suspended".equals(low)
                        || "banned".equals(low) || "denied".equals(low)
                        || "disabled".equals(low)) {
                    fatalStatus = status.trim();
                    break outer;
                }
            }
            if (round < 13) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 200) break;
                Thread.sleep(Math.min(remaining, 1800));
            }
        }

        if (vmId == null) {
            if (fatalStatus != null) {
                throw new Exception("Muse VM 状态异常（" + fatalStatus + "），请回退隔离页");
            }
            if (lastLeaseError != null) {
                throw new Exception("Muse lease-vm 失败：" + lastLeaseError + "，请回退隔离页");
            }
            throw new Exception("Muse VM 暂未分配，请回退隔离页");
        }

        checkCancelled(ctx);
        JSONObject tokenBody = new JSONObject();
        tokenBody.put("vmAddress", gatewayUrl);
        tokenBody.put("vmName", vmName);
        HttpResp tok;
        try {
            tok = postJson(ctx, "/api/hatch/token", tokenBody, CONNECT_TIMEOUT_MS);
        } catch (IOException e) {
            throw new Exception("Muse 获取 token 失败：" + e.getMessage() + "，请回退隔离页");
        }
        if (tok.status == 401) {
            throw new Exception("Muse 登录已过期，请回退隔离页重新登录");
        }
        if (tok.status == 403) {
            String low = tok.body.trim().toLowerCase(Locale.US);
            if (low.startsWith("<") || low.contains("cloudflare")
                    || low.contains("captcha") || low.contains("access denied")) {
                throw new Exception("Muse 获取 token 触发站点风控（HTTP 403），请回退隔离页");
            }
            throw new Exception("Muse 登录已过期，请回退隔离页重新登录");
        }
        if (tok.status < 200 || tok.status >= 300) {
            throw new Exception("Muse 获取 token 失败：HTTP " + tok.status + "，请回退隔离页");
        }
        JSONObject tokJson = parseJsonObject(tok.body);
        String authToken = tokJson == null ? "" : tokJson.optString("token", "");
        if (authToken.isEmpty()) {
            throw new Exception("Muse 缺少 gateway auth_token，请回退隔离页");
        }
        String notaryToken = tokJson.optString("notary_token", "");
        if (notaryToken.isEmpty()) {
            try {
                JSONObject notaryBody = new JSONObject();
                notaryBody.put("vmName", vmName);
                HttpResp nr = postJson(ctx, "/api/hatch/noise-notary-token",
                        notaryBody, CONNECT_TIMEOUT_MS);
                JSONObject nv = parseJsonObject(nr.body);
                if (nv != null) {
                    notaryToken = firstNonEmpty(nv.optString("notaryToken", ""),
                            nv.optString("notary_token", ""));
                }
            } catch (Exception ignored) {
                // Notary token is optional in the reference flow.
            }
        }
        if (notaryToken.startsWith("delegation.")) {
            throw new Exception("机密 VM（CVM）需网页端证明，请回退隔离页");
        }
        Creds creds = new Creds();
        creds.vmId = vmId;
        creds.gatewayUrl = gatewayUrl;
        creds.authToken = authToken;
        creds.notaryToken = notaryToken.isEmpty() ? null : notaryToken;
        return creds;
    }

    /** Mirrors resolve_noise_ws_url: only public gateway hosts are trusted. */
    private static String resolveWsBase(String gatewayUrl) {
        String trimmed = gatewayUrl == null ? "" : gatewayUrl.trim();
        String normalized = "";
        if (trimmed.startsWith("ws://") || trimmed.startsWith("http://"))
            return DEFAULT_WS; // 明文网关不带令牌，改走默认加密网关
        if (trimmed.startsWith("wss://")) {
            normalized = trimmed;
        } else if (trimmed.startsWith("https://")) {
            normalized = "wss://" + trimmed.substring("https://".length());
        } else if (trimmed.contains(".")) {
            normalized = "wss://" + trimmed;
        }
        if (!normalized.isEmpty()) {
            try {
                java.net.URI uri = java.net.URI.create(normalized);
                String host = uri.getHost();
                if (host != null) {
                    String low = host.toLowerCase(Locale.US);
                    boolean publicGateway = "hatch.metaaivm.com".equals(low)
                            || low.endsWith(".metaaivm.com")
                            || low.endsWith(".muse.ai")
                            || low.endsWith(".meta.ai");
                    if (publicGateway) {
                        StringBuilder sb = new StringBuilder();
                        sb.append(uri.getScheme()).append("://").append(host);
                        if (uri.getPort() > 0) sb.append(':').append(uri.getPort());
                        sb.append("/v1/noise");
                        return sb.toString();
                    }
                }
            } catch (Exception ignored) {
                // Fall through to the default gateway.
            }
        }
        return DEFAULT_WS;
    }

    private static Session connectNoise(Ctx ctx, Creds creds, boolean useDefault)
            throws Exception {
        String base = useDefault ? DEFAULT_WS : resolveWsBase(creds.gatewayUrl);
        StringBuilder url = new StringBuilder(base);
        url.append("?vm_id=").append(urlEncode(creds.vmId));
        url.append("&auth_token=").append(urlEncode(creds.authToken));
        if (creds.notaryToken != null) {
            url.append("&notary_token=").append(urlEncode(creds.notaryToken));
        }
        url.append("&app_id=hatch-web");
        url.append("&request_id=").append(UUID.randomUUID().toString());

        status(ctx, "正在连接 Muse 网关…");
        // Reference client (tungstenite) sends only the standard upgrade
        // headers; extra Origin/UA headers can trip gateway checks on some
        // accounts, so send none.
        Map<String, String> headers = new LinkedHashMap<String, String>();
        WsClient ws = WsClient.connect(url.toString(), ctx.proxy, headers,
                CONNECT_TIMEOUT_MS);
        try {
            status(ctx, "正在握手…");
            NoiseXX.Handshake hs = new NoiseXX.Handshake();
            ws.sendBinary(hs.writeMessage1(new byte[0]));
            byte[] msg2 = ws.recvBinary(System.currentTimeMillis() + CONNECT_TIMEOUT_MS);
            byte[] payload2 = hs.readMessage2(msg2);
            if (containsBytes(payload2, "confidential".getBytes(StandardCharsets.US_ASCII))) {
                throw new Exception("Muse CVM 机密实例需走网页端，请回退隔离页");
            }
            ws.sendBinary(hs.writeMessage3(new byte[0]));
            return new Session(ws, hs.toTransport());
        } catch (Exception e) {
            ws.close();
            if (e instanceof WsClient.Timeout) {
                throw new Exception("Muse Noise 握手超时，请回退隔离页");
            }
            throw e;
        }
    }

    // ---------------------------------------------------------------- session

    private static final class Event {
        static final int RESPONSE = 3;
        static final int BODY_CHUNK = 4;
        static final int RESET = 5;
        int kind;
        long streamId;
        long status; // HTTP status, or reset code
        byte[] body = new byte[0];
        boolean endBody;
        String reason = "";
    }

    private static final class Session {
        /** One queued JSON line, tagged with its stream for binding. */
        static final class Line {
            final long streamId;
            final String text;
            Line(long streamId, String text) {
                this.streamId = streamId;
                this.text = text;
            }
        }

        final WsClient ws;
        final NoiseXX.Transport transport;
        // Guards Noise nonces + frame reassembly. Held for a whole unary
        // request by the media worker; the streaming loop tryLocks it and
        // drains queued lines instead of blocking while a download runs.
        final ReentrantLock ioLock = new ReentrantLock();
        long sendNonce;
        long recvNonce;
        long nextStreamId = 2;
        final LinkedHashMap<Long, Map<Integer, byte[]>> assemblies =
                new LinkedHashMap<Long, Map<Integer, byte[]>>();
        final Map<Long, Integer> assemblyTotals = new HashMap<Long, Integer>();
        final Map<Long, Long> assemblyBytes = new HashMap<Long, Long>();
        final Map<Long, ByteArrayOutputStream> lineBufs =
                new HashMap<Long, ByteArrayOutputStream>();
        final Object lineLock = new Object();
        final ConcurrentLinkedDeque<Line> lines = new ConcurrentLinkedDeque<Line>();

        Session(WsClient ws, NoiseXX.Transport transport) {
            this.ws = ws;
            this.transport = transport;
        }

        long allocStreamId() {
            ioLock.lock();
            try { return nextStreamId++; } finally { ioLock.unlock(); }
        }

        /** Drops lines/partials queued before this turn's prompt was sent. */
        void discardQueuedLines() {
            synchronized (lineLock) {
                lines.clear();
                lineBufs.clear();
            }
        }

        /** encrypt_noise_request: protobuf app frame, 60k chunking, Noise AEAD. */
        void sendRequest(long streamId, long service, String verb, String path,
                         byte[] body) throws IOException {
            ioLock.lock();
            try {
            PbWriter app = new PbWriter()
                    .string(1, verb)
                    .string(2, path)
                    .bytes(3, new PbWriter()
                            .string(1, "Accept-Encoding")
                            .string(2, "identity")
                            .finish());
            if (!"GET".equals(verb) || body.length > 0) {
                app.bytes(3, new PbWriter()
                        .string(1, "content-type")
                        .string(2, "application/json")
                        .finish());
            }
            if (body.length > 0) app.bytes(4, body);
            byte[] appBytes = app.bool(5, true).finish();
            byte[] serviceFrame = new PbWriter()
                    .uint(1, streamId)
                    .bytes(2, appBytes)
                    .finish();
            PbWriter sr = new PbWriter();
            if (service != 0) sr.uint(1, service);
            byte[] serviceReq = sr.bytes(2, serviceFrame).finish();

            int total = Math.max(1,
                    (serviceReq.length + MAX_NOISE_CHUNK - 1) / MAX_NOISE_CHUNK);
            long chunkId = RNG.nextLong();
            for (int i = 0; i < total; i++) {
                int start = i * MAX_NOISE_CHUNK;
                int end = Math.min((i + 1) * MAX_NOISE_CHUNK, serviceReq.length);
                byte[] plain = new PbWriter()
                        .uint(1, chunkId)
                        .uint(2, i)
                        .uint(3, total)
                        .bytes(4, Arrays.copyOfRange(serviceReq, start, end))
                        .finish();
                ws.sendBinary(transport.encrypt(sendNonce++, plain));
            }
            } finally {
                ioLock.unlock();
            }
        }

        /** read_next_event: decrypt, reassemble chunks, decode stream frame.
         *  Caller must hold ioLock (unary holds it for the whole request,
         *  the streaming loop tryLocks it); re-entrant for those callers. */
        Event readEvent(long deadlineMillis) throws IOException {
            ioLock.lock();
            try {
                return readEventLocked(deadlineMillis);
            } finally {
                ioLock.unlock();
            }
        }

        private Event readEventLocked(long deadlineMillis) throws IOException {
            while (true) {
                byte[] raw = ws.recvBinary(deadlineMillis);
                byte[] plain;
                try {
                    plain = transport.decrypt(recvNonce, raw);
                } catch (SecurityException e) {
                    throw new IOException("Muse Noise 解密失败，请回退隔离页", e);
                }
                recvNonce++;
                List<PbField> nf = pbDecode(plain);
                if (nf == null) continue;
                long chunkId = pbInt(nf, 1, 0);
                int idx = (int) pbInt(nf, 2, 0);
                int total = (int) pbInt(nf, 3, 1);
                byte[] part = pbBytes(nf, 4);
                if (part == null) part = new byte[0];

                byte[] whole;
                if (total <= 1) {
                    whole = part;
                } else {
                    if (total > 10000 || idx < 0 || idx >= total) continue;
                    Map<Integer, byte[]> entry = assemblies.get(chunkId);
                    if (entry == null) {
                        // Orphan partial assemblies must not accumulate:
                        // bound count, evicting the oldest incomplete one.
                        while (assemblies.size() >= 8) {
                            Long oldest = assemblies.keySet().iterator().next();
                            assemblies.remove(oldest);
                            assemblyTotals.remove(oldest);
                            assemblyBytes.remove(oldest);
                        }
                        entry = new HashMap<Integer, byte[]>();
                        assemblies.put(chunkId, entry);
                        assemblyTotals.put(chunkId, total);
                        assemblyBytes.put(chunkId, 0L);
                    }
                    byte[] prev = entry.put(idx, part);
                    long bytes = assemblyBytes.get(chunkId) + part.length
                            - (prev == null ? 0 : prev.length);
                    if (bytes > 32L * 1024 * 1024) {
                        assemblies.remove(chunkId);
                        assemblyTotals.remove(chunkId);
                        assemblyBytes.remove(chunkId);
                        continue;
                    }
                    assemblyBytes.put(chunkId, bytes);
                    if (entry.size() < total) continue;
                    ByteArrayOutputStream joined = new ByteArrayOutputStream();
                    for (int i = 0; i < total; i++) {
                        byte[] p = entry.get(i);
                        if (p != null) joined.write(p, 0, p.length);
                    }
                    assemblies.remove(chunkId);
                    assemblyTotals.remove(chunkId);
                    assemblyBytes.remove(chunkId);
                    whole = joined.toByteArray();
                }

                List<PbField> sr = pbDecode(whole);
                if (sr == null) continue;
                byte[] sfBytes = pbBytes(sr, 1);
                if (sfBytes == null) continue;
                List<PbField> sf = pbDecode(sfBytes);
                if (sf == null) continue;
                Event ev = new Event();
                ev.streamId = pbInt(sf, 1, 0);
                byte[] rBytes = pbBytes(sf, 3);
                byte[] bcBytes = pbBytes(sf, 4);
                byte[] rstBytes = pbBytes(sf, 5);
                if (rBytes != null) {
                    List<PbField> rf = pbDecode(rBytes);
                    if (rf == null) continue;
                    ev.kind = Event.RESPONSE;
                    ev.status = pbInt(rf, 1, 200);
                    byte[] body = pbBytes(rf, 3);
                    ev.body = body == null ? new byte[0] : body;
                    ev.endBody = pbInt(rf, 4, 0) != 0;
                    return ev;
                }
                if (bcBytes != null) {
                    List<PbField> bf = pbDecode(bcBytes);
                    if (bf == null) continue;
                    ev.kind = Event.BODY_CHUNK;
                    byte[] data = pbBytes(bf, 1);
                    ev.body = data == null ? new byte[0] : data;
                    ev.endBody = pbInt(bf, 2, 0) != 0;
                    return ev;
                }
                if (rstBytes != null) {
                    List<PbField> rst = pbDecode(rstBytes);
                    if (rst == null) continue;
                    ev.kind = Event.RESET;
                    ev.status = pbInt(rst, 1, 0);
                    byte[] reason = pbBytes(rst, 2);
                    ev.reason = reason == null ? ""
                            : new String(reason, StandardCharsets.UTF_8);
                    return ev;
                }
                // Unknown stream frame: keep reading until the deadline.
            }
        }

        /** Splits stream bytes into JSON lines (push_stream_bytes). */
        void pushBytes(long streamId, byte[] bytes, boolean endBody) {
            synchronized (lineLock) {
                if (bytes.length > 0) {
                    ByteArrayOutputStream buf = lineBufs.get(streamId);
                    if (buf == null) {
                        if (lineBufs.size() >= 16) {
                            // Dead/orphan streams: drop the oldest buffer.
                            Long oldest = lineBufs.keySet().iterator().next();
                            lineBufs.remove(oldest);
                        }
                        buf = new ByteArrayOutputStream();
                        lineBufs.put(streamId, buf);
                    }
                    if (buf.size() + bytes.length > 4 * 1024 * 1024) {
                        buf.reset(); // unterminated oversize line: resync
                    }
                    buf.write(bytes, 0, bytes.length);
                    byte[] all = buf.toByteArray();
                    int start = 0;
                    for (int i = 0; i < all.length; i++) {
                        if (all[i] == '\n') {
                            offerLine(streamId, new String(all, start, i - start,
                                    StandardCharsets.UTF_8));
                            start = i + 1;
                        }
                    }
                    buf.reset();
                    if (start < all.length) {
                        buf.write(all, start, all.length - start);
                    }
                    // A complete JSON object may arrive without a newline.
                    String rest = new String(buf.toByteArray(),
                            StandardCharsets.UTF_8).trim();
                    String cleaned = stripDataPrefix(rest);
                    if (!cleaned.isEmpty() && cleaned.endsWith("}")
                            && parseJsonObject(cleaned) != null) {
                        offerLine(streamId, cleaned);
                        buf.reset();
                    }
                }
                if (endBody) {
                    ByteArrayOutputStream rem = lineBufs.remove(streamId);
                    if (rem != null && rem.size() > 0) {
                        String cleaned = stripDataPrefix(new String(
                                rem.toByteArray(), StandardCharsets.UTF_8).trim());
                        if (!cleaned.isEmpty() && parseJsonObject(cleaned) != null) {
                            offerLine(streamId, cleaned);
                        }
                    }
                }
            }
        }

        private void offerLine(long streamId, String raw) {
            String cleaned = stripDataPrefix(raw.trim());
            if (cleaned.isEmpty()) return;
            while (lines.size() >= 2000) lines.pollFirst();
            lines.offer(new Line(streamId, cleaned));
        }

        private static String stripDataPrefix(String s) {
            return s.startsWith("data:") ? s.substring(5).trim() : s;
        }

        void awaitSubscribeAck(long timeoutMs) throws Exception {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (true) {
                long now = System.currentTimeMillis();
                if (now >= deadline) return; // reference proceeds on timeout
                Event ev;
                try {
                    ev = readEvent(deadline);
                } catch (WsClient.Timeout e) {
                    return;
                }
                if (ev.kind == Event.RESET && ev.streamId == 1) {
                    throw new Exception("Muse /chat/subscribe 被重置（" + ev.status + "）"
                            + (ev.reason.isEmpty() ? "" : "：" + ev.reason)
                            + "，请回退隔离页");
                }
                if (ev.kind == Event.RESPONSE && ev.streamId == 1) {
                    if (ev.status < 200 || ev.status >= 300) {
                        throw new Exception("Muse /chat/subscribe 返回 HTTP "
                                + ev.status + snippet(ev.body) + "，请回退隔离页");
                    }
                    pushBytes(1, ev.body, ev.endBody);
                    return;
                }
                pushBytes(ev.streamId, ev.body, ev.endBody);
            }
        }

        /** Unary request; interleaved stream bytes are queued as lines. */
        Object[] unaryJson(long service, String verb, String path, byte[] body,
                           int timeoutMs) throws IOException {
            ioLock.lock();
            try {
            long target = allocStreamId();
            sendRequest(target, service, verb, path, body);
            long deadline = System.currentTimeMillis() + timeoutMs;
            long status = 200;
            ByteArrayOutputStream resp = new ByteArrayOutputStream();
            while (true) {
                Event ev = readEvent(deadline);
                if (ev.streamId == target) {
                    if (ev.kind == Event.RESET) {
                        throw new IOException("Muse 请求 " + path + " 被重置（"
                                + ev.status + "）");
                    }
                    if (ev.kind == Event.RESPONSE) status = ev.status;
                    resp.write(ev.body, 0, ev.body.length);
                    if (ev.endBody) break;
                } else {
                    pushBytes(ev.streamId, ev.body, ev.endBody);
                }
            }
            JSONObject json = parseJsonObject(
                    new String(resp.toByteArray(), StandardCharsets.UTF_8));
            return new Object[]{status, json};
            } finally {
                ioLock.unlock();
            }
        }

        /** Unary raw-bytes request (daemon file fetch); caps response size. */
        Object[] unaryRaw(long service, String verb, String path, byte[] body,
                          int timeoutMs, int maxBytes) throws IOException {
            ioLock.lock();
            try {
            long target = allocStreamId();
            sendRequest(target, service, verb, path, body);
            long deadline = System.currentTimeMillis() + timeoutMs;
            long status = 200;
            ByteArrayOutputStream resp = new ByteArrayOutputStream();
            while (true) {
                Event ev = readEvent(deadline);
                if (ev.streamId == target) {
                    if (ev.kind == Event.RESET) {
                        throw new IOException("Muse 请求 " + path + " 被重置（"
                                + ev.status + "）");
                    }
                    if (ev.kind == Event.RESPONSE) status = ev.status;
                    if (resp.size() + ev.body.length > maxBytes) {
                        throw new IOException("文件超过大小上限");
                    }
                    resp.write(ev.body, 0, ev.body.length);
                    if (ev.endBody) break;
                } else {
                    pushBytes(ev.streamId, ev.body, ev.endBody);
                }
            }
            return new Object[]{status, resp.toByteArray()};
            } finally {
                ioLock.unlock();
            }
        }
    }

    // ------------------------------------------------------------------- HTTP

    private static final class Ctx {
        final String cookie;
        final String proxy;
        final String ua;
        final String lang;
        final Callback cb;
        final Cancellation cancellation;

        Ctx(String cookie, String proxy, String ua, String lang, Callback cb,
            Cancellation cancellation) {
            this.cancellation = cancellation;
            this.cookie = cookie;
            this.proxy = proxy;
            this.ua = ua != null && !ua.trim().isEmpty() ? ua.trim()
                    : "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                            + "(KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36";
            this.lang = lang != null && !lang.trim().isEmpty() ? lang.trim()
                    : "zh-CN,zh;q=0.9,en;q=0.8";
            this.cb = cb;
        }

        boolean isCancelled() {
            return cancellation != null && cancellation.isCancelled();
        }
    }

    private static final class HttpResp {
        int status;
        String body = "";
    }

    /**
     * POST JSON to muse.ai over a hand-rolled HTTPS connection so the same
     * proxy handling (CONNECT / SOCKS5, with credentials) applies everywhere.
     */
    private static HttpResp postJson(Ctx ctx, String path, JSONObject body,
                                     int timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        Socket plain = WsClient.connectTcp("muse.ai", 443, ctx.proxy,
                remainingMs(deadline));
        Socket socket = null;
        try {
            socket = WsClient.wrapTls(plain, "muse.ai", 443, remainingMs(deadline));
            socket.setSoTimeout(Math.max(1, remainingMs(deadline)));
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            StringBuilder req = new StringBuilder();
            req.append("POST ").append(path).append(" HTTP/1.1\r\n");
            req.append("Host: muse.ai\r\n");
            req.append("Cookie: ").append(ctx.cookie).append("\r\n");
            req.append("Origin: ").append(ORIGIN).append("\r\n");
            req.append("Referer: ").append(ORIGIN).append("/\r\n");
            req.append("Accept: application/json\r\n");
            req.append("Accept-Encoding: identity\r\n");
            req.append("Content-Type: application/json\r\n");
            req.append("Content-Length: ").append(payload.length).append("\r\n");
            req.append("User-Agent: ").append(ctx.ua).append("\r\n");
            req.append("Accept-Language: ").append(ctx.lang).append("\r\n");
            req.append("Sec-Fetch-Site: same-origin\r\n");
            req.append("Sec-Fetch-Mode: cors\r\n");
            req.append("Sec-Fetch-Dest: empty\r\n");
            req.append("Connection: close\r\n\r\n");
            OutputStream out = socket.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            out.write(payload);
            out.flush();

            InputStream in = socket.getInputStream();
            String head = WsClient.readHeaderBlock(in);
            HttpResp resp = new HttpResp();
            String[] parts = WsClient.firstLine(head).split(" ", 3);
            if (parts.length >= 2) {
                try { resp.status = Integer.parseInt(parts[1]); }
                catch (NumberFormatException ignored) {}
            }
            Map<String, String> headers = WsClient.parseHeaders(head);
            byte[] respBody;
            String transfer = headers.get("transfer-encoding");
            String length = headers.get("content-length");
            if (transfer != null && transfer.toLowerCase(Locale.US).contains("chunked")) {
                respBody = readChunked(in, deadline);
            } else if (length != null) {
                int n;
                try { n = Integer.parseInt(length.trim()); }
                catch (NumberFormatException e) { n = 0; }
                if (n < 0 || n > 16 * 1024 * 1024) {
                    throw new IOException("Muse 响应过大");
                }
                respBody = WsClient.readFully(in, n);
            } else {
                respBody = readUntilEof(in, deadline);
            }
            resp.body = new String(respBody, StandardCharsets.UTF_8);
            return resp;
        } finally {
            try { if (socket != null) socket.close(); } catch (IOException ignored) {}
            try { plain.close(); } catch (IOException ignored) {}
        }
    }

    private static byte[] readChunked(InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readAsciiLine(in);
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            int size;
            try {
                size = Integer.parseInt(sizeLine.trim(), 16);
            } catch (NumberFormatException e) {
                throw new IOException("bad chunked response");
            }
            if (size == 0) {
                // Trailer headers until an empty line.
                while (!readAsciiLine(in).isEmpty()) { /* skip */ }
                break;
            }
            if (out.size() + size > 16 * 1024 * 1024) {
                throw new IOException("Muse 响应过大");
            }
            byte[] chunk = WsClient.readFully(in, size);
            out.write(chunk, 0, chunk.length);
            readAsciiLine(in); // trailing CRLF
            if (System.currentTimeMillis() > deadline) {
                throw new WsClient.Timeout("Muse 请求超时");
            }
        }
        return out.toByteArray();
    }

    private static byte[] readUntilEof(InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) >= 0) {
            out.write(buf, 0, r);
            if (out.size() > 16 * 1024 * 1024) throw new IOException("Muse 响应过大");
            if (System.currentTimeMillis() > deadline) {
                throw new WsClient.Timeout("Muse 请求超时");
            }
        }
        return out.toByteArray();
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 8192) throw new IOException("HTTP line too long");
        }
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static int remainingMs(long deadline) throws IOException {
        long left = deadline - System.currentTimeMillis();
        if (left <= 0) throw new WsClient.Timeout("Muse 请求超时");
        return (int) Math.min(left, Integer.MAX_VALUE);
    }

    // --------------------------------------------------------------- protobuf

    private static final class PbWriter {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        PbWriter uint(int field, long v) {
            tag(field, 0);
            varint(v);
            return this;
        }

        PbWriter bool(int field, boolean v) {
            return uint(field, v ? 1 : 0);
        }

        PbWriter bytes(int field, byte[] v) {
            tag(field, 2);
            varint(v.length);
            out.write(v, 0, v.length);
            return this;
        }

        PbWriter string(int field, String v) {
            return bytes(field, v.getBytes(StandardCharsets.UTF_8));
        }

        byte[] finish() {
            return out.toByteArray();
        }

        private void tag(int field, int wire) {
            varint(((long) field << 3) | wire);
        }

        private void varint(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) (v & 0x7F) | 0x80);
                v >>>= 7;
            }
            out.write((int) v);
        }
    }

    private static final class PbField {
        int field;
        long intVal;
        byte[] bytes;
    }

    private static List<PbField> pbDecode(byte[] buf) {
        List<PbField> out = new ArrayList<PbField>();
        int[] pos = {0};
        try {
            while (pos[0] < buf.length) {
                long key = readVarint(buf, pos);
                PbField f = new PbField();
                f.field = (int) (key >>> 3);
                int wire = (int) (key & 7);
                if (f.field == 0) return null;
                switch (wire) {
                    case 0:
                        f.intVal = readVarint(buf, pos);
                        break;
                    case 2: {
                        long len = readVarint(buf, pos);
                        if (len < 0 || pos[0] + len > buf.length) return null;
                        f.bytes = Arrays.copyOfRange(buf, pos[0], pos[0] + (int) len);
                        pos[0] += (int) len;
                        break;
                    }
                    case 1:
                        pos[0] = Math.min(pos[0] + 8, buf.length);
                        break;
                    case 5:
                        pos[0] = Math.min(pos[0] + 4, buf.length);
                        break;
                    default:
                        return null;
                }
                out.add(f);
            }
        } catch (IllegalArgumentException e) {
            return null;
        }
        return out;
    }

    private static long readVarint(byte[] buf, int[] pos) {
        long result = 0;
        int shift = 0;
        while (true) {
            if (pos[0] >= buf.length) throw new IllegalArgumentException("truncated");
            int b = buf[pos[0]++] & 0xFF;
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return result;
            shift += 7;
            if (shift > 63) throw new IllegalArgumentException("overflow");
        }
    }

    private static long pbInt(List<PbField> fields, int n, long fallback) {
        for (PbField f : fields) {
            if (f.field == n && f.bytes == null) return f.intVal;
        }
        return fallback;
    }

    private static byte[] pbBytes(List<PbField> fields, int n) {
        for (PbField f : fields) {
            if (f.field == n && f.bytes != null) return f.bytes;
        }
        return null;
    }

    // ---------------------------------------------------------------- helpers

    private static void status(Ctx ctx, String s) {
        if (ctx.cb != null) ctx.cb.onStatus(s);
    }

    private static JSONObject parseJsonObject(String s) {
        if (s == null) return null;
        try {
            return new JSONObject(s.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String snippet(byte[] body) {
        if (body == null || body.length == 0) return "";
        String s = new String(body, StandardCharsets.UTF_8).trim();
        if (s.isEmpty()) return "";
        if (s.length() > 200) s = s.substring(0, 200);
        return "：" + s.replaceAll("\\s+", " ");
    }

    private static String field(JSONObject ev, String key) {
        String v = ev.optString(key, "").trim();
        if (!v.isEmpty()) return v;
        JSONObject payload = ev.optJSONObject("payload");
        if (payload != null) {
            v = payload.optString(key, "").trim();
            if (!v.isEmpty()) return v;
        }
        return null;
    }

    private static boolean isSubagent(JSONObject ev, JSONObject payload) {
        JSONObject[] containers = {ev, payload};
        String[] keys = {"stream_lane", "transcript_surface"};
        for (JSONObject c : containers) {
            for (String key : keys) {
                if ("subagent".equalsIgnoreCase(c.optString(key, "").trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Containers an event may hide binding fields in, innermost first. */
    private static java.util.List<JSONObject> eventContainers(JSONObject ev) {
        java.util.List<JSONObject> out = new ArrayList<JSONObject>();
        JSONObject payload = ev.optJSONObject("payload");
        JSONObject[] seeds = {payload, ev,
                payload == null ? null : payload.optJSONObject("message"),
                ev.optJSONObject("message")};
        for (JSONObject c : seeds) {
            if (c == null) continue;
            out.add(c);
            JSONObject meta = c.optJSONObject("metadata");
            if (meta != null) out.add(meta);
            JSONObject chatCtx = c.optJSONObject("chat_context");
            if (chatCtx != null) out.add(chatCtx);
        }
        return out;
    }

    private static String firstField(JSONObject ev, String... keys) {
        for (String key : keys) {
            for (JSONObject c : eventContainers(ev)) {
                String v = c.optString(key, "").trim();
                if (!v.isEmpty()) return v;
            }
        }
        return null;
    }

    /**
     * Execution id used for binding/filtering. Root ids are preferred
     * everywhere; a bare execution_id on a subagent event is the
     * subagent's own id, not the root turn, so it must not filter it out.
     * The old code only looked at payload.metadata, so events carrying the
     * id at top level (or vice versa) were treated as unbound and merged.
     */
    private static String bindingExecutionId(JSONObject ev, boolean subagent) {
        String root = firstField(ev, "root_message_execution_id",
                "root_execution_id", "message_execution_id");
        if (root != null) return root;
        if (subagent) return null;
        return firstField(ev, "execution_id");
    }

    private static String originId(JSONObject ev) {
        return firstField(ev, "device_id", "client_device_id");
    }

    private static boolean userMatches(JSONObject ev, String nodeId) {
        if (nodeId == null || nodeId.isEmpty()) return false;
        String[] keys = {"node_id", "client_node_id", "request_id"};
        for (String key : keys) {
            if (nodeId.equals(firstField(ev, key))) return true;
        }
        return false;
    }

    /** Echoed user prompt text, or null when the event carries none. */
    private static String userText(JSONObject ev) {
        String v = firstField(ev, "display_text", "text", "content", "prompt");
        if (v != null && !v.trim().isEmpty()
                && !v.trim().startsWith("{") && !v.trim().startsWith("[")) {
            return v;
        }
        JSONObject payload = ev.optJSONObject("payload");
        if (payload != null) {
            JSONObject transcript = parseTranscript(payload);
            if (transcript != null) {
                JSONArray msgs = transcript.optJSONArray("messages");
                if (msgs != null) {
                    for (int i = msgs.length() - 1; i >= 0; i--) {
                        JSONObject m = msgs.optJSONObject(i);
                        if (m == null || !"user".equals(m.optString("role", ""))) {
                            continue;
                        }
                        StringBuilder sb = new StringBuilder();
                        JSONArray parts = m.optJSONArray("content");
                        if (parts != null) {
                            for (int j = 0; j < parts.length(); j++) {
                                JSONObject part = parts.optJSONObject(j);
                                if (part != null) sb.append(part.optString("text", ""));
                            }
                        }
                        if (sb.length() > 0) return sb.toString();
                        String c = m.optString("content", "").trim();
                        return c.isEmpty() ? null : c;
                    }
                }
            }
            JSONArray items = payload.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item != null && "text".equals(item.optString("type", ""))) {
                        String t = item.optString("text", "");
                        if (!t.trim().isEmpty()) return t;
                    }
                }
            }
        }
        return null;
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v;
        }
        return "";
    }

    private static boolean containsBytes(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    private static String urlEncode(String s) {
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(Character.forDigit(c >>> 4, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
            }
        }
        return sb.toString();
    }
}
