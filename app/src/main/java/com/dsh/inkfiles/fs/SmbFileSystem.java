package com.dsh.inkfiles.fs;

import com.dsh.inkfiles.core.JvmNames;
import com.dsh.inkfiles.core.MimeUtil;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.MalformedURLException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import jcifs.CIFSContext;
import jcifs.CIFSException;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.smb.NtlmPasswordAuthenticator;
import jcifs.smb.SmbFile;

/**
 * An SMB share exposed as a {@link FileSystem}, so a NAS folder and a WebDAV collection look
 * the same to the browser.
 *
 * <p>Paths here are <em>share</em>-relative: {@code /Photos/2014} means
 * {@code smb://server/share/Photos/2014}. With no share configured the root is the server
 * itself, and listing it shows the shares it publishes - the same thing a desktop file manager
 * shows when you open a server by name.</p>
 *
 * <p>The client is jcifs-ng, vendored and ported for Android 4.4 in {@code third_party}; see
 * {@code third_party/README.md} for what that took. It negotiates SMB2/SMB3 by default and
 * still falls back to SMB1, which matters because a share reached by name on a modern server
 * and one on decade-old NAS firmware are otherwise two different programs.</p>
 */
public class SmbFileSystem implements FileSystem, FileSystem.StreamTarget {

    /**
     * The highest dialect jcifs-ng can negotiate. jcifs-ng's own default stops at SMB2.1, which
     * would leave SMB3-only servers unreachable and, on the ones that do speak 2.1, would give
     * up signing and encryption for nothing. It falls back on its own when the server cannot.
     */
    public static final String DEFAULT_DIALECT = "SMB311";

    /** The dialect names jcifs-ng accepts, lowest first; the connection screen offers these. */
    public static final String[] DIALECTS = { "SMB1", "SMB202", "SMB210", "SMB300", "SMB302", "SMB311" };

    private static final int COPY_BUFFER = 64 * 1024;
    /** Only the directory listed last is remembered, so this cannot grow without bound. */
    private static final int CACHE_LIMIT = 4096;

    private final String label;
    private final String displayRoot;
    private final String serverName;
    private final String username;
    private final String password;
    private final String domain;
    private final boolean anonymous;
    private final String dialectName;
    private final String url;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final boolean hasShare;

    /**
     * Built on first use rather than in the constructor.
     *
     * <p>jcifs resolves <em>this machine's</em> own host name while setting up its name service,
     * which is network I/O - and a constructor is exactly where a UI thread will call it. Doing
     * it here threw {@code NetworkOnMainThreadException} and took the process down the first time
     * a share was tapped on the home screen, while the connection screen was fine only because it
     * happens to build its back end on a worker. Constructing one of these now touches nothing.</p>
     */
    private CIFSContext context;
    private SmbFile root;
    /**
     * Set by {@link #close()} and never cleared. A closed share does not quietly reconnect: a
     * context built after the owner let go of this object would have nobody left to close it.
     */
    private boolean closed;

    /**
     * Share-relative path to the SmbFile it resolved to, filled by the last listing. Concurrent
     * because a listing, a transfer and {@link #close()} can reach it from different threads.
     */
    private final Map<String, SmbFile> known = new ConcurrentHashMap<String, SmbFile>();

    /**
     * @param host            server name or address
     * @param port            TCP port, or 0 for the default 445
     * @param share           share to open, or empty to list the server's shares
     * @param domain          Windows domain or workgroup, or empty when the server does not need one
     * @param dialect         one of {@link #DIALECTS}, or null for {@link #DEFAULT_DIALECT}
     */
    public SmbFileSystem(String label, String host, int port, String share, String domain,
                         String username, String password, boolean anonymous, String dialect,
                         int connectTimeoutMs, int readTimeoutMs) throws IOException {
        this.label = label == null || label.trim().isEmpty() ? host : label.trim();
        this.username = username == null ? "" : username;
        this.password = password == null ? "" : password;
        this.domain = domain == null ? "" : domain.trim();
        this.anonymous = anonymous;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        this.dialectName = pickDialect(dialect);

        String bare = cleanHost(host);
        if (bare.isEmpty()) {
            throw new IOException("No server address");
        }
        if (!isValidHost(bare)) {
            throw new IOException("Invalid server address \"" + bare + "\"");
        }
        String sharePart = cleanShare(share);
        if (!isValidShare(sharePart)) {
            throw new IOException("Invalid share name \"" + sharePart + "\"");
        }
        this.serverName = bare;
        this.hasShare = !sharePart.isEmpty();
        this.displayRoot = referenceOf(bare, port, sharePart);
        // A trailing slash is not cosmetic: jcifs builds a child URL with new URL(parent, name),
        // which replaces the last segment when the parent does not end in one. Without it,
        // /share/Photos/2014 would silently resolve to /share/2014.
        this.url = "smb://" + hostPart(bare, port) + "/" + (hasShare ? sharePart + "/" : "");
    }

