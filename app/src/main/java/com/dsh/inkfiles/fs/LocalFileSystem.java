package com.dsh.inkfiles.fs;

import com.dsh.inkfiles.core.JvmNames;
import com.dsh.inkfiles.core.MimeUtil;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Browsing and editing of a real directory tree. On the device the root is the primary
 * external storage directory, which on KitKat is a plain readable path, so no
 * Storage Access Framework workaround is needed.
 */
public class LocalFileSystem implements FileSystem, FileSystem.StreamTarget {

    /** Entries that only confuse users on a phone. */
    private static final String[] HIDDEN = {".", ".."};

    private final File root;
    private final String label;
    private final String displayRoot;
    private final boolean remote;

    public LocalFileSystem(File root, String label, String displayRoot) {
        this.root = root;
        this.label = label;
        this.displayRoot = displayRoot == null ? root.getAbsolutePath() : displayRoot;
        this.remote = false;
    }

    /** Builds a local file system for a storage volume, tolerating multi-user layouts. */
    public static LocalFileSystem of(File volume, String label) {
        return new LocalFileSystem(volume, label, label);
    }

    @Override
    public String getLabel() {
        return label;
    }

    @Override
    public String getDisplayRoot() {
        return displayRoot;
    }

    /** Null: a local volume is not a saved connection. */
    @Override
    public String getReference() {
        return null;
    }

    @Override
    public boolean isRemote() {
        return remote;
    }

    public File getRoot() {
        return root;
    }

    /**
     * Which kind of volume this is, so the UI can pick the right icon. {@link StorageUtil} passes
     * "storage" or "sdcard" as the display root for exactly this reason, and a volume built any
     * other way is treated as ordinary storage.
     */
    public String getKind() {
        return "sdcard".equals(displayRoot) ? "sdcard" : "storage";
    }

    /** Maps a virtual path to a real file, refusing anything that escapes the root. */
    public File toFile(String path) {
        String normalized = JvmNames.normalize(path);
        if ("/".equals(normalized)) {
            return root;
        }
        return new File(root, normalized.substring(1));
    }

    @Override
    public List<Entry> list(String path, boolean includeHidden) throws IOException {
        File dir = toFile(path);
        if (!dir.isDirectory()) {
            throw new IOException("Not a folder: " + path);
        }
        File[] children = dir.listFiles();
        if (children == null) {
            throw new IOException("Cannot read folder (permission denied?): " + dir.getAbsolutePath());
        }
        List<Entry> out = new ArrayList<>(children.length);
        for (File child : children) {
            if (!includeHidden && isHidden(child)) {
                continue;
            }
            out.add(toEntry(child, path));
        }
        Collections.sort(out, BY_NAME);
        return out;
    }

    @Override
    public List<Entry> listAll(String path) throws IOException {
        return list(path, true);
    }

    @Override
    public boolean moveTo(String path, FileSystem target, String targetPath) throws IOException {
        if (!(target instanceof LocalFileSystem)) {
            return false;
        }
        File to = ((LocalFileSystem) target).toFile(targetPath);
        // renameTo fails between two volumes, which is when the caller copies instead.
        return !to.exists() && toFile(path).renameTo(to);
    }

    @Override
    public void replace(String path, byte[] data) throws IOException {
        File target = toFile(path);
        File temp = File.createTempFile(".save", ".tmp", target.getParentFile());
        boolean written = false;
        try {
            FileOutputStream out = new FileOutputStream(temp);
            try {
                out.write(data);
                out.getFD().sync();
            } finally {
                out.close();
            }
            written = true;
        } finally {
            if (!written) {
                temp.delete();
            }
        }
        // The second attempt is for platforms whose rename will not replace a file.
        if (!temp.renameTo(target) && !(target.delete() && temp.renameTo(target))) {
            throw new IOException("Cannot replace " + target.getName()
                    + "; the new content is in " + temp.getName());
        }
    }

    private boolean isHidden(File file) {
        String name = file.getName();
        for (String hidden : HIDDEN) {
            if (hidden.equals(name)) {
                return true;
            }
        }
        // Android media-store noise that is always hidden from the user.
        if (".nomedia".equals(name) || ".thumbnails".equals(name)) {
            return true;
        }
        return name.startsWith(".");
    }

    public Entry toEntry(File file, String parentPath) {
        String childPath = JvmNames.join(parentPath, file.getName());
        String mime = file.isDirectory() ? null : MimeUtil.forName(file.getName());
        return new Entry(this, childPath, file.getName(), file.isDirectory(),
                file.isDirectory() ? -1L : file.length(), file.lastModified(), mime, null);
    }

    @Override
    public Entry stat(String path) throws IOException {
        File file = toFile(path);
        if (!file.exists()) {
            throw new java.io.FileNotFoundException(path);
        }
        return toEntry(file, JvmNames.parent(path));
    }

    @Override
    public boolean exists(String path) {
        return toFile(path).exists();
    }

