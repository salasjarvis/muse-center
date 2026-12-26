package com.musecenter.musedashboard;
import android.app.*;
import android.content.*;
import android.os.*;
import android.webkit.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

// 原生协议聊天服务：运行在各槽位独立进程内，Cookie 只在本进程内存使用，不落盘不外发不记日志。
// 流式回复通过 quad_native_slot<N>.json 回传叠话（只含回复文本与状态，不含 Cookie/令牌）。
//
// 并发/生命周期约定（v2.5.9 复查修复）：
// - 同一槽位同一时刻只跑一个请求：activeReq 在 stateLock 下交接，旧代码
//   running=false 后再取队列存在竞态，新请求与排队请求可能同时跑、互相
//   覆盖同一状态文件（串话）。
// - reqId 去重：活动/排队中已有同 reqId 的重复投递直接忽略，不重复执行。
// - action="cancel"（带 reqId 取消单个、不带取消全部）与 onDestroy 都会
//   取消活动请求、清理队列，不留孤儿请求继续耗额度/写文件。
// - 非活动请求的写文件不得覆盖活动请求的状态文件（单文件设计下以
//   保护正在流式的回复为准）。
// - 媒体保存（base64 解码+写文件）在单独的限流线程做，不阻塞流式回调；
//   终态（done/failed）写入前等保存队列排空，媒体不会丢在终态之后。
public abstract class NativeSlotService extends Service {
    abstract int slot();

    private static final int MAX_QUEUE = 5;
    private static final int MAX_MEDIA_ITEMS = 24;
    private static final long MAX_MEDIA_BYTES_PER_REQ = 64L * 1024 * 1024;
    private static final long IDLE_STOP_MS = 5 * 60_000L;

    /** One queued/active chat request and its mutable reply state. */
    static final class Req {
        final String reqId, prompt, proxy, ua, lang;
        final MuseNativeChat.Cancellation cancellation =
                new MuseNativeChat.Cancellation();
        final StringBuilder full = new StringBuilder();
        JSONArray mediaBox = new JSONArray();
        final Set<String> seenMedia = new HashSet<>();
        long mediaBytes;
        long lastWriteAt;
        volatile boolean cancelled;
        volatile boolean terminalWritten;
        Req(String reqId, String prompt, String proxy, String ua, String lang) {
            this.reqId = reqId; this.prompt = prompt;
            this.proxy = proxy == null ? "" : proxy;
            this.ua = ua == null ? "" : ua;
            this.lang = lang == null ? "" : lang;
        }
    }

    final Object stateLock = new Object();
    final ArrayDeque<Req> queue = new ArrayDeque<>();
    Req activeReq;
    volatile boolean destroyed;
    volatile long lastActive = System.currentTimeMillis();

    volatile boolean quotaRunning;
    volatile QuotaApi.Handle quotaHandle;
    String[] pendingQuota; // {proxy, ua, lang} coalesced while one is running
    long quotaGeneration;

    final Handler idleHandler = new Handler(Looper.getMainLooper());
    final Runnable idleCheck = new Runnable() { public void run() {
        synchronized (stateLock) {
            if (destroyed) return;
            if (activeReq == null && queue.isEmpty() && !quotaRunning
                    && pendingQuota == null
                    && System.currentTimeMillis() - lastActive > IDLE_STOP_MS) {
                stopSelf();
                return;
            }
        }
        idleHandler.postDelayed(this, 60_000);
    }};

    // Bounded single-thread media saver: decode/write never blocks the
    // streaming callback, and a flood of batches cannot queue unboundedly.
    final ThreadPoolExecutor mediaSaver = new ThreadPoolExecutor(
            1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(16),
            r -> { Thread t = new Thread(r, "slot-media-save");
                   t.setDaemon(true); return t; },
            new ThreadPoolExecutor.AbortPolicy());

    WebView cookieInitWeb;
    long lastMediaCleanupAt;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        String action = intent.getStringExtra("action");
        String reqId = intent.getStringExtra("reqId");
        lastActive = System.currentTimeMillis();
        idleHandler.removeCallbacks(idleCheck);
        idleHandler.postDelayed(idleCheck, 60_000);

