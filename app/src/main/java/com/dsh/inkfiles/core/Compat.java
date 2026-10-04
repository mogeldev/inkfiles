package com.dsh.inkfiles.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Locale;

/**
 * Runtime compatibility shims.
 *
 * <p>Two Android APIs behave differently on KitKat and on modern releases:</p>
 * <ul>
 *   <li>{@code file://} URIs are only legal for handing files to other apps on API &lt; 24.</li>
 *   <li>{@code FileProvider} needs the support library, which this app deliberately avoids,
 *       so on API 24+ a tiny in-app content provider is used instead.</li>
 * </ul>
 */
public final class Compat {

    private Compat() {
    }

    public static int sdkInt() {
        try {
            return android.os.Build.VERSION.SDK_INT;
        } catch (Throwable t) {
            return 19;
        }
    }

    /** Wraps local paths so they can be delivered to viewer apps without a FileProvider. */
    public static String publicContentUri(File file) {
        return publicContentUri(null, file);
    }

    /**
     * @param authority provider authority, normally {@code getPackageName() + ".files"},
     *                  or null when the caller only needs a file URI
     */
    public static String publicContentUri(String authority, File file) {
        if (sdkInt() < 24) {
            return "file://" + file.getAbsolutePath();
        }
        if (authority == null) {
            return "file://" + file.getAbsolutePath();
        }
        String encoded = encodeComponent(file.getAbsolutePath());
        return "content://" + authority + "/path" + encoded;
    }

    public static String encodeComponent(String path) {
        try {
            return URLEncoder.encode(path, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return path;
        }
    }

    public static String decodeComponent(String path) {
        try {
            return java.net.URLDecoder.decode(path, "UTF-8");
        } catch (Exception e) {
            return path;
        }
    }

    /** Moves a file path into a temp directory with a sane suffix for the viewer. */
    public static File tempFile(File dir, String prefix, String extension) throws IOException {
        String suffix = extension == null || extension.isEmpty() ? ".tmp" : "." + extension;
        return File.createTempFile(prefix, suffix, dir);
    }

    public static String toLowerCase(String value) {
        return value == null ? "" : value.toLowerCase(Locale.US);
    }

    /** Copies between local files without loading them into memory. */
    public static void copyFile(File from, File to) throws IOException {
        InputStream in = new FileInputStream(from);
        try {
            OutputStream out = new java.io.FileOutputStream(to);
            try {
                drain(in, out);
            } finally {
                closeQuietly(out);
            }
        } finally {
            closeQuietly(in);
        }
    }

    public static long drain(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            total += read;
        }
        out.flush();
        return total;
    }

    public static void closeQuietly(java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
                // nothing useful to do
            }
        }
    }

    public static String extensionOf(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1);
    }
}
