package com.dsh.inkfiles.core;

import com.dsh.inkfiles.fs.Entry;
import com.dsh.inkfiles.fs.FileSystem;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Creates real zip archives (deflate) from a selection, on device or on a server. */
public final class ZipUtil {

    private ZipUtil() {
    }

    /** Zips {@code entries} into {@code target} on the same file system. */
    public static long zip(FileSystem fs, List<Entry> entries, String targetPath, String baseName)
            throws IOException {
        OutputStream raw = fs.openOutput(targetPath, -1);
        ZipOutputStream zip = new ZipOutputStream(raw);
        zip.setLevel(Deflater.DEFAULT_COMPRESSION);
        long written = 0;
        try {
            for (Entry entry : entries) {
                written += addEntry(fs, entry, entry.name, zip, 0);
            }
        } finally {
            zip.finish();
            zip.close();
        }
        return written;
    }

    private static long addEntry(FileSystem fs, Entry entry, String path, ZipOutputStream zip, int depth)
            throws IOException {
        if (depth > 64) {
            return 0;
        }
        if (entry.directory) {
            ZipEntry dirEntry = new ZipEntry(path + "/");
            dirEntry.setTime(entry.lastModified > 0 ? entry.lastModified : System.currentTimeMillis());
            zip.putNextEntry(dirEntry);
            zip.closeEntry();
            long total = 0;
            List<Entry> children = fs.list(entry.path, true);
            for (Entry child : children) {
                total += addEntry(fs, child, path + "/" + child.name, zip, depth + 1);
            }
            return total;
        }
        ZipEntry fileEntry = new ZipEntry(path);
        if (entry.lastModified > 0) {
            fileEntry.setTime(entry.lastModified);
        }
        zip.putNextEntry(fileEntry);
        InputStream in = fs.openInput(entry.path);
        try {
            byte[] buffer = new byte[64 * 1024];
            int read;
            long total = 0;
            while ((read = in.read(buffer)) != -1) {
                zip.write(buffer, 0, read);
                total += read;
            }
            zip.closeEntry();
            return total;
        } finally {
            FileOps.closeQuietly(in);
        }
    }
}
