package com.musecenter.cardkeyadmin;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * 在线更新模块 v2（以后所有手机软件复用：改 APP_ID/APP_NAME 与令牌来源即可；
 * 电脑版按同一口径实现：双清单都查取最高、防缓存、只升不降，见接入说明）。
 * 清单：电脑服务器 GET /api/updates?app=<APP_ID>（成员令牌）；
 * 兜底：直链清单 JSON（服务器未升级/连不上时仍能更新）。
 * 两份清单每次都查、取 version_code 最高者：任一份滞后都挡不住新版，
 * 无论当前哪个旧版本，只要最高版更高就能升级。清单请求带时间戳防缓存参数
 * + no-cache 请求头，防 CDN/代理缓存旧清单。
 * 流程：启动/前台定时检查 → 有新版弹窗（版本号+更新内容+大小）→ 一键下载
 * （系统/代理线路失败自动切直连）→ 进度 → 校验大小+SHA256 → 调系统安装器覆盖安装。
 * 安卓覆盖安装必须用户在系统界面点确认，不能静默；同签名+versionCode 递增才可覆盖。
 */
public final class UpdateChecker {
    static final String APP_ID = "cardkey-admin";
    static final String APP_NAME = "卡密管理";
    private static final String PC_BASE = "https://你的服务器地址.example.com";
    private static final String FALLBACK_MANIFEST =
            "https://你的下载直链.example.com/download/updates-cardkey-admin.json";
    private static final long CHECK_INTERVAL_MS = 5 * 60 * 1000L;      // 自动检查节流 1 小时（原6h会错过刚发布的新版）
    private static final long SNOOZE_MS = 24L * 3600 * 1000;          // 稍后 24 小时
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static volatile boolean checking = false, dialogShowing = false;
    /** UA 版本段：check() 时从 PackageManager versionName 注入，与 manifest 同源，不写死。 */
    private static volatile String appVersionName = "";

    private UpdateChecker() {}

    private static SharedPreferences prefs(Activity a) {
        return a.getSharedPreferences("cfg", Activity.MODE_PRIVATE);
    }

    static long currentCode(Activity a) {
        try {
            PackageInfo pi = a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return -1; }
    }

    static String currentName(Activity a) {
        try {
            return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
        } catch (Exception e) { return "?"; }
    }

    /** 启动/回前台调用：节流内不查；查到新版弹窗，不重建页面、不跳屏。 */
    public static void maybeCheck(Activity a) { check(a, false); }

    /** 手动检查（更多页按钮）：无新版/失败都明示。 */
    public static void checkManual(Activity a) { check(a, true); }

    private static void check(final Activity a, final boolean manual) {
        if (a == null || a.isFinishing() || checking || dialogShowing) return;
        appVersionName = currentName(a);
        SharedPreferences p = prefs(a);
        long now = System.currentTimeMillis();
        if (!UpdateLogic.shouldCheck(p.getLong("upd_last_check", 0), now, CHECK_INTERVAL_MS, manual)) return;
        checking = true;
        final String token = Api.token == null ? "" : Api.token; // 电脑清单需成员/老板令牌；无令牌靠兜底清单
        new Thread(() -> {
            JSONObject entry = null; String err = null;
            try { entry = fetchManifest(token); }
            catch (Exception e) { err = e.getMessage(); }
            checking = false;
            // 失败只节流5分钟重试，成功才记1小时，避免发布前查过就长时间看不到新版
            long stamp = entry != null ? System.currentTimeMillis()
                    : System.currentTimeMillis() - CHECK_INTERVAL_MS + 5L * 60 * 1000;
            prefs(a).edit().putLong("upd_last_check", stamp).apply();
            final JSONObject e2 = entry; final String err2 = err;
            UI.post(() -> {
                if (a.isFinishing()) return;
                if (e2 == null) {
                    if (manual) toast(a, "检查更新失败：" + (err2 == null ? "连不上服务器" : err2) + "，稍后重试");
                    return;
                }
                long latest = e2.optLong("version_code", -1);
                long cur = currentCode(a);
                if (!UpdateLogic.hasUpdate(cur, latest)) {
                    if (manual) toast(a, "已是最新版 v" + currentName(a));
                    return;
                }
                boolean force = UpdateLogic.isForce(e2.optBoolean("force"), cur, e2.optLong("min_code", 0));
                if (!manual && !force && UpdateLogic.snoozed(latest,
                        prefs(a).getLong("upd_snooze_code", -1),
                        prefs(a).getLong("upd_snooze_until", 0), System.currentTimeMillis())) return;
                showUpdateDialog(a, e2, force);
            });
        }).start();
    }

