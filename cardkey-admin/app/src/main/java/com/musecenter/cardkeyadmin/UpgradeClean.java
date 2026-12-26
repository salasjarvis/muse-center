package com.musecenter.cardkeyadmin;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.util.HashSet;
import java.util.Set;

/**
 * 覆盖升级自动清理（老板定：只保留账号登录数据，其余清掉）。
 *
 * 根因（2026-12-25 实测定位）：crabshell 壳把解密后的 payload dex 落到
 * cache/dex_landing/payload_*.dex 后设为只读(0444)；覆盖升级后新壳
 * File::create 写不进只读文件且静默失败，继续加载旧 dex——新包装上了、
 * 跑的还是旧界面，卸载重装清掉数据才正常。
 *
 * 对策两层：
 * 1. 每次启动把壳 dex/native 缓存改回可写，保证下一次覆盖升级新壳能
 *    覆盖旧 dex（当前版本只要打开过一次，下一版覆盖即正常）。
 * 2. 检测到 versionCode 变化（覆盖升级/降级/首次带旧数据）时清旧缓存
 *    与旧界面数据：列表离线缓存、更新节流/稍后、生成备注、测试设备、
 *    指纹开关、cache/codeCache/外部缓存、壳 assets、更新安装包、数据库、
 *    WebView 数据、非账号 shared_prefs。只保留账号登录数据：
 *    cfg 里的 username/baseUrl/pc_migrated + SecureStore 加密令牌。
 */
final class UpgradeClean {
    static final String KEY_DATA_CODE = "data_version_code";
    private static final Set<String> KEEP_CFG = new HashSet<>();
    static {
        KEEP_CFG.add("username");      // 账号名
        KEEP_CFG.add("baseUrl");       // 登录服务器地址（清掉会登不上）
        KEEP_CFG.add("pc_migrated");   // 地址迁移标记，防旧地址逻辑重跑
        KEEP_CFG.add(KEY_DATA_CODE);   // 本清理的版本标记
    }

    private UpgradeClean() {}

    /** 纯逻辑：记录的数据版本与当前包版本不一致就要清理（含无记录的旧版数据）。 */
    static boolean shouldClean(long recordedCode, long currentCode) {
        return currentCode > 0 && recordedCode != currentCode;
    }

    /** 纯逻辑：cfg 键是否保留（只留账号登录相关）。 */
    static boolean keepCfgKey(String key) {
        return key != null && KEEP_CFG.contains(key);
    }

    /** 启动入口：先解锁壳缓存，再按版本变化清理。任何失败都不挡启动。 */
    static void onLaunch(Context ctx, long currentCode) {
        try { unlockShellCache(ctx); } catch (Exception ignored) {}
        try {
            SharedPreferences cfg = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE);
            long recorded = cfg.getLong(KEY_DATA_CODE, 0L);
            if (!shouldClean(recorded, currentCode)) return;
            cleanExceptAccount(ctx, cfg);
            cfg.edit().putLong(KEY_DATA_CODE, currentCode).commit();
            // 清理删掉了 dex_landing；本进程已加载的 dex 在内存中不受影响，
            // 下次冷启动壳会重新落新 dex（且不再只读锁死，见 unlockShellCache）。
        } catch (Exception ignored) {}
    }

    /** 把壳落地的 dex/native 改回可写，下次覆盖升级新壳才能覆盖。 */
    static void unlockShellCache(Context ctx) {
        File cache = ctx.getCacheDir();
        if (cache == null) return;
        setWritableRecursive(new File(cache, "dex_landing"));
        setWritableRecursive(new File(cache, "native_libs"));
    }

    private static void setWritableRecursive(File f) {
        if (f == null || !f.exists()) return;
        try { f.setWritable(true, true); } catch (Exception ignored) {}
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) setWritableRecursive(k);
    }

    private static void cleanExceptAccount(Context ctx, SharedPreferences cfg) {
        // 1) cfg：只留账号键，其余（离线列表缓存/更新节流/备注/开关等）全删
        SharedPreferences.Editor ed = cfg.edit();
        for (String k : cfg.getAll().keySet()) if (!keepCfgKey(k)) ed.remove(k);
        ed.commit();
        // 2) 缓存目录全清（壳 dex 落地、native、普通缓存）
        deleteRecursive(ctx.getCacheDir());
        try { deleteRecursive(ctx.getCodeCacheDir()); } catch (Exception ignored) {}
        try {
            File ext = ctx.getExternalCacheDir();
            if (ext != null) deleteRecursive(ext);
        } catch (Exception ignored) {}
        // 3) files：壳 assets 包、在线更新下载包等旧文件清掉
        File files = ctx.getFilesDir();
        if (files != null) {
            deleteRecursive(new File(files, "kapp_assets.zip"));
            deleteRecursive(new File(files, "shared"));
        }
        // 4) 数据库与 WebView 旧数据
        try {
            String[] dbs = ctx.databaseList();
            if (dbs != null) for (String db : dbs) ctx.deleteDatabase(db);
        } catch (Exception ignored) {}
        File dataDir = files == null ? null : files.getParentFile();
        if (dataDir != null) {
            deleteRecursive(new File(dataDir, "app_webview"));
            // 5) 非账号 shared_prefs 文件清掉；保留 cfg 与加密令牌 prefs
            File prefsDir = new File(dataDir, "shared_prefs");
            File[] prefs = prefsDir.listFiles();
            if (prefs != null) {
                String secure = SecureStore.prefName() + ".xml";
                for (File p : prefs) {
                    String n = p.getName();
                    if (!"cfg.xml".equals(n) && !secure.equals(n)) deleteRecursive(p);
                }
            }
        }
    }

    /** 递归删除：只读文件先改可写再删（目录可写即可删，保险起见两样都做）。 */
    static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        try { f.setWritable(true, true); } catch (Exception ignored) {}
        try { f.delete(); } catch (Exception ignored) {}
    }
}
