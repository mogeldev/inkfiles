package com.dsh.inkfiles.android;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;

import com.dsh.inkfiles.core.Compat;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.LocalFileSystem;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Finds the storage volumes a KitKat era phone exposes: the primary external storage
 * (typically {@code /storage/sdcard0}) plus a real SD card when one is inserted.
 */
public final class StorageUtil {

    private StorageUtil() {
    }

    /** Every volume worth showing, primary storage first. */
    public static List<FileSystem> localVolumes(Context context) {
        List<FileSystem> out = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();

        File primary = primaryExternal();
        if (primary != null && seen.add(primary.getAbsolutePath())) {
            out.add(new LocalFileSystem(primary, "Internal storage", "storage"));
        }

        File[] candidates = externalFilesDirs(context);
        for (File candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            File volume = volumeRoot(candidate);
            if (volume == null || !seen.add(volume.getAbsolutePath())) {
                continue;
            }
            String label = volume.equals(primary) ? "Internal storage" : "SD card";
            out.add(new LocalFileSystem(volume, label, label.equals("SD card") ? "sdcard" : "storage"));
        }

        // A few KitKat devices mount the card where the classic paths are.
        for (String path : new String[]{"/storage/sdcard1", "/mnt/sdcard", "/storage/usbdisk"}) {
            File file = new File(path);
            if (file.isDirectory() && file.canRead() && seen.add(file.getAbsolutePath())) {
                out.add(new LocalFileSystem(file, "SD card", "sdcard"));
            }
        }
        return out;
    }

    public static File primaryExternal() {
        try {
            File dir = Environment.getExternalStorageDirectory();
            if (dir != null) {
                return dir;
            }
        } catch (Throwable ignored) {
            // fall through
        }
        File fallback = new File("/sdcard");
        return fallback.isDirectory() ? fallback : null;
    }

    /** Directory inside the app's private area used for downloads from WebDAV. */
    public static File downloadDir(Context context) {
        File dir = new File(primaryExternalOrApp(context), "Download/Inkfiles");
        if (!dir.exists() && !dir.mkdirs()) {
            File internal = new File(context.getFilesDir(), "downloads");
            internal.mkdirs();
            return internal;
        }
        return dir;
    }

    public static File cacheDir(Context context) {
        File dir = new File(context.getCacheDir(), "viewer");
        dir.mkdirs();
        return dir;
    }

    private static File primaryExternalOrApp(Context context) {
        File primary = primaryExternal();
        if (primary != null && primary.canWrite()) {
            return primary;
        }
        File dir = context.getExternalFilesDir(null);
        return dir != null ? dir : context.getFilesDir();
    }

    /** Walk up from {@code /storage/sdcard/a/b} to the volume root. */
    private static File volumeRoot(File appDir) {
        File current = appDir;
        for (int i = 0; i < 6 && current != null; i++) {
            File parent = current.getParentFile();
            if (parent == null) {
                break;
            }
            String name = parent.getAbsolutePath();
            if ("/storage".equals(name) || "/mnt".equals(name) || "/".equals(name)) {
                break;
            }
            current = parent;
        }
        if (current != null && current.isDirectory() && current.canRead()) {
            return current;
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static File[] externalFilesDirs(Context context) {
        if (Build.VERSION.SDK_INT >= 19) {
            try {
                File[] dirs = context.getExternalFilesDirs(null);
                if (dirs != null) {
                    return dirs;
                }
            } catch (Throwable ignored) {
                // fall through to the single-dir call
            }
        }
        try {
            File dir = context.getExternalFilesDir(null);
            return new File[]{dir};
        } catch (Throwable ignored) {
            return new File[0];
        }
    }

    /** Free / total bytes for the volume that holds {@code path}. */
    @SuppressWarnings("deprecation")
    public static long[] space(String path) {
        try {
            StatFs stat = new StatFs(path);
            long blockSize = stat.getBlockSize();
            return new long[]{stat.getAvailableBlocks() * blockSize, stat.getBlockCount() * blockSize};
        } catch (Throwable t) {
            return new long[]{-1L, -1L};
        }
    }

    public static boolean hasStoragePermission(Context context) {
        if (Compat.sdkInt() < 23) {
            return true;
        }
        try {
            return context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return true;
        }
    }

    public static String describeVolumes(Context context) {
        StringBuilder sb = new StringBuilder();
        for (FileSystem fs : localVolumes(context)) {
            long[] space = space(((LocalFileSystem) fs).getRoot().getAbsolutePath());
            sb.append(fs.getLabel()).append(": ")
                    .append(((LocalFileSystem) fs).getRoot().getAbsolutePath())
                    .append(" (").append(com.dsh.inkfiles.core.Format.bytes(space[0])).append(" free)");
        }
        return sb.toString();
    }
}