    // ------------------------------------------------------------------ addresses

    /**
     * The server as typed, minus what people paste along with it: an {@code smb://} prefix, the
     * leading backslashes of a UNC path, and trailing separators. What is left is checked by
     * {@link #isValidHost}, so a path that was pasted in is reported rather than kept.
     */
    public static String cleanHost(String host) {
        String cleaned = host == null ? "" : host.trim();
        if (cleaned.toLowerCase(Locale.US).startsWith("smb:")) {
            cleaned = cleaned.substring(4);
        }
        return stripSeparators(cleaned);
    }

    /** The share as typed, minus leading and trailing separators. */
    public static String cleanShare(String share) {
        return stripSeparators(share == null ? "" : share.trim());
    }

    /**
     * True when a cleaned server name can go into an address as it is. A separator means a path
     * came along, a colon a port (it has its own field), and # ? @ would be read as URL syntax.
     */
    public static boolean isValidHost(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (Character.isWhitespace(c) || "/\\:#?@".indexOf(c) >= 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * True when a cleaned share name is one share. A separator would mean a folder inside it, and
     * jcifs reads the share from the URL path without unescaping, so # and ? cannot be carried.
     * Empty is valid: it lists the server's shares.
     */
    public static boolean isValidShare(String share) {
        if (share == null) {
            return true;
        }
        for (int i = 0; i < share.length(); i++) {
            if ("/\\#?".indexOf(share.charAt(i)) >= 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * The address a connection to {@code host}/{@code share} reports, e.g.
     * {@code smb://nas:4450/books}, or empty when there is no host. A saved connection and the
     * back end built from it both use this, so the two always compare equal.
     */
    public static String referenceOf(String host, int port, String share) {
        String bare = cleanHost(host);
        if (bare.isEmpty()) {
            return "";
        }
        String sharePart = cleanShare(share);
        return "smb://" + hostPart(bare, port) + (sharePart.isEmpty() ? "" : "/" + sharePart);
    }

    private static String hostPart(String host, int port) {
        return port > 0 && port != 445 ? host + ":" + port : host;
    }

    private static String stripSeparators(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isSeparator(value.charAt(start))) {
            start++;
        }
        while (end > start && isSeparator(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isSeparator(char c) {
        return c == '/' || c == '\\';
    }

    /**
     * The client, built once, on whatever thread first needs the wire.
     *
     * <p>Every listing, stat and transfer reaches the server through here, and all of them
     * already run off the UI thread, so the name lookup that jcifs insists on happens where it
     * belongs.</p>
     */
    private SmbFile root() throws IOException {
        synchronized (this) {
            if (root != null) {
                return root;
            }
            if (closed) {
                throw new IOException("The connection to " + displayRoot + " has been closed");
            }
            Properties properties = new Properties();
            properties.setProperty("jcifs.smb.client.minVersion", "SMB1");
            properties.setProperty("jcifs.smb.client.maxVersion", dialectName);
            properties.setProperty("jcifs.smb.client.connTimeout", String.valueOf(Math.max(1000, connectTimeoutMs)));
            properties.setProperty("jcifs.smb.client.responseTimeout", String.valueOf(Math.max(1000, readTimeoutMs)));
            // soTimeout must not exceed responseTimeout, or jcifs logs a warning per request.
            properties.setProperty("jcifs.smb.client.soTimeout", String.valueOf(Math.max(1000, readTimeoutMs)));
            // Android does not carry NetBIOS: broadcast name resolution is blocked and WINS is not
            // something a phone on a guest network can reach. DNS plus a literal address is what
            // actually works, and skipping the other two avoids a multi-second stall per lookup on
            // a name that the phone was never going to resolve anyway.
            properties.setProperty("jcifs.resolveOrder", "DNS");
            // One listing carries every attribute it needs; re-asking per entry makes a folder of
            // 500 books 500 round trips.
            properties.setProperty("jcifs.smb.client.attrExpirationPeriod", "10000");

            CIFSContext base;
            try {
                base = new BaseContext(new PropertyConfiguration(properties));
            } catch (CIFSException e) {
                throw new IOException("Cannot configure the SMB client", e);
            }
            if (anonymous) {
                this.context = base.withAnonymousCredentials();
            } else {
                // An empty domain is not the same as no domain: jcifs reads "" as a real workgroup.
                this.context = base.withCredentials(
                        new NtlmPasswordAuthenticator(domain.isEmpty() ? null : domain, username, password));
            }
            this.root = new SmbFile(url, this.context);
            return this.root;
        }
    }

    private static String pickDialect(String dialect) {
        return isKnownDialect(dialect) ? dialect.trim().toUpperCase(Locale.US) : DEFAULT_DIALECT;
    }

    /** True when {@code dialect} names one of {@link #DIALECTS}, in any case. */
    public static boolean isKnownDialect(String dialect) {
        if (dialect == null) {
            return false;
        }
        String wanted = dialect.trim().toUpperCase(Locale.US);
        for (String candidate : DIALECTS) {
            if (candidate.equals(wanted)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ identity

    @Override
    public String getLabel() {
        return label;
    }

    @Override
    public String getDisplayRoot() {
        return displayRoot;
    }

    /** The share's address, built by {@link #referenceOf} just as a saved connection's is. */
    @Override
    public String getReference() {
        return displayRoot;
    }

    @Override
    public boolean isRemote() {
        return true;
    }

    /** The server this share lives on, for the connection screen and for error messages. */
    public String getHost() {
        return serverName;
    }

    public boolean hasShare() {
        return hasShare;
    }

    /** The dialect asked for. The server may negotiate something lower; jcifs-ng does that itself. */
    public String getDialect() {
        return dialectName;
    }

    /**
     * The UNC path a share-relative path resolves to, e.g. {@code \share\Photos\2014\}.
     *
     * <p>This is the one piece of this class whose mistakes a server cannot reveal until a
     * folder is opened two levels deep, and it needs no server to check: resolving a path is
     * pure URL arithmetic. The JVM tests use it to pin the trailing separator and the
     * segment-by-segment walk down.</p>
     *
     * @param directory whether the path is to be treated as a folder
     */
    public String uncPathOf(String path, boolean directory) throws IOException {
        return (directory ? dir(path) : file(path)).getUncPath();
    }

    // ------------------------------------------------------------------ path to SmbFile

    /**
     * Resolves a share-relative path to an SmbFile, as a directory.
     *
     * <p>Each step is built with jcifs' child constructor rather than by pasting a URL together,
     * because that constructor is the only place a name is escaped - and every intermediate
     * step keeps its trailing slash so the next step appends instead of replacing.</p>
     */
    private SmbFile dir(String path) throws IOException {
        return walk(path, true);
    }

    /** The same, for something that may be a file. */
    private SmbFile file(String path) throws IOException {
        return walk(path, false);
    }

    private SmbFile walk(String path, boolean asDirectory) throws IOException {
        String normalized = JvmNames.normalize(path);
        if ("/".equals(normalized)) {
            return root();
        }
        String[] segments = normalized.substring(1).split("/");
        StringBuilder prefix = new StringBuilder();
        SmbFile current = root();
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            if (segment.isEmpty()) {
                continue;
            }
            boolean last = i == segments.length - 1;
            boolean directory = last ? asDirectory : true;
            prefix.append('/').append(segment);
            String key = directory ? prefix + "/" : prefix.toString();
            SmbFile next = known.get(key);
            if (next == null) {
                next = child(current, directory ? segment + "/" : segment);
                if (known.size() < CACHE_LIMIT) {
                    known.put(key, next);
                }
            }
            current = next;
        }
        return current;
    }

    private static SmbFile child(SmbFile parent, String name) throws IOException {
        try {
            return new SmbFile(parent, name);
        } catch (MalformedURLException e) {
            throw new IOException("Invalid name \"" + name + "\"", e);
        } catch (UnknownHostException e) {
            throw new IOException("Cannot resolve the server", e);
        }
    }

    // ------------------------------------------------------------------ listing

    @Override
    public List<Entry> list(String path, boolean includeHidden) throws IOException {
        return list(path, includeHidden, false);
    }

    @Override
    public List<Entry> listAll(String path) throws IOException {
        return list(path, true, true);
    }

    private List<Entry> list(String path, boolean includeHidden, boolean strict) throws IOException {
        SmbFile directory = dir(path);
        SmbFile[] children;
        try {
            children = directory.listFiles();
        } catch (IOException e) {
            throw describe(e, "Cannot list " + display(path));
        }
        String base = JvmNames.normalize(path);

        // The listing is the only place the SmbFile objects come with their attributes already
        // read, so they are kept: rebuilding one by path costs a round trip per entry, which on
        // a share of a few hundred books is the difference between instant and half a minute.
        known.clear();
        known.put(base + ("/".equals(base) ? "" : "/"), directory);

        List<Entry> entries = new ArrayList<Entry>();
        if (children == null) {
            return entries;
        }
        for (SmbFile child : children) {
            String name = child.getName();
            if (name.endsWith("/")) {
                name = name.substring(0, name.length() - 1);
            }
            if (name.isEmpty()) {
                continue;
            }
            try {
                boolean isDirectory = child.isDirectory();
                if (!includeHidden && isHidden(name, child)) {
                    continue;
                }
                String childPath = JvmNames.join(base, name);
                if (known.size() < CACHE_LIMIT) {
                    known.put(isDirectory ? childPath + "/" : childPath, child);
                }
                entries.add(new Entry(this, childPath, name, isDirectory,
                        isDirectory ? -1L : child.length(),
                        child.getLastModified(),
                        isDirectory ? null : MimeUtil.forName(name),
                        null));
            } catch (IOException e) {
                if (strict) {
                    throw describe(e, "Cannot read " + display(path) + "/" + name);
                }
                // One entry the share will not talk about must not cost the whole listing.
            }
        }
        return entries;
    }

    private static boolean isHidden(String name, SmbFile file) {
        if (name.startsWith(".")) {
            return true;
        }
        try {
            return file.isHidden();
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public Entry stat(String path) throws IOException {
        SmbFile target = file(path);
        String normalized = JvmNames.normalize(path);
        String name = "/".equals(normalized) ? label : JvmNames.name(normalized);
        boolean directory = target.isDirectory();
        return new Entry(this, normalized, name, directory,
                directory ? -1L : target.length(),
                target.getLastModified(),
                directory ? null : MimeUtil.forName(name),
                null);
    }

    @Override
    public boolean exists(String path) throws IOException {
        // An error is not "does not exist": callers would overwrite what they could not see.
        return file(path).exists();
    }

    // ------------------------------------------------------------------ reading and writing

    @Override
    public InputStream openInput(String path) throws IOException {
        return file(path).getInputStream();
    }

    @Override
    public OutputStream openOutput(String path, long length) throws IOException {
        ensureParent(path);
        OutputStream out = file(path).getOutputStream();
        // What the cache knew about this path stops being true with the first byte written.
        forget(path);
        return out;
    }

    @Override
    public boolean writeFile(String path, InputStream source, long length, TransferListener listener)
            throws IOException {
        ensureParent(path);
        SmbFile target = file(path);
        OutputStream out = target.getOutputStream();
        try {
            copy(source, out, length, listener);
            return true;
        } catch (IOException e) {
            closeQuietly(out);
            deleteQuietly(target);
            throw e;
        } finally {
            closeQuietly(out);
            forget(path);
        }
    }

    @Override
    public long readInto(String path, OutputStream sink, TransferListener listener) throws IOException {
        SmbFile source = file(path);
        long total = -1L;
        try {
            total = source.length();
        } catch (IOException ignored) {
            // length is a nicety; the copy runs without it
        }
        InputStream in = source.getInputStream();
        try {
            return copy(in, sink, total, listener);
        } finally {
            closeQuietly(in);
        }
    }

    /**
     * Streams an entry from another back end straight into this share.
     *
     * <p>Like the local back end, this exists so a large file never passes through the heap:
     * the source is asked to stream into the socket a buffer at a time. It matters most for a
     * WebDAV source, whose {@code openInput} buffers the whole file in memory.</p>
     */
    @Override
    public long receiveFrom(FileSystem sourceFs, Entry source, String targetPath,
                            TransferListener listener) throws IOException {
        ensureParent(targetPath);
        SmbFile target = file(targetPath);
        OutputStream out = target.getOutputStream();
        try {
            long written = sourceFs.readInto(source.path, out, listener);
            if (written <= 0 && source.size > 0) {
                // Some back ends do not count what they streamed; the source knows its size.
                return source.size;
            }
            return written;
        } catch (IOException e) {
            closeQuietly(out);
            deleteQuietly(target);
            throw e;
        } finally {
            closeQuietly(out);
            forget(targetPath);
        }
    }

    private static long copy(InputStream in, OutputStream out, long total, TransferListener listener)
            throws IOException {
        byte[] buffer = new byte[COPY_BUFFER];
        long done = 0L;
        int read;
        while ((read = in.read(buffer)) > 0) {
            out.write(buffer, 0, read);
            done += read;
            if (listener != null && !listener.onProgress(done, total)) {
                throw new IOException("Cancelled");
            }
        }
        out.flush();
        return done;
    }

    // ------------------------------------------------------------------ structure

    /** Creates the folders above {@code path}; pasting a tree needs the levels in between. */
    private void ensureParent(String path) throws IOException {
        String parent = JvmNames.parent(JvmNames.normalize(path));
        if (!"/".equals(parent) && !exists(parent)) {
            mkdir(parent);
        }
    }

    @Override
    public boolean mkdir(String path) throws IOException {
        String normalized = JvmNames.normalize(path);
        if ("/".equals(normalized)) {
            return false;
        }
        SmbFile directory = dir(normalized);
        if (directory.exists()) {
            return directory.isDirectory();
        }
        try {
            String parent = JvmNames.parent(normalized);
            if (!"/".equals(parent) && !exists(parent)) {
                mkdir(parent);
            }
            directory.mkdir();
            // The same folder may also be cached as a file, still saying it does not exist;
            // without this every file pasted into it would run mkdir again.
            forget(normalized);
            return true;
        } catch (IOException e) {
            throw describe(e, "Cannot create " + display(normalized));
        }
    }

    @Override
    public boolean delete(String path) throws IOException {
        SmbFile target = file(path);
        try {
            // A folder has to be addressed with its trailing slash. jcifs empties a folder before
            // removing it, and builds each child's path as the folder's own path plus the name:
            // without the separator SMB1 refuses to list it at all, and SMB2 would aim at
            // "\Photosa.jpg" - a sibling - instead of "\Photos\a.jpg".
            if (target.isDirectory()) {
                target = dir(path);
            }
            target.delete();
            return true;
        } catch (IOException e) {
            throw describe(e, "Cannot delete " + display(path));
        } finally {
            // Even a failed delete may have removed part of a folder.
            forget(path);
        }
    }

    @Override
    public boolean rename(String path, String newName) throws IOException {
        String cleaned = newName == null ? "" : newName.trim();
        if (cleaned.isEmpty() || cleaned.contains("/") || cleaned.contains("\\")) {
            throw new IOException("Invalid name");
        }
        SmbFile from = file(path);
        SmbFile parent = dir(JvmNames.parent(JvmNames.normalize(path)));
        SmbFile to = child(parent, cleaned);
        try {
            from.renameTo(to, false);
            return true;
        } catch (IOException e) {
            throw describe(e, "Cannot rename " + display(path));
        } finally {
            forget(path);
            forget(JvmNames.join(JvmNames.parent(JvmNames.normalize(path)), cleaned));
        }
    }

    @Override
    public boolean moveTo(String path, FileSystem target, String targetPath) throws IOException {
        if (!(target instanceof SmbFileSystem) || !getReference().equals(target.getReference())) {
            return false;
        }
        boolean directory = file(path).isDirectory();
        SmbFile from = directory ? dir(path) : file(path);
        SmbFile to = directory ? dir(targetPath) : file(targetPath);
        try {
            from.renameTo(to, false);
            return true;
        } catch (IOException e) {
            throw describe(e, "Cannot move " + display(path));
        } finally {
            forget(path);
            forget(targetPath);
        }
    }

    @Override
    public void replace(String path, byte[] data) throws IOException {
        String temp = path + ".saving-" + System.currentTimeMillis();
        SmbFile from = file(temp);
        boolean written = false;
        try {
            OutputStream out = from.getOutputStream();
            try {
                out.write(data);
            } finally {
                out.close();
            }
            written = true;
        } finally {
            if (!written) {
                deleteQuietly(from);
            }
        }
        SmbFile to = file(path);
        try {
            try {
                from.renameTo(to, true);
            } catch (IOException e) {
                // SMB1 cannot rename over a file.
                if (to.exists()) {
                    to.delete();
                }
                from.renameTo(to, false);
            }
        } catch (IOException e) {
            throw describe(e, "The new content is in " + display(temp) + ". Cannot replace "
                    + display(path));
        } finally {
            forget(temp);
            forget(path);
        }
    }

    /**
     * Drops what the cache holds for {@code path} and everything below it, after a change on the
     * server.
     *
     * <p>A cached SmbFile answers from the attributes it last read for the whole attribute
     * period, and one path can be cached twice - as a file and as a folder - so a change made
     * through one left the other answering for the old state: exists() said false for a folder
     * mkdir had just created, and a new name could be handed out for one already taken.</p>
     */
    private void forget(String path) {
        String key = JvmNames.normalize(path);
        if ("/".equals(key)) {
            known.clear();
            return;
        }
        known.remove(key);
        String below = key + "/";
        for (Iterator<String> keys = known.keySet().iterator(); keys.hasNext(); ) {
            if (keys.next().startsWith(below)) {
                keys.remove();
            }
        }
    }

    // ------------------------------------------------------------------ space

    /** Free bytes on the share, or -1 when the server will not say. */
    @Override
    public long getFreeSpace() {
        if (!hasShare) {
            return -1L;
        }
        try {
            long free = root().getDiskFreeSpace();
            return free > 0 ? free : -1L;
        } catch (IOException e) {
            return -1L;
        }
    }

    /**
     * Always -1: jcifs-ng reads the capacity while answering {@link #getFreeSpace()} but keeps
     * it to itself, so there is no total to report without a second, private query. The UI
     * treats -1 as "unknown" and shows the free figure on its own, which is the useful half.
     */
    @Override
    public long getTotalSpace() {
        return -1L;
    }

    // ------------------------------------------------------------------ teardown

    /**
     * Releases the sockets and the pooled transport threads jcifs keeps.
     *
     * <p>This is not optional housekeeping on a battery-powered reader: a context that is left
     * behind keeps its transport pool and its idle timer alive, which is exactly the shape of
     * the runaway that flattened the battery before.</p>
     *
     * <p>It is also final. Anything that still holds this object afterwards gets an error
     * rather than a fresh connection, because nobody would ever close that one.</p>
     */
    @Override
    public void close() {
        known.clear();
        // Nothing was ever built, so there is nothing to release - and that is the common case
        // for a connection that was saved but never opened.
        SmbFile rootFile;
        CIFSContext current;
        synchronized (this) {
            closed = true;
            rootFile = root;
            current = context;
            root = null;
            context = null;
        }
        if (rootFile != null) {
            try {
                rootFile.close();
            } catch (Exception ignored) {
                // best effort
            }
        }
        if (current != null) {
            try {
                current.close();
            } catch (Exception ignored) {
                // best effort
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Turns a jcifs failure into something worth showing, keeping the original as the cause. */
    private IOException describe(IOException e, String what) {
        String message = e.getMessage();
        return new IOException(what + (message == null || message.isEmpty() ? "" : ": " + message), e);
    }

    private String display(String path) {
        String normalized = JvmNames.normalize(path);
        return displayRoot + ("/".equals(normalized) ? "" : normalized);
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException ignored) {
            // best effort
        }
    }

    private static void deleteQuietly(SmbFile file) {
        try {
            file.delete();
        } catch (IOException ignored) {
            // best effort: a partial file that will not delete is the caller's problem, not a
            // reason to hide the error that got us here
        }
    }
}
