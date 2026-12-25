package com.dsh.inkfiles.fs;

import com.dsh.inkfiles.core.JvmNames;
import com.dsh.inkfiles.core.MimeUtil;
import com.dsh.inkfiles.dav.DavClient;
import com.dsh.inkfiles.dav.DavException;
import com.dsh.inkfiles.dav.DavParser;
import com.dsh.inkfiles.dav.PathUtil;
import com.dsh.inkfiles.dav.Transport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A WebDAV collection exposed as a {@link FileSystem}. Paths are server-relative, so
 * {@code /Photos/2014} means {@code <baseUrl>/Photos/2014} no matter whether the server
 * was configured with a collection path (Nextcloud, ownCloud, Box, Nextcloud shares...).
 */
public class WebDavFileSystem implements FileSystem {

    private final String label;
    private final String displayRoot;
    private final DavClient client;

    public WebDavFileSystem(String label, String url, String username, String password,
                            boolean allowSelfSigned, int connectTimeoutMs, int readTimeoutMs) {
        this(label, url, username, password, allowSelfSigned, connectTimeoutMs, readTimeoutMs, null, false);
    }

    public WebDavFileSystem(String label, String url, String username, String password,
                            boolean allowSelfSigned, int connectTimeoutMs, int readTimeoutMs,
                            Transport transport) {
        this(label, url, username, password, allowSelfSigned, connectTimeoutMs, readTimeoutMs,
                transport, false);
    }

    /**
     * @param transport HTTP transport to use, or null for the platform default
     *                  (the app always passes null; the JVM tests pass a socket transport)
     * @param legacyTls start with TLS 1.0 era settings, for old server firmware
     */
    public WebDavFileSystem(String label, String url, String username, String password,
                            boolean allowSelfSigned, int connectTimeoutMs, int readTimeoutMs,
                            Transport transport, boolean legacyTls) {
        this.label = label;
        this.displayRoot = "dav://" + safeLabel(label);
        this.client = new DavClient(url, username, password, connectTimeoutMs, readTimeoutMs, transport);
        this.client.setAllowSelfSigned(allowSelfSigned);
        this.client.withLegacyTls(legacyTls);
    }

    /** True when TLS 1.0 era settings were needed (or requested) for this server. */
    public boolean isLegacyTls() {
        return client.isLegacyTls();
    }

    private static String safeLabel(String label) {
        if (label == null || label.trim().isEmpty()) {
            return "server";
        }
        return label.trim().toLowerCase(Locale.US).replace(' ', '-');
    }

    public DavClient getClient() {
        return client;
    }

    public String getUrl() {
        return client.getBaseUrl();
    }

    @Override
    public String getLabel() {
        return label;
    }

    @Override
    public String getDisplayRoot() {
        return displayRoot;
    }

    /** The collection's base URL, the same string a saved WebDAV connection reports. */
    @Override
    public String getReference() {
        return getUrl();
    }

    @Override
    public boolean isRemote() {
        return true;
    }

    /** Everything worth showing after a connection test. */
    public static final class ConnectReport {
        public final String url;
        public final boolean legacyTls;
        public final String davHeader;
        public final String serverHeader;
        public final String allowedMethods;
        public int itemCount = -1;
        public int folderCount;
        public int fileCount;

        ConnectReport(String url, boolean legacyTls, String davHeader, String serverHeader,
                      String allowedMethods) {
            this.url = url;
            this.legacyTls = legacyTls;
            this.davHeader = davHeader;
            this.serverHeader = serverHeader;
            this.allowedMethods = allowedMethods;
        }
    }

    /**
     * Verifies connectivity and credentials, and collects the details a user needs to
     * diagnose a failure: TLS protocol and cipher, the server's DAV/Server headers, the
     * methods it advertises, and how many entries the root holds.
     */
    public ConnectReport connectAndReport() throws IOException {
        DavClient.Result options = client.options("/");
        String dav = options.dav;
        String allow = client.getAllowedMethods();
        // A Depth 0 PROPFIND confirms WebDAV and the credentials; the header capture inside
        // the transport records the TLS session at the same time.
        client.propFind("/", "0");
        ConnectReport report = new ConnectReport(getUrl(), client.isLegacyTls(), dav, null, allow);
        try {
            List<Entry> entries = list("/", false);
            report.itemCount = entries.size();
            for (Entry entry : entries) {
                if (entry.directory) {
                    report.folderCount++;
                } else {
                    report.fileCount++;
                }
            }
        } catch (IOException e) {
            // The listing is a bonus; the connection itself already succeeded.
        }
        return report;
    }

