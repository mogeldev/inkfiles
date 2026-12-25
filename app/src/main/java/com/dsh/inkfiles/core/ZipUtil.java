package com.dsh.inkfiles.core;

import com.dsh.inkfiles.fs.Entry;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.TransferListener;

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
    public static long zip(FileSystem fs, List<Entry> entries, String targetPath, String baseName,
                           TransferListener listener) throws IOException {
        OutputStream raw = fs.openOutput(targetPath, -1);
        ZipOutputStream zip = new ZipOutputStream(raw);
        zip.setLevel(Deflater.DEFAULT_COMPRESSION);
        long written = 0;
        boolean complete = false;
        try {
            for (Entry entry : entries) {
                written += addEntry(fs, entry, entry.name, zip, 0, listener);
            }
            zip.close();
            complete = true;
        } finally {
            if (!complete) {
                FileOps.closeQuietly(zip);
                fs.delete(targetPath); // a partial archive would look like a finished one
            }
        }
        return written;
    }

    private static void checkCancelled(TransferListener listener) throws IOException {
        if (listener != null && listener.isCancelled()) {
            throw new IOException("Cancelled");
        }
    }

    private static long addEntry(FileSystem fs, Entry entry, String path, ZipOutputStream zip, int depth,
                                 TransferListener listener) throws IOException {
        checkCancelled(listener);
        if (depth > 64) {
            return 0;
        }
        if (entry.directory) {
            ZipEntry dirEntry = new ZipEntry(path + "/");
            dirEntry.setTime(entry.lastModified > 0 ? entry.lastModified : System.currentTimeMillis());
            zip.putNextEntry(dirEntry);
            zip.closeEntry();
            long total = 0;
            List<Entry> children = fs.listAll(entry.path);
            for (Entry child : children) {
                if (!JvmNames.isSafeName(child.name)) {
                    throw new IOException("Refusing the unsafe name \"" + child.name + "\"");
                }
                total += addEntry(fs, child, path + "/" + child.name, zip, depth + 1, listener);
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
                checkCancelled(listener);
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
