package com.musecenter.musedashboard;

import java.util.Locale;

/**
 * 文件/链接预览分类纯逻辑（v2.9.14）。
 *
 * 逐类保证入口：图片/网页/动画/视频/音频/SVG/HTML/文档/压缩包/文件链接
 * 都能预览或播放，并保留打开/下载/复制，不只显示文字。
 * 分类只看扩展名与 MIME，不看文件名猜内容。
 */
final class FilePreview {
    static final String IMAGE = "image";
    static final String SVG = "svg";
    static final String HTML = "html";
    static final String VIDEO = "video";
    static final String AUDIO = "audio";
    static final String PDF = "pdf";
    static final String TEXT = "text";
    static final String OFFICE = "office";
    static final String ARCHIVE = "archive";
    static final String APK = "apk";
    static final String LINK = "link";
    static final String OTHER = "other";

    private FilePreview() {}

    static String clean(String v) { return v == null ? "" : v.trim(); }

    /** 从文件名或链接取扩展名（去掉查询串与锚点）。 */
    static String extOfName(String nameOrUrl) {
        String s = clean(nameOrUrl).toLowerCase(Locale.ROOT);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int h = s.indexOf('#');
        if (h >= 0) s = s.substring(0, h);
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        int dot = s.lastIndexOf('.');
        return dot >= 0 && dot < s.length() - 1 ? s.substring(dot + 1) : "";
    }

    private static boolean in(String ext, String... list) {
        for (String e : list) if (e.equals(ext)) return true;
        return false;
    }

    static String kindOf(String ext, String mime) {
        String e = clean(ext).toLowerCase(Locale.ROOT);
        if (e.startsWith(".")) e = e.substring(1);
        String m = clean(mime).toLowerCase(Locale.ROOT);
        if ("svg".equals(e) || "image/svg+xml".equals(m)) return SVG;
        if (in(e, "html", "htm") || "text/html".equals(m)) return HTML;
        if (in(e, "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico",
                "avif", "heic", "heif", "tif", "tiff")) return IMAGE;
        if (in(e, "mp4", "mov", "m4v", "webm", "mkv", "avi", "3gp")) return VIDEO;
        if (in(e, "mp3", "m4a", "aac", "wav", "ogg", "oga", "opus",
                "flac", "amr", "mid", "midi", "aif", "aiff", "wma")) return AUDIO;
        if ("pdf".equals(e) || "application/pdf".equals(m)) return PDF;
        if (in(e, "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt",
                "ods", "odp", "rtf", "pages", "numbers", "key")) return OFFICE;
        if (in(e, "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz",
                "zst", "iso", "dmg", "img")) return ARCHIVE;
        if ("apk".equals(e)) return APK;
        if (in(e, "txt", "md", "markdown", "json", "xml", "csv", "tsv",
                "log", "py", "java", "kt", "kts", "js", "ts", "jsx", "tsx",
                "css", "scss", "sh", "bash", "zsh", "bat", "ps1", "c", "h",
                "cpp", "cxx", "hpp", "cs", "go", "rs", "rb", "swift", "sql",
                "yaml", "yml", "toml", "ini", "cfg", "conf", "properties",
                "gradle", "vue", "svelte", "dart", "lua", "r", "scala",
                "groovy", "diff", "patch", "srt", "vtt", "ass", "lrc"))
            return TEXT;
        if (m.startsWith("image/")) return IMAGE;
        if (m.startsWith("video/")) return VIDEO;
        if (m.startsWith("audio/")) return AUDIO;
        if (m.startsWith("text/") || "application/json".equals(m)
                || "application/xml".equals(m)) return TEXT;
        return OTHER;
    }

    static String kindOfUrl(String url) {
        String kind = kindOf(extOfName(url), "");
        return OTHER.equals(kind) ? LINK : kind;
    }

    /** MediaViews 的 kind 字段归一：kind=file 时按文件名再分类。 */
    static String normalizeMediaKind(String kind, String name, String mime) {
        String k = clean(kind).toLowerCase(Locale.ROOT);
        if (in(k, IMAGE, SVG, HTML, VIDEO, AUDIO, PDF, TEXT, OFFICE,
                ARCHIVE, APK)) return k;
        if ("document".equals(k)) {
            String byExt = kindOf(extOfName(name), mime);
            return OTHER.equals(byExt) ? OFFICE : byExt;
        }
        String byExt = kindOf(extOfName(name), mime);
        return OTHER.equals(byExt) ? OTHER : byExt;
    }

    static String label(String kind) {
        if (IMAGE.equals(kind)) return "🖼 图片";
        if (SVG.equals(kind)) return "🎨 SVG动画";
        if (HTML.equals(kind)) return "🌐 网页/动画";
        if (VIDEO.equals(kind)) return "🎬 视频";
        if (AUDIO.equals(kind)) return "🎵 音频";
        if (PDF.equals(kind)) return "📕 PDF";
        if (TEXT.equals(kind)) return "📄 文本/代码";
        if (OFFICE.equals(kind)) return "📝 文档";
        if (ARCHIVE.equals(kind)) return "🗜 压缩包";
        if (APK.equals(kind)) return "📦 安装包";
        if (LINK.equals(kind)) return "🔗 链接";
        return "📎 文件";
    }

    /** 主入口文案：每类都有明确动作，不只显示文字。 */
    static String primaryAction(String kind) {
        if (IMAGE.equals(kind)) return "看大图";
        if (SVG.equals(kind)) return "播放动画";
        if (HTML.equals(kind)) return "打开网页";
        if (VIDEO.equals(kind)) return "全屏播放";
        if (AUDIO.equals(kind)) return "播放";
        if (PDF.equals(kind)) return "打开 PDF";
        if (TEXT.equals(kind)) return "看内容";
        if (OFFICE.equals(kind)) return "预览文档";
        if (ARCHIVE.equals(kind)) return "查看目录";
        if (APK.equals(kind)) return "系统打开";
        if (LINK.equals(kind)) return "预览链接";
        return "打开";
    }

    /** 是否能在 App 内直接预览/播放（Office 文本提取、压缩包目录也算）。 */
    static boolean canPreviewInApp(String kind) {
        return in(kind, IMAGE, SVG, HTML, VIDEO, AUDIO, PDF, TEXT,
                OFFICE, ARCHIVE, LINK);
    }

    /** Office 是否为可提取文本的 zip+xml 形态（旧二进制格式走系统打开）。 */
    static boolean officeTextExtractable(String ext) {
        return in(clean(ext).toLowerCase(Locale.ROOT),
                "docx", "xlsx", "pptx", "odt", "ods", "odp");
    }

    /** 压缩包是否能列目录（zip 家族；rar/7z 走系统打开并明说）。 */
    static boolean archiveListable(String ext) {
        return in(clean(ext).toLowerCase(Locale.ROOT), "zip", "apk", "jar");
    }

    /** 每类文件卡固定四入口：主入口/下载/复制/外部打开，等高同排。 */
    static String[] cardActions(String kind) {
        return new String[]{primaryAction(kind), "下载", "复制链接", "外部打开"};
    }
}
