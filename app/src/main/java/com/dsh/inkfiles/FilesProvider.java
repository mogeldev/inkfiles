package com.dsh.inkfiles;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import com.dsh.inkfiles.android.StorageUtil;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.LocalFileSystem;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.List;

/**
 * Serves files the app cached or owns so that other apps can read them on API 24+.
 *
 * <p>On modern Android a {@code file://} URI in an {@code ACTION_VIEW} intent throws
 * FileUriExposedException, and the support library's FileProvider is not used here, so this
 * provider exposes one read-only directory per request path.</p>
 */
public class FilesProvider extends ContentProvider {

    public static final String AUTHORITY_SUFFIX = ".files";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolve(uri);
        if (file == null || !file.exists() || !file.isFile()) {
            throw new FileNotFoundException(String.valueOf(uri));
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    private File resolve(Uri uri) {
        // getPath() is already decoded, and keeps the leading slash of the file path.
        String path = uri.getPath();
        if (path == null || !path.startsWith("/path/") || getContext() == null) {
            return null;
        }
        File file = new File(path.substring("/path".length()));
        // Only files the browser itself can show: the app's own folders and the storage volumes.
        // Canonical paths with a separator appended, so neither ".." nor a sibling gets in.
        String absolute = canonical(file);
        if (absolute == null) {
            return null;
        }
        List<File> roots = new ArrayList<>();
        roots.add(getContext().getCacheDir());
        roots.add(getContext().getFilesDir());
        roots.add(getContext().getExternalFilesDir(null));
        for (FileSystem volume : StorageUtil.localVolumes(getContext())) {
            roots.add(((LocalFileSystem) volume).getRoot());
        }
        for (File root : roots) {
            if (isInside(absolute, canonical(root))) {
                return file;
            }
        }
        return null;
    }

    private static String canonical(File file) {
        if (file == null) {
            return null;
        }
        try {
            return file.getCanonicalPath();
        } catch (java.io.IOException e) {
            return null;
        }
    }

    private static boolean isInside(String path, String root) {
        if (root == null) {
            return false;
        }
        if (path.equals(root)) {
            return true;
        }
        String prefix = root.endsWith(File.separator) ? root : root + File.separator;
        return path.startsWith(prefix);
    }

    @Override
    public String getType(Uri uri) {
        File file = resolve(uri);
        if (file == null) {
            return null;
        }
        return com.dsh.inkfiles.core.MimeUtil.forName(file.getName());
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
                        String sortOrder) {
        File file = resolve(uri);
        if (file == null || !file.exists()) {
            return null;
        }
        String[] columns = projection != null ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) {
                row[i] = file.getName();
            } else if (OpenableColumns.SIZE.equals(columns[i])) {
                row[i] = file.length();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