        if ("cancel".equals(action)) {
            cancelRequest(reqId);
            return START_NOT_STICKY;
        }
        if ("cancel-quota".equals(action)) {
            synchronized (stateLock) { pendingQuota = null; quotaGeneration++; }
            QuotaApi.Handle h = quotaHandle; if (h != null) h.cancel();
            return START_NOT_STICKY;
        }
        ensureCookieStore();
        if ("quota".equals(action)) {
            runQuota(intent.getStringExtra("proxy"),
                    intent.getStringExtra("ua"),
                    intent.getStringExtra("lang"));
            return START_NOT_STICKY;
        }

        String prompt = intent.getStringExtra("prompt");
        if (reqId == null || reqId.trim().isEmpty()) {
            // No reqId = caller can never match the result file; running it
            // would be an orphan execution consuming quota invisibly.
            return START_NOT_STICKY;
        }
        Req req = new Req(reqId, prompt == null ? "" : prompt,
                intent.getStringExtra("proxy"),
                intent.getStringExtra("ua"),
                intent.getStringExtra("lang"));
        String rejectNote = null;
        boolean startNow = false;
        synchronized (stateLock) {
            if (destroyed) return START_NOT_STICKY;
            if (activeReq != null && activeReq.reqId.equals(reqId)) {
                return START_NOT_STICKY; // duplicate delivery
            }
            for (Req q : queue) {
                if (q.reqId.equals(reqId)) return START_NOT_STICKY;
            }
            if (req.prompt.trim().isEmpty()) {
                rejectNote = "消息为空";
            } else if (activeReq != null) {
                if (queue.size() >= MAX_QUEUE) {
                    rejectNote = "该账号队列已满（5条），稍后再发";
                } else {
                    queue.add(req);
                }
            } else {
                activeReq = req;
                startNow = true;
            }
        }
        if (rejectNote != null) {
            // Never overwrite the active request's state file.
            writeIfNoActive(req, "failed", "", rejectNote);
            return START_NOT_STICKY;
        }
        if (startNow) startReq(req);
        else writeIfNoActive(req, "thinking", "", "已排队，前面回复完自动发送");
        return START_NOT_STICKY;
    }

    /** Cancels one request by id, or all (active + queued) when id is null. */
    void cancelRequest(String reqId) {
        List<Req> queuedCancelled = new ArrayList<>();
        Req activeToCancel = null;
        synchronized (stateLock) {
            Iterator<Req> it = queue.iterator();
            while (it.hasNext()) {
                Req q = it.next();
                if (reqId == null || q.reqId.equals(reqId)) {
                    q.cancelled = true;
                    queuedCancelled.add(q);
                    it.remove();
                }
            }
            if (activeReq != null
                    && (reqId == null || activeReq.reqId.equals(reqId))) {
                activeToCancel = activeReq;
                activeToCancel.cancelled = true;
            }
        }
        for (Req q : queuedCancelled) {
            writeIfNoActive(q, "failed", "", "已取消");
        }
        if (activeToCancel != null) {
            activeToCancel.cancellation.cancel();
            writeTerminal(activeToCancel, "failed", snapshotText(activeToCancel),
                    "已取消", snapshotMedia(activeToCancel));
        }
    }

    void startReq(final Req req) {
        try { WebView.setDataDirectorySuffix("slot" + slot()); SlotLedger.markSuffixOk(); }
        catch (Exception ignored) {}
        Thread worker = new Thread(() -> {
            String error = null;
            boolean cancelled = false;
            try {
                writeActive(req, "connecting", "", "正在连接原生协议…", null);
                String cookie = cookieHeader();
                if (cookie.trim().isEmpty()) {
                    throw new Exception("该槽位还没有登录状态，请点「隔离页」登录一次");
                }
                if (req.cancelled) throw new MuseNativeChat.CancelledException();
                MuseNativeChat.chat(cookie, req.proxy, req.ua, req.lang, req.prompt,
                    new MuseNativeChat.Callback() {
                        public void onStatus(String s) {
                            if (req.cancelled || destroyed) return;
                            synchronized (req) {
                                writeActiveLocked(req,
                                        req.full.length() > 0 ? "streaming" : "thinking",
                                        req.full.toString(), s, req.mediaBox);
                            }
                        }
                        public void onText(String text) {
                            if (req.cancelled || destroyed) return;
                            synchronized (req) {
                                req.full.setLength(0);
                                req.full.append(text);
                                long now = System.currentTimeMillis();
                                if (now - req.lastWriteAt > 80) {
                                    req.lastWriteAt = now;
                                    writeActiveLocked(req, "streaming", text,
                                            "回复中…", req.mediaBox);
                                }
                            }
                        }
                        public void onMedia(JSONArray media) {
                            if (req.cancelled || destroyed || media == null) return;
                            // Decode + file write off the streaming thread.
                            try {
                                mediaSaver.execute(() -> saveAndPublish(req, media));
                            } catch (RejectedExecutionException rejected) {
                                // Saver saturated: drop this batch rather
                                // than block streaming or queue unboundedly.
                            }
                        }
                    }, req.cancellation);
            } catch (MuseNativeChat.CancelledException e) {
                cancelled = true;
            } catch (Exception e) {
                if (req.cancelled) cancelled = true;
                else error = e.getMessage() == null
                        ? e.getClass().getSimpleName() : e.getMessage();
            }
            // Terminal write only after queued media saves have landed,
            // otherwise done would overtake its own generated files.
            awaitMediaSaver(30_000);
            if (!destroyed) {
                if (cancelled) {
                    writeTerminal(req, "failed", snapshotText(req), "已取消",
                            snapshotMedia(req));
                } else if (error != null) {
                    writeTerminal(req, "failed", snapshotText(req), error,
                            snapshotMedia(req));
                } else {
                    writeTerminal(req, "done", snapshotText(req), "完成",
                            snapshotMedia(req));
                }
            }
            Req next = null;
            synchronized (stateLock) {
                if (activeReq == req) activeReq = null;
                lastActive = System.currentTimeMillis();
                if (!destroyed && !queue.isEmpty()) {
                    next = queue.poll();
                    activeReq = next;
                }
            }
            if (next != null) startReq(next);
        }, "slot-native-chat");
        worker.setDaemon(true);
        try {
            worker.start();
        } catch (Exception e) {
            writeTerminal(req, "failed", "", "原生服务启动失败", null);
            Req next = null;
            synchronized (stateLock) {
                if (activeReq == req) activeReq = null;
                if (!destroyed && !queue.isEmpty()) {
                    next = queue.poll();
                    activeReq = next;
                }
            }
            if (next != null) startReq(next);
        }
    }

    String snapshotText(Req req) {
        synchronized (req) { return req.full.toString(); }
    }

    JSONArray snapshotMedia(Req req) {
        synchronized (req) { return req.mediaBox; }
    }

    void saveAndPublish(Req req, JSONArray media) {
        if (req.cancelled || destroyed) return;
        JSONArray saved = saveMedia(req, media);
        synchronized (req) {
            req.mediaBox = mergeMedia(req.mediaBox, saved);
            if (!req.terminalWritten) {
                writeActiveLocked(req,
                        req.full.length() > 0 ? "streaming" : "thinking",
                        req.full.toString(), "生成文件已同步", req.mediaBox);
            }
        }
    }

    void awaitMediaSaver(long timeoutMs) {
        try {
            CountDownLatch drained = new CountDownLatch(1);
            mediaSaver.execute(drained::countDown);
            drained.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // Rejected/interrupted: terminal write proceeds; late saves
            // check terminalWritten and will not resurrect the state.
        }
    }

    @Override public void onDestroy() {
        List<Req> queued;
        Req active;
        synchronized (stateLock) {
            destroyed = true;
            queued = new ArrayList<>(queue);
            queue.clear();
            active = activeReq;
            pendingQuota = null;
            quotaGeneration++;
        }
        for (Req q : queued) q.cancelled = true;
        if (active != null) {
            active.cancelled = true;
            active.cancellation.cancel();
            writeTerminal(active, "failed", snapshotText(active), "已取消",
                    snapshotMedia(active));
        }
        { QuotaApi.Handle h = quotaHandle; if (h != null) h.cancel(); }
        idleHandler.removeCallbacks(idleCheck);
        mediaSaver.shutdownNow();
        if (cookieInitWeb != null) {
            try {
                cookieInitWeb.stopLoading();
                cookieInitWeb.destroy();
            } catch (Exception ignored) {}
            cookieInitWeb = null;
        }
        super.onDestroy();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW && cookieInitWeb != null) {
            // CookieManager data persists without the init WebView.
            try {
                cookieInitWeb.stopLoading();
                cookieInitWeb.destroy();
            } catch (Exception ignored) {}
            cookieInitWeb = null;
        }
    }

    void ensureCookieStore() {
        // 冷启动进程没建过 WebView 时 CookieManager 读不到已存 Cookie，先初始化数据目录
        try { WebView.setDataDirectorySuffix("slot" + slot()); SlotLedger.markSuffixOk(); }
        catch (Exception ignored) {}
        if (cookieInitWeb == null) {
            try {
                cookieInitWeb = new WebView(this);
                CookieManager.getInstance().setAcceptCookie(true);
            } catch (Exception ignored) {}
        }
    }

    String cookieHeader() {
        // 只取主站 Cookie：合并 www 会用 www 的同名 Cookie 覆盖主站登录凭据
        try {
            String cc = CookieManager.getInstance().getCookie("https://muse.ai/");
            return cc == null ? "" : cc;
        } catch (Exception ignored) { return ""; }
    }

    // 额度接口真实读取：本槽位进程内取 Cookie 查询，结果写 quota_slot<N>.txt 供叠话汇总。
    // 运行中再来的请求合并为一次补跑（旧代码直接丢弃，调用方只能等看门狗）。
    void runQuota(String proxy, String ua, String lang) {
        final long gen;
        synchronized (stateLock) {
            if (destroyed) return;
            if (quotaRunning) {
                pendingQuota = new String[]{proxy, ua, lang};
                return;
            }
            quotaRunning = true;
            gen = ++quotaGeneration;
        }
        try { WebView.setDataDirectorySuffix("slot" + slot()); SlotLedger.markSuffixOk(); }
        catch (Exception ignored) {}
        Thread t = new Thread(() -> {
            try {
                String useUa = ua == null ? "" : ua.trim();
                if (useUa.isEmpty()) {
                    String defUa = "";
                    try { defUa = WebSettings.getDefaultUserAgent(this); }
                    catch (Exception ignored) {}
                    String chromeVer = "120.0.0.0";
                    java.util.regex.Matcher cm = java.util.regex.Pattern
                            .compile("Chrome/([0-9.]+)").matcher(defUa);
                    if (cm.find()) chromeVer = cm.group(1);
                    useUa = "Mozilla/5.0 (Linux; Android " + Build.VERSION.RELEASE
                            + "; " + Build.MODEL + ") AppleWebKit/537.36 (KHTML, "
                            + "like Gecko) Chrome/" + chromeVer + " Mobile Safari/537.36";
                }
                // 冷启动 Cookie 库异步加载：轮询等登录 Cookie 出现（最多5秒）
                String cookie = "";
                long waitEnd = System.currentTimeMillis() + 5000;
                while (true) {
                    cookie = cookieHeader();
                    if (!cookie.trim().isEmpty()) break;
                    if (System.currentTimeMillis() >= waitEnd) break;
                    try { Thread.sleep(300); } catch (Exception ignored) {}
                }
                QuotaApi.Handle handle = new QuotaApi.Handle();
                quotaHandle = handle;
                JSONObject r = cookie.trim().isEmpty()
                        ? new JSONObject().put("ok", false)
                            .put("error", "该槽位未登录：等了5秒仍无登录 Cookie，请点「隔离页」登录一次")
                        : QuotaApi.fetch(handle, cookie,
                            proxy == null ? "" : proxy, useUa,
                            lang == null ? "" : lang,
                            System.currentTimeMillis() + 45000, null,
                            sc -> { try {
                                CookieManager.getInstance().setCookie("https://muse.ai/", sc,
                                        v -> CookieManager.getInstance().flush());
                            } catch (Exception ignored) {} });
                JSONObject q = new JSONObject();
                q.put("ts", System.currentTimeMillis());
                if (r.optBoolean("ok")) {
                    if (r.has("used")) q.put("used", r.optInt("used"));
                    if (r.optBoolean("unlimited", false)) q.put("unlimited", true);
                    if (r.has("extra")) q.put("extra", r.optDouble("extra"));
                    if (r.has("reset")) q.put("reset", r.optLong("reset"));
                    if (r.has("plan")) q.put("plan", r.optString("plan"));
                    q.put("source", "api");
                } else {
                    q.put("source", "api-failed");
                    q.put("error", r.optString("error", "额度接口读取失败"));
                }
                writeQuotaIfCurrent(gen, q);
            } catch (Exception e) {
                // 明示失败，不让叠话等 45 秒看门狗才知道
                try {
                    JSONObject q = new JSONObject();
                    q.put("ts", System.currentTimeMillis());
                    q.put("source", "api-failed");
                    q.put("error", "额度读取失败：" + (e.getMessage() == null
                            ? e.getClass().getSimpleName() : e.getMessage()));
                    writeQuotaIfCurrent(gen, q);
                } catch (Exception ignored) {}
            } finally {
                String[] again = null;
                synchronized (stateLock) {
                    quotaRunning = false;
                    lastActive = System.currentTimeMillis();
                    if (!destroyed && pendingQuota != null) {
                        again = pendingQuota;
                        pendingQuota = null;
                    }
                }
                if (again != null) runQuota(again[0], again[1], again[2]);
            }
        }, "slot-quota");
        t.setDaemon(true);
        t.start();
    }

    void writeQuotaIfCurrent(long gen, JSONObject q) {
        synchronized (stateLock) {
            if (destroyed || gen != quotaGeneration) return;
        }
        writeFileAtomic("quota_slot" + slot() + ".txt", q.toString());
    }

    void writeFileAtomic(String name, String content) {
        File tmp = new File(getFilesDir(),
                name + "." + Thread.currentThread().getId() + "."
                        + System.nanoTime() + ".tmp");
        File dst = new File(getFilesDir(), name);
        try {
            try (FileOutputStream os = new FileOutputStream(tmp)) {
                os.write(content.getBytes("UTF-8"));
            }
            if (!tmp.renameTo(dst)) {
                try (FileOutputStream os = new FileOutputStream(dst)) {
                    os.write(content.getBytes("UTF-8"));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    // Merge incremental media batches, dedupe by file/url/kind+name, capped.
    JSONArray mergeMedia(JSONArray oldArr, JSONArray add) {
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        JSONArray[] both = {oldArr, add};
        for (JSONArray arr : both) {
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.optJSONObject(i);
                if (m == null) continue;
                String key = m.optString("file");
                if (key.isEmpty()) key = m.optString("url");
                if (key.isEmpty()) key = m.optString("kind") + "|"
                        + m.optString("name") + "|" + m.optString("error");
                if (seen.add(key)) out.put(m);
            }
        }
        if (out.length() <= MAX_MEDIA_ITEMS) return out;
        // Over cap: keep real files, drop error placeholders first.
        JSONArray kept = new JSONArray();
        for (int i = 0; i < out.length() && kept.length() < MAX_MEDIA_ITEMS; i++) {
            JSONObject m = out.optJSONObject(i);
            if (m != null && m.optString("error").isEmpty()) kept.put(m);
        }
        for (int i = 0; i < out.length() && kept.length() < MAX_MEDIA_ITEMS; i++) {
            JSONObject m = out.optJSONObject(i);
            if (m != null && !m.optString("error").isEmpty()) kept.put(m);
        }
        return kept;
    }

    // 生成文件存 shared/（FileShareProvider 可打开），历史里只存文件名不存 base64。
    // Runs on the media saver thread only.
    JSONArray saveMedia(Req req, JSONArray media) {
        JSONArray out = new JSONArray();
        if (media == null) return out;
        File base = getExternalFilesDir(null);
        if (base == null) base = getFilesDir();
        File dir = new File(base, "shared");
        dir.mkdirs();
        int limit = Math.min(media.length(), MAX_MEDIA_ITEMS);
        for (int i = 0; i < limit; i++) {
            JSONObject m = media.optJSONObject(i);
            if (m == null) continue;
            // Dedupe before decoding: the same item re-emitted must not
            // write another UUID file each time.
            String data = m.optString("data");
            String dedupeKey = !data.isEmpty()
                    ? "data:" + data.length() + ":" + data.hashCode()
                    : "url:" + m.optString("url") + "|" + m.optString("name")
                            + "|" + m.optString("error");
            synchronized (req) {
                if (!req.seenMedia.add(dedupeKey)) continue;
            }
            JSONObject item = new JSONObject();
            try {
                item.put("kind", m.optString("kind", "file"));
                item.put("name", m.optString("name", "生成文件"));
                item.put("mime", m.optString("mime", "application/octet-stream"));
                if (m.has("url")) item.put("url", m.optString("url"));
                if (m.has("error")) item.put("error", m.optString("error"));
                if (!data.isEmpty()) {
                    long approx = (long) data.length() * 3 / 4;
                    boolean over;
                    synchronized (req) {
                        over = req.mediaBytes + approx > MAX_MEDIA_BYTES_PER_REQ;
                        if (!over) req.mediaBytes += approx;
                    }
                    if (over || approx > 25L * 1024 * 1024) {
                        item.put("error", "生成文件太大，未保存，可点隔离页查看");
                    } else {
                        byte[] bytes = android.util.Base64.decode(data,
                                android.util.Base64.DEFAULT);
                        String safe = m.optString("name", "生成文件")
                                .replaceAll("[\\/:*?\"<>|]", "_");
                        if (safe.isEmpty()) safe = "生成文件";
                        if (safe.length() > 80) safe = safe.substring(0, 80);
                        String fname = "quad_media_" + System.currentTimeMillis()
                                + "_" + UUID.randomUUID() + "_" + safe;
                        File f = new File(dir, fname);
                        try (FileOutputStream os = new FileOutputStream(f)) {
                            os.write(bytes);
                        }
                        item.put("file", fname);
                    }
                }
            } catch (Exception e) {
                try { item.put("error", "生成文件保存失败，可点隔离页查看"); }
                catch (Exception ignored) {}
            }
            out.put(item);
        }
        // 清理旧生成文件，只留最近 200 个；最多一分钟扫一次目录。
        long now = System.currentTimeMillis();
        if (now - lastMediaCleanupAt > 60_000) {
            lastMediaCleanupAt = now;
            try {
                File[] files = dir.listFiles((d, n) -> n.startsWith("quad_media_"));
                if (files != null && files.length > 200) {
                    Arrays.sort(files, (a, b) ->
                            Long.compare(a.lastModified(), b.lastModified()));
                    for (int i = 0; i < files.length - 200; i++) files[i].delete();
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    final Object writeLock = new Object();

    /** Writes only if this req is still the active one. Caller holds req lock. */
    void writeActiveLocked(Req req, String state, String text, String note,
                           JSONArray media) {
        synchronized (writeLock) {
            synchronized (stateLock) {
                if (activeReq != req || req.terminalWritten) return;
            }
            writeState(req.reqId, state, text, note, media);
        }
    }

    void writeActive(Req req, String state, String text, String note,
                     JSONArray media) {
        synchronized (writeLock) {
            synchronized (stateLock) {
                if (activeReq != req || req.terminalWritten) return;
            }
            writeState(req.reqId, state, text, note, media);
        }
    }

    /** Terminal state is written at most once per request. */
    void writeTerminal(Req req, String state, String text, String note,
                       JSONArray media) {
        synchronized (writeLock) {
            synchronized (stateLock) {
                if (req.terminalWritten) return;
                // A superseded request must not overwrite the new active
                // request's file; its own terminal state is moot by then.
                if (activeReq != null && activeReq != req) {
                    req.terminalWritten = true;
                    return;
                }
                req.terminalWritten = true;
            }
            writeState(req.reqId, state, text, note, media);
        }
    }

    /** Queued/rejected feedback, only when nothing is streaming. */
    void writeIfNoActive(Req req, String state, String text, String note) {
        synchronized (writeLock) {
            synchronized (stateLock) {
                if (activeReq != null) return;
            }
            writeState(req.reqId, state, text, note, null);
        }
    }

    void writeState(String reqId, String state, String text, String note,
                    JSONArray media) {
        try {
            JSONObject o = new JSONObject();
            o.put("reqId", reqId == null ? "" : reqId);
            o.put("state", state);
            o.put("text", text == null ? "" : text);
            o.put("note", note == null ? "" : note);
            if (media != null && media.length() > 0) o.put("media", media);
            o.put("ts", System.currentTimeMillis());
            writeFileAtomic("quad_native_slot" + slot() + ".json", o.toString());
        } catch (Exception ignored) {}
    }
}