    /** Verifies connectivity and credentials; throws with a readable reason otherwise. */
    public void connect() throws IOException {
        client.options("/");
        client.propFind("/", "0");
    }

    @Override
    public List<Entry> list(String path, boolean includeHidden) throws IOException {
        return list(path, includeHidden, false);
    }

    @Override
    public List<Entry> listAll(String path) throws IOException {
        return list(path, true, true);
    }

    private List<Entry> list(String path, boolean includeHidden, boolean strict) throws IOException {
        String requested = normalize(path);
        byte[] xml = client.propFind(requested, "1");
        String basePath = PathUtil.pathOfUrl(client.getBaseUrl());
        List<DavParser.Resource> resources;
        try {
            resources = DavParser.parseMultiStatus(xml, false);
        } catch (IOException e) {
            throw new IOException("The server did not return a WebDAV listing "
                    + "(is the address a WebDAV collection?): " + e.getMessage(), e);
        }
        List<Entry> out = new ArrayList<>();
        for (DavParser.Resource resource : resources) {
            String relative = PathUtil.relative(resource.href, basePath);
            if (resource.status >= 400 || relative == null) {
                if (strict) {
                    throw new IOException("The server would not describe " + resource.href);
                }
                continue;
            }
            relative = normalize(relative);
            if (relative.equals(requested) || "/".equals(relative)) {
                continue; // the requested collection itself
            }
            String name = resource.displayName;
            String fromHref = JvmNames.name(relative);
            // The href keeps spaces at the ends, which the XML text of displayname loses.
            if (name == null || name.trim().isEmpty() || name.contains("/")
                    || name.trim().equals(fromHref.trim())) {
                name = fromHref;
            } else {
                name = name.trim();
            }
            if (name == null || name.isEmpty()) {
                continue;
            }
            if (!includeHidden && name.startsWith(".")) {
                continue;
            }
            boolean directory = resource.collection || PathUtil.isCollectionHref(resource.href);
            String mime = directory ? null : pickMime(resource, name);
            long size = directory ? -1L : resource.contentLength;
            out.add(new Entry(this, relative, name, directory, size, resource.lastModified, mime, resource.etag));
        }
        Collections.sort(out, LocalFileSystem.BY_NAME);
        return out;
    }

    private static String pickMime(DavParser.Resource resource, String name) {
        String guessed = MimeUtil.forName(name);
        if (resource.contentType != null && !resource.contentType.trim().isEmpty()) {
            String declared = resource.contentType.trim();
            int semicolon = declared.indexOf(';');
            if (semicolon > 0) {
                declared = declared.substring(0, semicolon).trim();
            }
            // Trust the server unless it is the generic fallback.
            if (!"application/octet-stream".equalsIgnoreCase(declared)
                    && !"application/octet-stream; charset=binary".equalsIgnoreCase(declared)) {
                return declared;
            }
        }
        return guessed;
    }

    @Override
    public Entry stat(final String path) throws IOException {
        String requested = normalize(path);
        byte[] xml = client.propFind(requested, "0");
        String basePath = PathUtil.pathOfUrl(client.getBaseUrl());
        List<DavParser.Resource> resources = DavParser.parseMultiStatus(xml, true);
        if (resources.isEmpty()) {
            throw new java.io.FileNotFoundException(requested);
        }
        DavParser.Resource resource = resources.get(0);
        String relative = PathUtil.relative(resource.href, basePath);
        if (relative == null || relative.isEmpty()) {
            relative = requested;
        }
        relative = normalize(relative);
        boolean directory = resource.collection || PathUtil.isCollectionHref(resource.href);
        String name = "/".equals(relative) ? label : JvmNames.name(relative);
        return new Entry(this, relative, name, directory,
                directory ? -1L : resource.contentLength, resource.lastModified,
                directory ? null : pickMime(resource, name), resource.etag);
    }

    @Override
    public boolean exists(String path) throws IOException {
        try {
            return client.exists(normalize(path));
        } catch (DavException e) {
            if (e.isNotFound()) {
                return false;
            }
            throw e;
        }
    }

    @Override
    public InputStream openInput(String path) throws IOException {
        byte[] data = client.getBytes(normalize(path));
        return new java.io.ByteArrayInputStream(data);
    }

