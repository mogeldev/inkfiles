package com.dsh.inkfiles.core;

import com.dsh.inkfiles.fs.Entry;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.LocalFileSystem;
import com.dsh.inkfiles.fs.TransferListener;

import java.io.ByteArrayOutputStream;
import java.io.File;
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
        // The name can come from a server, which must not get to choose another folder.
        if (!JvmNames.isSafeName(source.name)) {
            throw new IOException("Refusing the unsafe name \"" + source.name + "\"");
        }
        if (isSameOrInside(from, source.path, to, targetPath)) {
            throw new IOException("Cannot copy a folder into itself");
        }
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
            List<Entry> children = from.listAll(source.path);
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

    /** Moves an entry, without transferring the bytes when the back end can do that. */
    public static void move(FileSystem fs, Entry source, FileSystem targetFs, String targetPath,
                            TransferListener listener) throws IOException {
        if (isSameOrInside(fs, source.path, targetFs, targetPath)) {
            throw new IOException("Cannot move a folder into itself");
        }
        if (fs.moveTo(source.path, targetFs, targetPath)) {
            return;
        }
        copy(fs, source, targetFs, targetPath, listener);
        fs.delete(source.path);
    }

    /** True when {@code target} of {@code to} is {@code path} of {@code from} or lies below it. */
    public static boolean isSameOrInside(FileSystem from, String path, FileSystem to, String target)
            throws IOException {
        if (from instanceof LocalFileSystem && to instanceof LocalFileSystem) {
            File source = ((LocalFileSystem) from).toFile(path).getCanonicalFile();
            File file = ((LocalFileSystem) to).toFile(target).getCanonicalFile();
            while (file != null && !file.equals(source)) {
                file = file.getParentFile();
            }
            return file != null;
        }
        String reference = from.getReference();
        if (reference == null || !reference.equals(to.getReference())) {
            return false;
        }
        String source = JvmNames.normalize(path);
        String wanted = JvmNames.normalize(target);
        return wanted.equals(source) || wanted.startsWith("/".equals(source) ? "/" : source + "/");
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
    public static String uniqueTargetName(final FileSystem fs, final String parentPath,
                                          final String name) throws IOException {
        final IOException[] failure = new IOException[1];
        String unique = JvmNames.uniqueName(name, new JvmNames.Exists() {
            @Override
            public boolean exists(String candidate) {
                try {
                    return fs.exists(JvmNames.join(parentPath, candidate));
                } catch (IOException e) {
                    failure[0] = e; // ends the search; "free" would mean overwriting blind
                    return false;
                }
            }
        });
        if (failure[0] != null) {
            throw failure[0];
        }
        return unique;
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