    @Override
    public InputStream openInput(String path) throws IOException {
        return new FileInputStream(toFile(path));
    }

    @Override
    public OutputStream openOutput(String path, long length) throws IOException {
        File file = toFile(path);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create folder: " + parent.getAbsolutePath());
        }
        return new FileOutputStream(file);
    }

    @Override
    public boolean writeFile(String path, InputStream source, long length, TransferListener listener)
            throws IOException {
        OutputStream out = openOutput(path, length);
        boolean complete = false;
        try {
            copy(source, out, length, listener);
            complete = true;
        } finally {
            out.close();
            if (!complete) {
                toFile(path).delete(); // a partial file would look like a finished one
            }
        }
        return true;
    }

    @Override
    public long readInto(String path, OutputStream sink, TransferListener listener) throws IOException {
        InputStream in = openInput(path);
        try {
            return copy(in, sink, toFile(path).length(), listener);
        } finally {
            in.close();
        }
    }

    /**
     * Streams an entry from another back end straight into a file here.
     *
     * <p>This is what keeps a large download out of the heap: the bytes go from the socket to
     * the card, a buffer at a time. A copy that fails leaves no half-written file behind.</p>
     */
    @Override
    public long receiveFrom(FileSystem sourceFs, Entry source, String targetPath,
                            TransferListener listener) throws IOException {
        File target = toFile(targetPath);
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create folder: " + parent.getAbsolutePath());
        }
        OutputStream out = new java.io.BufferedOutputStream(new FileOutputStream(target), 64 * 1024);
        try {
            long written = sourceFs.readInto(source.path, out, listener);
            if (written <= 0 && source.size > 0) {
                // Some back ends do not count what they streamed; the source knows its size.
                return source.size;
            }
            return written;
        } catch (IOException e) {
            closeQuietly(out);
            if (!target.delete()) {
                // A leftover partial file would look like a finished download.
                throw new IOException(e.getMessage() + " (and the partial file "
                        + target.getName() + " could not be removed)", e);
            }
            throw e;
        } finally {
            closeQuietly(out);
        }
    }

    @Override
    public boolean mkdir(String path) throws IOException {
        File dir = toFile(path);
        if (dir.isDirectory()) {
            return false;
        }
        if (!dir.mkdirs()) {
            throw new IOException("Cannot create folder: " + dir.getAbsolutePath());
        }
        return true;
    }

    @Override
    public boolean delete(String path) throws IOException {
        File file = toFile(path);
        return deleteRecursive(file, path);
    }

    private boolean deleteRecursive(File file, String virtualPath) throws IOException {
        if (JvmNames.normalize(virtualPath).equals("/")) {
            throw new IOException("Refusing to delete the storage root");
        }
        if (!file.exists()) {
            return false;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child, JvmNames.join(virtualPath, child.getName()));
                }
            }
        }
        if (!file.delete()) {
            throw new IOException("Cannot delete: " + file.getName());
        }
        return true;
    }

    @Override
    public boolean rename(String path, String newName) throws IOException {
        String cleaned = newName == null ? "" : newName.trim();
        if (cleaned.isEmpty() || cleaned.contains("/") || cleaned.contains("\\")) {
            throw new IOException("Invalid name");
        }
        File from = toFile(path);
        if (!from.exists()) {
            throw new IOException("Not found: " + JvmNames.name(path));
        }
        File to = new File(from.getParentFile(), cleaned);
        if (to.exists()) {
            throw new IOException("A file or folder with that name already exists");
        }
        if (from.equals(to)) {
            return true;
        }
        if (!from.renameTo(to)) {
            throw new IOException("Rename failed (cross-volume rename?)");
        }
        return true;
    }

    @Override
    public long getFreeSpace() {
        try {
            return root.getFreeSpace();
        } catch (Throwable t) {
            return -1L;
        }
    }

    @Override
    public long getTotalSpace() {
        try {
            return root.getTotalSpace();
        } catch (Throwable t) {
            return -1L;
        }
    }

    @Override
    public void close() {
        // nothing to release
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
                // the real failure is the one being reported
            }
        }
    }

    static long copy(InputStream in, OutputStream out, long total, TransferListener listener)
            throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long done = 0;
        int read;
        int lastPercent = -1;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            done += read;
            if (listener != null) {
                int percent = total > 0 ? (int) (done * 100 / total) : -1;
                if (percent != lastPercent) {
                    lastPercent = percent;
                    if (!listener.onProgress(done, total)) {
                        throw new IOException("Cancelled");
                    }
                }
            }
        }
        out.flush();
        if (listener != null) {
            listener.onProgress(done, total);
        }
        return done;
    }

    /** Folders first, then case-insensitive name order. */
    public static final Comparator<Entry> BY_NAME = new Comparator<Entry>() {
        @Override
        public int compare(Entry a, Entry b) {
            if (a.directory != b.directory) {
                return a.directory ? -1 : 1;
            }
            return a.name.toLowerCase(Locale.US).compareTo(b.name.toLowerCase(Locale.US));
        }
    };
}
