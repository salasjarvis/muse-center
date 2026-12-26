package com.musecenter.cardkeyadmin;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;
import java.util.Locale;

/**
 * 把 App 私有目录 shared/ 里的文件以 content:// 交给其他应用打开
 * （Office/压缩包/APK 等无法内嵌预览的文件走这条路）。
 * 不用 androidx FileProvider（本工程无 androidx 依赖），自己实现最小只读版：
 * 只允许读 shared/ 下的文件，路径穿越一律拒绝；provider 不导出，
 * 靠 Intent 的 FLAG_GRANT_READ_URI_PERMISSION 临时授权目标应用。
 */
public class FileShareProvider extends ContentProvider {
    public static final String AUTHORITY = "com.musecenter.cardkeyadmin.fileshare";

    private File sharedDir() {
        File base = getContext().getExternalFilesDir(null);
        if (base == null) base = getContext().getFilesDir();
        return new File(base, "shared");
    }

    private File resolve(Uri uri) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\")
                || name.contains("..")) {
            throw new FileNotFoundException("bad name");
        }
        try {
            File dir = sharedDir().getCanonicalFile();
            File file = new File(dir, name).getCanonicalFile();
            if (!file.getPath().startsWith(dir.getPath() + File.separator)) {
                throw new FileNotFoundException("outside shared dir");
            }
            return file;
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Exception e) {
            throw new FileNotFoundException(String.valueOf(e.getMessage()));
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolve(uri);
        if (!file.isFile()) throw new FileNotFoundException(file.getName());
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name != null) {
            int dot = name.lastIndexOf('.');
            if (dot >= 0 && dot < name.length() - 1) {
                String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
                String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                if (mime != null) return mime;
                if ("apk".equals(ext)) return "application/vnd.android.package-archive";
                if ("md".equals(ext)) return "text/markdown";
                if ("flac".equals(ext)) return "audio/flac";
                if ("m4a".equals(ext)) return "audio/mp4";
                if ("opus".equals(ext)) return "audio/opus";
            }
        }
        return "application/octet-stream";
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) {
        MatrixCursor cursor = new MatrixCursor(
            new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        try {
            File file = resolve(uri);
            if (file.isFile()) cursor.addRow(new Object[]{file.getName(), file.length()});
        } catch (Exception ignored) {}
        return cursor;
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read only");
    }

    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }

    @Override public int update(Uri uri, ContentValues values, String selection,
                                String[] selectionArgs) { return 0; }
}