    private static JSONObject fetchManifest(String token) throws Exception {
        // 双清单都查、取 version_code 最高者：电脑清单滞后（如停在旧版）时
        // 不能先到先得，否则会挡住兜底清单的新版（v2.9.19 更新不到 v2.9.21 根因）。
        String bust = "&t=" + System.currentTimeMillis();
        String[] urls = {PC_BASE + "/api/updates?app=" + APP_ID + bust,
                FALLBACK_MANIFEST + "?t=" + System.currentTimeMillis()};
        Exception last = null;
        JSONObject best = null;
        for (String url : urls) {
            for (boolean direct : new boolean[]{false, true}) {
                try {
                    String text = httpGetText(url, direct, url.startsWith(PC_BASE) ? token : "");
                    JSONObject j = new JSONObject(text);
                    JSONObject entry = j.optJSONObject("update");
                    if (entry == null && j.has("version_code")) entry = j;
                    if (entry != null && UpdateLogic.entryUsable(
                            entry.optLong("version_code", -1), entry.optString("url", ""))) {
                        // 取最高：严格更高才替换（相等保留先查的电脑清单）
                        if (best == null || entry.optLong("version_code", -1)
                                > best.optLong("version_code", -1))
                            best = entry;
                        break; // 该清单已拿到，不必再试直连；继续查另一份清单比版本
                    }
                    last = new Exception("清单为空");
                } catch (Exception e) { last = e; }
            }
        }
        if (best != null) return best;
        throw last == null ? new Exception("连不上服务器") : last;
    }

