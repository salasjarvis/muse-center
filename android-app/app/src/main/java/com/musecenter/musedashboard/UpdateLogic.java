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

    /** 下载包内 versionCode 必须等于清单且高于已装版，否则是旧包/缓存包，禁止进安装器。 */
    public static boolean packageOk(long manifestCode, long archiveCode, long currentCode) {
        return manifestCode > currentCode && archiveCode == manifestCode;
    }

    /** 签名指纹必须与已装版一致（群审查 P0-1：防签名不一致包进安装器）。 */
    public static boolean signatureOk(String installedCertSha256, String archiveCertSha256) {
        if (installedCertSha256 == null || archiveCertSha256 == null) return false;
        String a = installedCertSha256.trim().toLowerCase(Locale.ROOT);
        String b = archiveCertSha256.trim().toLowerCase(Locale.ROOT);
        return a.length() == 64 && a.equals(b);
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

    /** 清单 URL 只认 https 直链或电脑服务器 /download/ 相对路径。 */
    public static boolean urlOk(String url) {
        if (url == null) return false;
        String u = url.trim();
        return (u.startsWith("https://") || u.startsWith("/download/")) && !u.contains("..");
    }
}
