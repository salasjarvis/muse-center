package com.musecenter.musedashboard;

/**
 * 版本号单点源（v2.9.23 整改，潘凤检验 v2.9.22 界面/UA/manifest 三处不一致）。
 * 发新版只改这里两行：界面文案、UA、manifest（build_apk.sh 解析本文件注入
 * aapt2 --version-code/--version-name）、APK 文件名全部同源；
 * build_apk.sh 发版校验 dex 内版本字符串与 manifest 一致，不一致直接构建失败。
 */
public final class BuildVersion {
    private BuildVersion() {}

    public static final String NAME = "2.9.46";
    public static final int CODE = 2127;

    /** 界面显示标签，如 v2.9.23。 */
    public static final String LABEL = "v" + NAME;

    /** UA 产品段，如 MuseCenter/2.9.23，与 manifest versionName 同源。 */
    public static String ua(String product) {
        return product + "/" + NAME;
    }
}
