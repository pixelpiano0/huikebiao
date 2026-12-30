package cn.dsh.kebiao;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 零第三方依赖的只读 APK 安装包 ContentProvider：
 * 仅允许向系统软件包安装器暴露 getCacheDir()/updates/*.apk 的只读句柄。
 */
public final class ApkFileProvider extends ContentProvider {

    public static String authority(Context c) {
        return c.getPackageName() + ".apkprovider";
    }

    public static Uri uriForFile(Context c, File apkFile) {
        return new Uri.Builder()
                .scheme("content")
                .authority(authority(c))
                .appendPath("updates")
                .appendPath(apkFile.getName())
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolveSafeFile(Uri uri) throws FileNotFoundException {
        Context c = getContext();
        if (c == null || uri == null) throw new FileNotFoundException("Invalid context or uri");
        String name = uri.getLastPathSegment();
        if (name == null || !name.endsWith(".apk") || name.indexOf('/') >= 0 || name.indexOf("..") >= 0) {
            throw new FileNotFoundException("Rejected apk name");
        }
        try {
            File baseDir = new File(c.getCacheDir(), "updates").getCanonicalFile();
            File target = new File(baseDir, name).getCanonicalFile();
            String basePath = baseDir.getPath();
            String targetPath = target.getPath();
            if (!targetPath.startsWith(basePath + File.separator) || !target.isFile()) {
                throw new FileNotFoundException("APK file not found");
            }
            return target;
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Exception e) {
            throw new FileNotFoundException("Failed to resolve APK path");
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f;
        try {
            f = resolveSafeFile(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        String[] cols = projection != null ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        String[] finalCols = new String[cols.length];
        Object[] values = new Object[cols.length];
        int n = 0;
        for (String col : cols) {
            if (OpenableColumns.DISPLAY_NAME.equals(col)) {
                finalCols[n] = OpenableColumns.DISPLAY_NAME;
                values[n++] = f.getName();
            } else if (OpenableColumns.SIZE.equals(col)) {
                finalCols[n] = OpenableColumns.SIZE;
                values[n++] = Long.valueOf(f.length());
            }
        }
        String[] outCols = new String[n];
        Object[] outVals = new Object[n];
        System.arraycopy(finalCols, 0, outCols, 0, n);
        System.arraycopy(values, 0, outVals, 0, n);
        MatrixCursor mc = new MatrixCursor(outCols, 1);
        mc.addRow(outVals);
        return mc;
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && !("r".equals(mode))) {
            throw new SecurityException("Read-only APK provider");
        }
        File f = resolveSafeFile(uri);
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
