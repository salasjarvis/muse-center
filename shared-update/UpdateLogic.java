package com.musecenter.musedashboard;

import java.util.Locale;

/** 在线更新纯逻辑（无 Android 依赖，可 JVM 单测；以后所有软件复用同一口径）。 */
public final class UpdateLogic {
    private UpdateLogic() {}

    /** 清单 version_code 大于当前才算有新版；相等/更低/非法都不弹。 */
    public static boolean hasUpdate(long currentCode, long latestCode) {
        return currentCode > 0 && latestCode > currentCode;
    }

    /** 双清单取更高 version_code：电脑清单可能滞后，不能先到先得挡住兜底新版。
     *  无论手机/电脑、当前哪个旧版本，只要清单最高版更高就能升级。 */
    public static long pickHigherCode(long a, long b) { return Math.max(a, b); }

    /** 清单条目可用：version_code 合法且下载地址合法；坏条目不挡另一份清单的好条目。 */
    public static boolean entryUsable(long versionCode, String url) {
        return versionCode > 0 && urlOk(url);
    }

    /** 发布只升不降：新 version_code 必须严格大于两清单现有最高（相等也拒绝重发覆盖）。 */
    public static boolean canPublish(long newCode, long existingHighestCode) {
        return newCode > 0 && newCode > existingHighestCode;
    }

    /** 发布双同步校验：回读两清单 version_code 都等于新版才算成功，任一不一致/读不到(-1)都失败。 */
    public static boolean manifestsAgree(long pcCode, long fallbackCode, long expectedCode) {
        return expectedCode > 0 && pcCode == expectedCode && fallbackCode == expectedCode;
    }

    /** force=true 或当前低于 min_code 时强制（不给稍后）。 */
    public static boolean isForce(boolean force, long currentCode, long minCode) {
        return force || (minCode > 0 && currentCode < minCode);
    }

    /** 稍后提醒：同一 version_code 在 snoozeUntil 前不重复弹；新版本不受旧稍后影响。 */
    public static boolean snoozed(long latestCode, long snoozeCode, long snoozeUntilMs, long nowMs) {
        return latestCode == snoozeCode && nowMs < snoozeUntilMs;
    }

    /** 自动检查节流：距上次检查不足 interval 不重复查；手动检查绕过。 */
    public static boolean shouldCheck(long lastCheckMs, long nowMs, long intervalMs, boolean manual) {
        if (manual) return true;
        return lastCheckMs <= 0 || nowMs - lastCheckMs >= intervalMs;
    }

    public static boolean sizeOk(long expected, long actual) {
        return expected > 0 && actual == expected;
    }

    public static boolean shaOk(String expected, String actual) {
        if (expected == null || actual == null) return false;
        String e = expected.trim().toLowerCase(Locale.ROOT);
        String a = actual.trim().toLowerCase(Locale.ROOT);
        return e.length() == 64 && e.equals(a);
    }

    public static String formatSize(long bytes) {
        if (bytes < 0) return "未知大小";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.2f MB", bytes / 1048576.0);
    }

    /** 下载进度百分比：总大小未知回 -1（界面显示已下载量）。 */
    public static int percent(long done, long total) {
        if (total <= 0) return -1;
        long p = done * 100 / total;
        if (p < 0) return 0;
        if (p > 100) return 100;
        return (int) p;
    }


    /** 进安装器前包内校验：下载包自身 versionCode 必须 > 已装且 == 清单 version_code。
     *  清单说新版、包里却是旧版（缓存/清单指向旧包）一律拒绝，删包重下，不进安装器。 */
    public static boolean archiveUsable(long installedCode, long manifestCode, long archiveCode) {
        return installedCode > 0 && archiveCode > installedCode && archiveCode == manifestCode;
    }

    /** 下载文件名每版每时刻唯一：固定名 update-<app>.apk 会被系统安装器按名/URI 缓存旧包解析结果，
     *  新包下载完仍按旧包判定降级（卡密管理 1.2.6 已装、更新 1.2.7 却提示已装更高版本根因）。 */
    public static String uniqueUpdateName(String appId, long versionCode, long nowMs) {
        return "update-" + appId + "-" + versionCode + "-" + nowMs + ".apk";
    }

    /** 下载地址加防缓存参数：清单防了缓存、安装包直链不防，CDN/代理可能回旧包。 */
    public static String bustUrl(String url, long nowMs) {
        return url + (url.contains("?") ? "&" : "?") + "t=" + nowMs;
    }

    /** 清单 URL 只认 https 直链或电脑服务器 /download/ 相对路径。 */
    public static boolean urlOk(String url) {
        if (url == null) return false;
        String u = url.trim();
        return (u.startsWith("https://") || u.startsWith("/download/")) && !u.contains("..");
    }
}