    private static String httpGetText(String url, boolean direct, String token) throws Exception {
        HttpURLConnection c = open(url, direct, 5000, 10000);
        if (token != null && !token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String text = readAll(is, 1024 * 1024);
        c.disconnect();
        if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
        return text;
    }

    private static HttpURLConnection open(String url, boolean direct, int connectMs, int readMs) throws Exception {
        URL u = new URL(url);
        HttpURLConnection c = (HttpURLConnection) (direct ? u.openConnection(Proxy.NO_PROXY) : u.openConnection());
        c.setConnectTimeout(connectMs);
        c.setReadTimeout(readMs);
        c.setInstanceFollowRedirects(true);
        c.setUseCaches(false);
        // 防缓存：清单另带 ?t= 时间戳；下载同名文件也不能吃 CDN/代理旧缓存
        c.setRequestProperty("Cache-Control", "no-cache, no-store");
        c.setRequestProperty("Pragma", "no-cache");
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) MuseUpdate/"
                + (appVersionName == null || appVersionName.isEmpty() ? "2" : appVersionName));
        return c;
    }

    private static String readAll(InputStream is, int max) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while ((n = is.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > max) throw new Exception("清单过大");
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void showUpdateDialog(final Activity a, final JSONObject e, boolean force) {
        if (dialogShowing) return;
        dialogShowing = true;
        String ver = e.optString("version_name", "?");
        String notes = e.optString("notes", "").trim();
        String msg = "当前 v" + currentName(a) + " → 新版 v" + ver
                + "\n大小 " + UpdateLogic.formatSize(e.optLong("size", -1))
                + (notes.isEmpty() ? "" : "\n\n更新内容：\n" + notes)
                + "\n\n下载后会打开系统安装界面，点确认即可覆盖安装，数据不丢。";
        AlertDialog.Builder b = new AlertDialog.Builder(a)
                .setTitle(APP_NAME + "有新版 v" + ver)
                .setMessage(msg)
                .setCancelable(!force)
                .setPositiveButton("立即更新", (d, w) -> { dialogShowing = false; downloadAndInstall(a, e); });
        if (!force) b.setNegativeButton("稍后", (d, w) -> {
            dialogShowing = false;
            prefs(a).edit().putLong("upd_snooze_code", e.optLong("version_code", -1))
                    .putLong("upd_snooze_until", System.currentTimeMillis() + SNOOZE_MS).apply();
        });
        AlertDialog dlg = b.create();
        dlg.setOnDismissListener(d -> dialogShowing = false);
        dlg.show();
    }

    private static void downloadAndInstall(final Activity a, final JSONObject e) {
        String url = e.optString("url", "").trim();
        if (!UpdateLogic.urlOk(url)) { toast(a, "更新地址不合法，已停止"); return; }
        final String fullUrl = UpdateLogic.bustUrl(
                url.startsWith("/download/") ? PC_BASE + url : url, System.currentTimeMillis());
        final long expectSize = e.optLong("size", -1);
        final String expectSha = e.optString("sha256", "");
        final String token = Api.token == null ? "" : Api.token;

        final ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        final TextView tv = new TextView(a);
        tv.setText("准备下载…");
        android.widget.LinearLayout box = new android.widget.LinearLayout(a);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (20 * a.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(tv); box.addView(bar);
        final AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle("下载新版 v" + e.optString("version_name", ""))
                .setView(box).setCancelable(false).create();
        dlg.show();

        new Thread(() -> {
            File out = null; String err = null;
            for (boolean direct : new boolean[]{false, true}) {
                try {
                    out = downloadApk(a, fullUrl, direct, e.optLong("version_code", -1),
                            fullUrl.startsWith(PC_BASE) ? token : "", expectSize,
                            (done, total) -> UI.post(() -> {
                                int pct = UpdateLogic.percent(done, total > 0 ? total : expectSize);
                                if (pct >= 0) { bar.setIndeterminate(false); bar.setProgress(pct); }
                                else bar.setIndeterminate(true);
                                tv.setText("已下载 " + UpdateLogic.formatSize(done)
                                        + (expectSize > 0 ? " / " + UpdateLogic.formatSize(expectSize) : "")
                                        + (pct >= 0 ? "（" + pct + "%）" : ""));
                            }));
                    err = null; break;
                } catch (Exception ex) { err = ex.getMessage(); }
            }
            final File apk = out; final String err2 = err;
            UI.post(() -> {
                dlg.dismiss();
                if (apk == null) {
                    new AlertDialog.Builder(a).setTitle("下载失败")
                            .setMessage((err2 == null ? "网络错误" : err2) + "\n可检查网络/代理后重试。")
                            .setPositiveButton("重试", (d, w) -> downloadAndInstall(a, e))
                            .setNegativeButton("取消", null).show();
                    return;
                }
                verifyAndInstall(a, e, apk, expectSize, expectSha);
            });
        }).start();
    }

    private interface Progress { void on(long done, long total); }

    private static File downloadApk(Activity a, String url, boolean direct, long manifestCode, String token,
                                    long expectSize, Progress prog) throws Exception {
        HttpURLConnection c = open(url, direct, 8000, 30000);
        if (token != null && !token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
        int code = c.getResponseCode();
        if (code < 200 || code >= 300) { c.disconnect(); throw new Exception("下载 HTTP " + code); }
        long total = c.getContentLengthLong();
        File dir = a.getExternalFilesDir(null);
        if (dir == null) dir = a.getFilesDir();
        File shared = new File(dir, "shared");
        if (!shared.exists() && !shared.mkdirs()) throw new Exception("无法创建下载目录");
        // 先删旧更新包（含固定名旧版残留），再用每版唯一文件名落盘，
        // 防系统安装器按固定文件名/URI 缓存旧包、把新包误判降级。
        File[] olds = shared.listFiles((d, n) -> n.startsWith("update-" + APP_ID));
        if (olds != null) for (File f : olds) f.delete();
        String name = UpdateLogic.uniqueUpdateName(APP_ID, manifestCode, System.currentTimeMillis());
        File out = new File(shared, name);
        File tmp = new File(shared, name + ".part");
        long done = 0;
        try (InputStream is = c.getInputStream(); FileOutputStream fos = new FileOutputStream(tmp)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = is.read(buf)) > 0) {
                fos.write(buf, 0, n); done += n;
                if (expectSize > 0 && done > expectSize + 1024 * 1024) throw new Exception("文件大小异常，已停止");
                prog.on(done, total);
            }
        } finally { c.disconnect(); }
        if (out.exists() && !out.delete()) throw new Exception("旧安装包占用");
        if (!tmp.renameTo(out)) throw new Exception("保存安装包失败");
        return out;
    }

    private static void verifyAndInstall(final Activity a, final JSONObject e, final File apk,
                                         final long expectSize, final String expectSha) {
        new Thread(() -> {
            String err = null;
            try {
                if (!UpdateLogic.sizeOk(expectSize, apk.length()))
                    err = "大小校验不过（期望 " + expectSize + "，实际 " + apk.length() + "），已删除重下";
                else if (!UpdateLogic.shaOk(expectSha, sha256(apk)))
                    err = "SHA256 校验不过，文件可能损坏或被篡改，已删除重下";
                else err = archiveError(a, e, apk); // 包内版本/包名/签名，不过不进安装器
            } catch (Exception ex) { err = "校验失败：" + ex.getMessage(); }
            final String err2 = err;
            UI.post(() -> {
                if (err2 != null) {
                    apk.delete();
                    new AlertDialog.Builder(a).setTitle("校验失败").setMessage(err2)
                            .setPositiveButton("重新下载", (d, w) -> downloadAndInstall(a, e))
                            .setNegativeButton("取消", null).show();
                    return;
                }
                install(a, apk);
            });
        }).start();
    }


    /** 进安装器前最后一道：解析下载包自身，包名须一致、包内 versionCode 须 > 已装且 == 清单、
     *  签名证书须与已装一致；任一不符返回明示原因（调用方删包重下），绝不把旧包交给安装器。 */
    private static String archiveError(Activity a, JSONObject e, File apk) {
        long manifestCode = e.optLong("version_code", -1);
        long installed = currentCode(a);
        PackageInfo arc = a.getPackageManager().getPackageArchiveInfo(
                apk.getAbsolutePath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (arc == null) return "下载包解析失败（文件损坏），已删除重下";
        if (!a.getPackageName().equals(arc.packageName))
            return "下载包包名不符（" + arc.packageName + "），已删除重下";
        long arcCode = Build.VERSION.SDK_INT >= 28 ? arc.getLongVersionCode() : arc.versionCode;
        if (!UpdateLogic.archiveUsable(installed, manifestCode, arcCode))
            return "下载到的包内版本 v" + arc.versionName + "（" + arcCode + "）不高于已装 v"
                    + currentName(a) + "（" + installed + "）或与清单（" + manifestCode
                    + "）不一致，疑似缓存旧包，已删除重下";
        try {
            PackageInfo cur = a.getPackageManager().getPackageInfo(
                    a.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (!certDigests(cur).equals(certDigests(arc)))
                return "下载包签名与已装不一致，已删除重下";
        } catch (Exception ex) { return "签名校验失败：" + ex.getMessage() + "，已删除重下"; }
        return null;
    }

    private static java.util.Set<String> certDigests(PackageInfo pi) throws Exception {
        java.util.Set<String> out = new java.util.TreeSet<>();
        Signature[] sigs = pi.signingInfo == null ? null : pi.signingInfo.getApkContentsSigners();
        if (sigs != null) for (Signature sig : sigs) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest(sig.toByteArray()))
                sb.append(String.format(Locale.ROOT, "%02x", x));
            out.add(sb.toString());
        }
        return out;
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream is = new FileInputStream(f)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = is.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(String.format(Locale.ROOT, "%02x", x));
        return sb.toString();
    }

    private static void install(Activity a, File apk) {
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(a).setTitle("需要允许安装")
                    .setMessage("在线更新需允许「" + APP_NAME + "」安装应用。点去设置打开开关，回来再点立即更新。")
                    .setPositiveButton("去设置", (d, w) -> {
                        try {
                            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + a.getPackageName())));
                        } catch (Exception ex) { toast(a, "打开设置失败：" + ex.getMessage()); }
                    })
                    .setNegativeButton("取消", null).show();
            return;
        }
        try {
            Uri uri = Uri.parse("content://" + FileShareProvider.AUTHORITY + "/" + apk.getName());
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setDataAndType(uri, "application/vnd.android.package-archive");
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(it);
            toast(a, "已打开系统安装界面，点确认覆盖安装");
        } catch (Exception ex) {
            toast(a, "打开安装界面失败：" + ex.getMessage());
        }
    }

    private static void toast(Activity a, String s) {
        Toast.makeText(a, s, Toast.LENGTH_LONG).show();
    }
}
