package com.dsh.inkfiles.core;

import com.dsh.inkfiles.fs.Entry;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.TransferListener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * Copy / move / delete that work across back ends, so a file can travel from a phone
 * folder to a WebDAV collection and back. Pure Java on purpose: the JVM test harness
 * runs a real recursive transfer against a real server.
 */
public final class FileOps {

    /** Streams through a buffer when the back end cannot hand out its own stream. */
    private static final int MEMORY_LIMIT = 8 * 1024 * 1024;

    private FileOps() {
    }

    /** @return the number of bytes copied (0 for directories themselves) */
    public static long copy(FileSystem from, Entry source, FileSystem to, String targetPath,
                            TransferListener listener) throws IOException {
        if (source.directory) {
            // Ask before the walk starts. Listing a folder on a slow server takes seconds per
            // level and moves no bytes, so without this the cancel button does nothing until the
            // whole tree has been read.
            if (listener != null && listener.isCancelled()) {
                throw new IOException("Cancelled");
            }
            if (!to.exists(targetPath)) {
                to.mkdir(targetPath);
            }
            long total = 0;
            List<Entry> children = from.list(source.path, true);
            for (Entry child : children) {
                if (listener != null && listener.isCancelled()) {
                    throw new IOException("Cancelled");
                }
                total += copy(from, child, to, JvmNames.join(targetPath, child.name), listener);
            }
            return total;
        }
        if (to instanceof FileSystem.StreamTarget) {
            // The target can pull the bytes itself, so nothing large passes through the heap.
            // This is the path every download takes, and the only one that works for a file
            // bigger than the memory a phone is willing to give one operation.
            return ((FileSystem.StreamTarget) to).receiveFrom(from, source, targetPath, listener);
        }
        InputStream in = from.openInput(source.path);
        try {
            final long[] written = new long[1];
            final TransferListener delegate = listener;
            to.writeFile(targetPath, in, source.size, new TransferListener() {
                @Override
                public boolean onProgress(long transferred, long total) {
                    written[0] = transferred;
                    return delegate == null || delegate.onProgress(transferred, total);
                }
            });
            return written[0] > 0 ? written[0] : source.size;
        } catch (IOException e) {
            // Do not leave a half written file behind.
            try {
                to.delete(targetPath);
            } catch (IOException ignored) {
                // best effort
            }
            throw e;
        } finally {
            closeQuietly(in);
        }
    }

    /** Moves an entry, using the back end's own rename when both sides are the same. */
    public static void move(FileSystem fs, Entry source, FileSystem targetFs, String targetPath,
                            TransferListener listener) throws IOException {
        if (fs == targetFs && fs.isRemote()) {
            // WebDAV has a real MOVE verb, no need to re-upload.
            String parent = JvmNames.parent(targetPath);
            String name = JvmNames.name(targetPath);
            String parentOfSource = JvmNames.parent(source.path);
            if (parent.equals(parentOfSource)) {
                fs.rename(source.path, name);
                return;
            }
        }
        if (fs == targetFs && !fs.isRemote()) {
            String parent = JvmNames.parent(targetPath);
            if (parent.equals(JvmNames.parent(source.path))) {
                fs.rename(source.path, JvmNames.name(targetPath));
                return;
            }
        }
        copy(fs, source, targetFs, targetPath, listener);
        fs.delete(source.path);
    }

    /** Recursively deletes and reports how many entries were removed. */
    public static int delete(FileSystem fs, Entry entry) throws IOException {
        return delete(fs, entry, null);
    }

    /**
     * The same, but it consults the listener before each folder it walks into, so a delete of a
     * large tree can be cancelled part way.
     */
    public static int delete(FileSystem fs, Entry entry, TransferListener listener)
            throws IOException {
        if (listener != null && listener.isCancelled()) {
            throw new IOException("Cancelled");
        }
        if (!entry.directory) {
            return fs.delete(entry.path) ? 1 : 0;
        }
        int removed = 0;
        List<Entry> children = fs.list(entry.path, true);
        for (Entry child : children) {
            removed += delete(fs, child, listener);
        }
        if (fs.delete(entry.path)) {
            removed++;
        }
        return removed;
    }

    /**
     * Reads a whole resource into memory. Used by the text editor and the image viewer,
     * which cannot stream, so the size is checked first.
     */
    public static byte[] readAll(FileSystem fs, Entry entry, long limit) throws IOException {
        if (entry.size > limit) {
            throw new IOException(Format.bytes(entry.size) + " is too large to open here (limit "
                    + Format.bytes(limit) + ")");
        }
        InputStream in = fs.openInput(entry.path);
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(entry.size > 0 ? (int) entry.size : 8192);
            byte[] chunk = new byte[64 * 1024];
            int read;
            long total = 0;
            while ((read = in.read(chunk)) != -1) {
                total += read;
                if (total > limit) {
                    throw new IOException("File is larger than the " + Format.bytes(limit) + " limit");
                }
                buffer.write(chunk, 0, read);
            }
            return buffer.toByteArray();
        } finally {
            closeQuietly(in);
        }
    }

    /** Builds a unique name such as "holiday (2).jpg" inside {@code fs}. */
    public static String uniqueTargetName(FileSystem fs, final String parentPath, final String name) {
        return JvmNames.uniqueName(name, new JvmNames.Exists() {
            @Override
            public boolean exists(String candidate) {
                try {
                    return fs.exists(JvmNames.join(parentPath, candidate));
                } catch (IOException e) {
                    return false;
                }
            }
        });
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

    /** Copies a stream to a sink, used by the cache helpers. */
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
}
