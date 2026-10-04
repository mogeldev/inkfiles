package com.dsh.inkfiles.fs;

/**
 * One entry in a listing. Deliberately dumb: it carries what the UI needs and nothing
 * more, so both the local file system and WebDAV can produce it.
 */
public class Entry {

    public final FileSystem fs;
    /** Path inside {@link #fs}. Always starts with '/'; "/" is the root. */
    public final String path;
    public final String name;
    public final boolean directory;
    public final long size;
    /** Epoch millis, or -1 when the backend does not report a timestamp. */
    public final long lastModified;
    public final String mimeType;
    public final String etag;

    public Entry(FileSystem fs, String path, String name, boolean directory,
                 long size, long lastModified, String mimeType, String etag) {
        this.fs = fs;
        this.path = path;
        this.name = name;
        this.directory = directory;
        this.size = size;
        this.lastModified = lastModified;
        this.mimeType = mimeType;
        this.etag = etag;
    }

    /** Full path including the file system label, e.g. {@code dav://box/Photos}. */
    public String displayPath() {
        return fs == null ? path : fs.getDisplayRoot() + (path == null || "/".equals(path) ? "" : path);
    }

    public Entry asDirectory() {
        return new Entry(fs, path, name, true, -1L, lastModified, null, etag);
    }

    @Override
    public String toString() {
        return name + " (" + path + ")";
    }
}