    @Override
    public OutputStream openOutput(final String path, final long length) throws IOException {
        // WebDAV has no separate "create then write"; buffer and PUT on close.
        return new ByteArrayOutputStream() {
            private boolean closed;

            @Override
            public void close() throws IOException {
                if (closed) {
                    return;
                }
                closed = true;
                byte[] data = toByteArray();
                client.put(normalize(path), data, MimeUtil.forName(JvmNames.name(path)));
                super.close();
            }
        };
    }

    @Override
    public boolean writeFile(String path, InputStream source, long length, TransferListener listener)
            throws IOException {
        String target = normalize(path);
        client.putStream(target, source, length, MimeUtil.forName(JvmNames.name(target)),
                toDavProgress(listener));
        return true;
    }

    @Override
    public long readInto(String path, OutputStream sink, TransferListener listener) throws IOException {
        long[] transferred = new long[1];
        String target = normalize(path);
        client.getTo(target, sink, (done, total) -> {
            transferred[0] = done;
            return listener == null || listener.onProgress(done, total);
        });
        return transferred[0];
    }

    private static DavClient.Progress toDavProgress(final TransferListener listener) {
        if (listener == null) {
            return null;
        }
        return new DavClient.Progress() {
            @Override
            public boolean onProgress(long transferred, long total) {
                return listener.onProgress(transferred, total);
            }
        };
    }

    @Override
    public boolean mkdir(String path) throws IOException {
        String target = normalize(path);
        // A single new folder usually has an existing parent, but pasting a tree needs the
        // intermediate collections to exist as well.
        String parent = JvmNames.parent(target);
        if (!"/".equals(parent) && !exists(parent)) {
            client.mkcolRecursive(parent);
        }
        return client.mkcol(target);
    }

    @Override
    public boolean delete(String path) throws IOException {
        client.delete(normalize(path));
        return true;
    }

    @Override
    public boolean rename(String path, String newName) throws IOException {
        String cleaned = newName == null ? "" : newName.trim();
        if (cleaned.isEmpty() || cleaned.contains("/") || cleaned.contains("\\")) {
            throw new IOException("Invalid name");
        }
        String from = normalize(path);
        String to = JvmNames.join(JvmNames.parent(from), cleaned);
        if (to.equals(from)) {
            return true;
        }
        client.move(from, to, false);
        return true;
    }

    @Override
    public boolean moveTo(String path, FileSystem target, String targetPath) throws IOException {
        if (!(target instanceof WebDavFileSystem) || !getReference().equals(target.getReference())) {
            return false;
        }
        client.move(normalize(path), normalize(targetPath), false);
        return true;
    }

    @Override
    public void replace(String path, byte[] data) throws IOException {
        // A PUT replaces the resource only once the server has all of it.
        client.put(normalize(path), data, MimeUtil.forName(JvmNames.name(path)));
    }

    @Override
    public long getFreeSpace() {
        try {
            return quota(true);
        } catch (IOException e) {
            return -1L;
        }
    }

    @Override
    public long getTotalSpace() {
        try {
            return quota(false);
        } catch (IOException e) {
            return -1L;
        }
    }

    /** Queries the RFC 4331 quota properties; -1 when the server does not implement them. */
    private long quota(boolean available) throws IOException {
        byte[] xml = client.propFindBody("/", "0", DavClient.QUOTA_BODY);
        org.w3c.dom.Document doc = DavParser.parse(xml);
        String wanted = available ? "quota-available-bytes" : "quota-used-bytes";
        String value = firstText(doc.getDocumentElement(), wanted);
        if (value == null) {
            return -1L;
        }
        long parsed = DavParser.parseLong(value, -1L);
        if (!available && parsed >= 0) {
            long free = -1L;
            String freeValue = firstText(doc.getDocumentElement(), "quota-available-bytes");
            if (freeValue != null) {
                free = DavParser.parseLong(freeValue, -1L);
            }
            if (free >= 0) {
                return parsed + free;
            }
        }
        return parsed;
    }

    private static String firstText(org.w3c.dom.Element root, String localName) {
        if (root == null) {
            return null;
        }
        org.w3c.dom.NodeList nodes = root.getElementsByTagNameNS("*", localName);
        if (nodes.getLength() == 0) {
            nodes = root.getElementsByTagName("D:" + localName);
        }
        if (nodes.getLength() == 0) {
            nodes = root.getElementsByTagName(localName);
        }
        return nodes.getLength() == 0 ? null : nodes.item(0).getTextContent().trim();
    }

    @Override
    public void close() {
        // HttpURLConnection needs no explicit teardown; connections are `Connection: close`.
    }

    private static String normalize(String path) {
        return DavClient.normalizePath(path);
    }
}
