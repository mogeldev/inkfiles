package com.dsh.inkfiles;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import com.dsh.inkfiles.core.Compat;

import java.io.File;
import java.io.FileNotFoundException;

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
        String path = uri.getPath();
        if (path == null) {
            return null;
        }
        if (path.startsWith("/path/")) {
            path = path.substring("/path/".length());
        }
        String decoded = Compat.decodeComponent(path);
        File file = new File(decoded);
        // Only hand out files this app owns, never arbitrary paths. The comparison is done on
        // canonical paths with a separator appended, so "/…/cache" cannot be satisfied by a
        // sibling called "/…/cache-elsewhere" and a ".." cannot climb out.
        if (getContext() != null) {
            String absolute = canonical(file);
            if (absolute == null || !isInside(absolute, canonical(getContext().getCacheDir()))
                    && !isInside(absolute, canonical(getContext().getFilesDir()))
                    && !isInside(absolute, canonical(getContext().getExternalFilesDir(null)))) {
                return null;
            }
        }
        return file;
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
