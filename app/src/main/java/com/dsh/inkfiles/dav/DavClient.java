package com.dsh.inkfiles.dav;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A small, dependency-free WebDAV client.
 *
 * <p>The HTTP work is delegated to a {@link Transport}, so the same client logic runs on
 * Android (over {@code HttpURLConnection}) and in the JVM test harness (over a plain
 * socket), which lets every WebDAV verb be tested against a real server.</p>
 *
 * <p>Supported methods: OPTIONS, PROPFIND (Depth 0/1), GET, PUT, MKCOL, DELETE,
 * MOVE, COPY, HEAD.</p>
 */
public class DavClient {

    /** HTTP status line of a {@code 207 Multi-Status} response. */
    public static final int MULTI_STATUS = 207;
    private static final int MAX_REDIRECTS = 5;
    /** Cap for a body that is shown to the user: an error page is never needed in full. */
    private static final int MAX_ERROR_BODY = 64 * 1024;
    /**
     * Cap for a body that has to be parsed, such as a PROPFIND listing.
     *
     * <p>A parsed body must arrive whole. Capping it at the error-page size silently truncated
     * any collection whose listing was larger, and the failure surfaced in the XML parser as
     * "malformed WebDAV XML ... is the address a WebDAV collection?" - which blames the address
     * for what is really a size problem. A collection bigger than this is now reported as such
     * instead of being handed to the parser half-read.</p>
     */
    private static final int MAX_PARSED_BODY = 8 * 1024 * 1024;
    /** Cap for a whole file held in memory, for the viewer and server to server copies. */
    private static final int MAX_FILE_BODY = 48 * 1024 * 1024;


    public static final String PROPFIND_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                    + "<D:propfind xmlns:D=\"DAV:\">\n"
                    + "  <D:prop>\n"
                    + "    <D:resourcetype/>\n"
                    + "    <D:getcontentlength/>\n"
                    + "    <D:getlastmodified/>\n"
                    + "    <D:getcontenttype/>\n"
                    + "    <D:displayname/>\n"
                    + "    <D:getetag/>\n"
                    + "  </D:prop>\n"
                    + "</D:propfind>\n";

    public static final String QUOTA_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                    + "<D:propfind xmlns:D=\"DAV:\"><D:prop>"
                    + "<D:quota-available-bytes/><D:quota-used-bytes/>"
                    + "</D:prop></D:propfind>";

    /** Progress callback for long transfers. */
    public interface Progress {
        /** @return false to abort the transfer */
        boolean onProgress(long transferred, long total);
    }

    private final String baseUrl;
    private final String basePath;
    private final String authorization;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private volatile boolean allowSelfSigned;
    private volatile boolean legacyTls;
    private volatile Transport transport;
    /** Guards against bouncing between TLS modes more than once per client. */
    private volatile boolean tlsFallbackDone;
    private IOException tlsFailure;
    private String allowedMethods = "";
    private String serverHeader = "";

    public DavClient(String baseUrl, String username, String password,
                     int connectTimeoutMs, int readTimeoutMs) {
        this(baseUrl, username, password, connectTimeoutMs, readTimeoutMs, null);
    }

    /**
     * @param transport transport to use, or null for the platform transport (looked up by
     *                  reflection so this class stays free of Android imports)
     */
    public DavClient(String baseUrl, String username, String password,
                     int connectTimeoutMs, int readTimeoutMs, Transport transport) {
        this.baseUrl = requireHttpUrl(baseUrl);
        this.basePath = pathOf(this.baseUrl);
        this.connectTimeoutMs = connectTimeoutMs <= 0 ? 15000 : connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs <= 0 ? 30000 : readTimeoutMs;
        String user = username == null || username.isEmpty() ? null : username;
        this.authorization = user == null ? null
                : "Basic " + Base64.encodeUtf8(user + ":" + (password == null ? "" : password));
        this.transport = transport;
        if (transport != null && transport.isLegacyTls()) {
            this.legacyTls = true;
            this.tlsFallbackDone = true;
        }
    }

    /**
     * Starts with TLS 1.0 era settings, for a server that was already found to need them.
     * Safe to call before the first request.
     */
    public DavClient withLegacyTls(boolean legacy) {
        setLegacyTls(legacy);
        // Only an explicit choice is final. Starting on the modern plan must leave the automatic
        // fallback available, otherwise the message "failed in both modern and legacy modes"
        // reports a retry that never happened.
        this.tlsFallbackDone = legacy;
        return this;
    }

    /** Creates the transport the app should use; registered once at startup. */
    public interface TransportFactory {
        Transport create(String userAgent, String authorization, boolean allowSelfSigned,
                         boolean legacyTls);
    }

    private static volatile TransportFactory transportFactory;

    /** Registers the platform transport. The Android application calls this in onCreate. */
    public static void setTransportFactory(TransportFactory factory) {
        transportFactory = factory;
    }

    /** True when TLS 1.0 era settings were needed to talk to this server. */
    public boolean isLegacyTls() {
        return legacyTls;
    }

    /**
     * Switches between modern and legacy TLS settings. Called before the first request by
     * {@link #setLegacyTls(boolean)}, or automatically from {@link #execute} when a handshake
     * fails in a way that suggests the server only speaks the older protocol.
     */
    private void setLegacyTls(boolean legacy) {
        synchronized (this) {
            if (this.legacyTls == legacy && transport != null) {
                return;
            }
            this.legacyTls = legacy;
            this.transport = null; // rebuilt on the next request with the new settings
        }
    }

    private Transport transport() {
        Transport local = transport;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            if (transport == null) {
                TransportFactory factory = transportFactory;
                if (factory == null) {
                    factory = ReflectiveTransport.INSTANCE;
                }
                transport = factory.create("DshWebDavFileManager/1.0 (Android)",
                        null, allowSelfSigned, legacyTls);
                if (transport == null) {
                    throw new IllegalStateException("No HTTP transport registered");
                }
            }
            return transport;
        }
    }

    /**
     * Fallback transport lookup used when no factory was registered, so the protocol layer
     * also works when something constructs it without an application object.
     */
    private static final class ReflectiveTransport implements TransportFactory {
        static final ReflectiveTransport INSTANCE = new ReflectiveTransport();

        @Override
        public Transport create(String userAgent, String authorization, boolean allowSelfSigned,
                                boolean legacyTls) {
            try {
                Class<?> clazz = Class.forName("com.dsh.inkfiles.android.HttpUrlTransport");
                return (Transport) clazz
                        .getConstructor(String.class, String.class, boolean.class, boolean.class)
                        .newInstance(userAgent, authorization, Boolean.valueOf(allowSelfSigned),
                                Boolean.valueOf(legacyTls));
            } catch (Exception e) {
                throw new IllegalStateException(
                        "No HTTP transport available: pass one to the constructor", e);
            }
        }
    }

    public static String requireHttpUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            throw new IllegalArgumentException("Server address is empty");
        }
        String trimmed = url.trim();
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            trimmed = "https://" + trimmed;
        }
        return trimmed;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    /**
     * Controls certificate handling for the platform transport. Must be called before the
     * first request (the app sets it right after constructing the client).
     */
    public void setAllowSelfSigned(boolean allow) {
        this.allowSelfSigned = allow;
    }

    public String getAllowedMethods() {
        return allowedMethods;
    }

    public String getServerHeader() {
        return serverHeader;
    }

    public boolean supports(String method) {
        return allowedMethods != null
                && allowedMethods.toUpperCase(Locale.US).contains(method.toUpperCase(Locale.US));
    }

    // ---------------------------------------------------------------- verbs

    /** Issues OPTIONS to learn what the server supports; also a cheap reachability check. */
    public Result options(String path) throws IOException {
        return execute("OPTIONS", path, headers("Depth", "0"), null, (Transfer) null);
    }
    /** PROPFIND with the given Depth ("1" for a listing, "0" for one resource). */
    public byte[] propFind(String path, String depth) throws IOException {
        return propFindBody(path, depth, PROPFIND_BODY);
    }

    /** PROPFIND with a caller supplied property request. */
    public byte[] propFindBody(String path, String depth, String body) throws IOException {
        byte[] request = utf8(body == null ? PROPFIND_BODY : body);
        Result result = execute("PROPFIND", path,
                headers("Depth", depth == null ? "1" : depth,
                        "Content-Type", "application/xml; charset=utf-8"),
                request, new Transfer(null, null));
        if (result.status != MULTI_STATUS && result.status != 200) {
            throw fail(result, path);
        }
        if (result.body.length == 0) {
            throw new IOException("Empty PROPFIND response body from " + path);
        }
        return result.body;
    }

    /** HEAD, used for existence checks and metadata. */
    public Result head(String path) throws IOException {
        return execute("HEAD", path, headers("Depth", "0"), null, (Transfer) null);
    }

    /** GET into memory; intended for the viewer, not for large files. */
    public byte[] getBytes(String path) throws IOException {
        Transfer transfer = new Transfer(null, null);
        transfer.limit = MAX_FILE_BODY;
        Result result = execute("GET", path, headers("Accept-Encoding", "identity"), null, transfer);
        if (!result.ok()) {
            throw fail(result, path);
        }
        return result.body;
    }

    /** GET whose body is streamed to {@code sink}. */
    public void getTo(String path, OutputStream sink, Progress progress) throws IOException {
        Transfer transfer = new Transfer(sink, progress);
        Result result = execute("GET", path, headers("Accept-Encoding", "identity"), null, transfer);
        if (!result.ok()) {
            throw fail(result, path);
        }
    }

    /** PUT from memory. */
    public void put(String path, byte[] data, String contentType) throws IOException {
        put(path, data, contentType, null);
    }

    public void put(String path, byte[] data, String contentType, String ifMatch) throws IOException {
        Result result = execute("PUT", path,
                headers("Content-Type", contentType == null ? "application/octet-stream" : contentType,
                        "If-Match", ifMatch == null ? null : ifMatch),
                data, (Transfer) null);
        checkSuccess(result, path);
    }

    /** PUT streamed from disk or from a content provider; length may be unknown. */
    public void putStream(String path, InputStream source, long contentLength,
                          String contentType, Progress progress) throws IOException {
        Transfer transfer = new Transfer(null, progress);
        transfer.source = source;
        transfer.length = contentLength;
        Result result = execute("PUT", path,
                headers("Content-Type", contentType == null ? "application/octet-stream" : contentType,
                        "Expect", "100-Continue"),
                null, transfer);
        checkSuccess(result, path);
    }

    /** Creates a collection. Returns false when it already existed (405). */
    public boolean mkcol(String path) throws IOException {
        Transfer empty = new Transfer(null, null);
        Result result = execute("MKCOL", path, headers(), null, empty);
        if (result.status == 201 || result.status == 200 || result.status == 204) {
            return true;
        }
        if (result.status == 405) {
            return false;
        }
        throw fail(result, path);
    }

    /** Creates every missing collection along {@code path} ("mkdir -p"). */
    public void mkcolRecursive(String path) throws IOException {
        String normalized = normalizePath(path);
        if (normalized.isEmpty() || "/".equals(normalized)) {
            return;
        }
        String[] segments = normalized.substring(1).split("/");
        StringBuilder built = new StringBuilder();
        for (String segment : segments) {
            if (segment.isEmpty()) {
                continue;
            }
            built.append('/').append(segment);
            String candidate = built.toString();
            if (!exists(candidate)) {
                mkcol(candidate);
            }
        }
    }

    public void delete(String path) throws IOException {
        Result result = execute("DELETE", path, headers(), null, (Transfer) null);
        if (result.status == 404) {
            return; // already gone
        }
        checkSuccess(result, path);
    }

    /** MOVE with the destination computed from a path on the same server. */
    public void move(String from, String to, boolean overwrite) throws IOException {
        Result result = execute("MOVE", from, destinationHeaders(to, overwrite), null, new Transfer(null, null));
        checkSuccess(result, from);
    }

    /** COPY with the destination computed from a path on the same server. */
    public void copy(String from, String to, boolean overwrite) throws IOException {
        Result result = execute("COPY", from, destinationHeaders(to, overwrite), null, new Transfer(null, null));
        checkSuccess(result, from);
    }


    private List<String[]> destinationHeaders(String to, boolean overwrite) {
        return headers("Destination", urlFor(to), "Overwrite", overwrite ? "T" : "F",
                "Depth", "infinity");
    }


    /** True when the resource exists (PROPFIND Depth 0 returns 207). */
    public boolean exists(String path) throws IOException {
        try {
            propFind(path, "0");
            return true;
        } catch (DavException e) {
            if (e.isNotFound()) {
                return false;
            }
            throw e;
        }
    }

    // ------------------------------------------------------------- internals

    private static final class Transfer {
        final OutputStream sink;
        final Progress progress;
        InputStream source;
        long length = -1L;
        int limit = MAX_PARSED_BODY;

        Transfer(OutputStream sink, Progress progress) {
            this.sink = sink;
            this.progress = progress;
        }
    }

    /** Outcome of a request. */
    public static final class Result {
        public final int status;
        public final String message;
        public final String etag;
        public final String location;
        public final String url;
        public final String dav;
        public final byte[] body;

        Result(int status, String message, byte[] body, String etag, String location, String url, String dav) {            this.status = status;
            this.message = message;
            this.body = body == null ? new byte[0] : body;
            this.etag = etag;
            this.location = location;
            this.url = url;
            this.dav = dav;
        }

        boolean ok() {
            return (status >= 200 && status < 300) || status == MULTI_STATUS;
        }

        String text() {
            try {
                return new String(body, "UTF-8");
            } catch (UnsupportedEncodingException e) {
                return new String(body);
            }
        }
    }

    private static List<String[]> headers(String... pairs) {
        List<String[]> out = new ArrayList<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                out.add(new String[]{pairs[i], pairs[i + 1]});
            }
        }
        return out;
    }

    /**
     * Runs one logical request: opens the call, follows redirects, retries a connection
     * that broke before any response arrived, and reads whatever the caller asked for.
     *
     * @param body     fixed request body, or null
     * @param transfer streamed transfer, or null to skip reading the response body
     */
    private Result execute(String method, String path, List<String[]> headers,
                           byte[] body, Transfer transfer) throws IOException {
        String url = urlFor(path);
        String currentMethod = method;
        Throwable lastFailure = null;

        for (int attempt = 0; attempt < 3; attempt++) {
            boolean retryable = transfer == null || transfer.source == null;
            if (attempt > 0 && (!retryable || !retryTls(attempt))) {
                break;
            }
            try {
                for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
                    Transport.Call call = transport().open(currentMethod, url);
                    try {
                        call.timeout(connectTimeoutMs, readTimeoutMs);
                        if (authorization != null && mayLogInAt(urlFor("/"), url)) {
                            call.header("Authorization", authorization);
                        }
                        for (String[] header : headers) {
                            call.header(header[0], header[1]);
                        }
                        if (transfer != null && transfer.source != null) {
                            call.progress(transfer.progress);
                            call.writeFrom(transfer.source, transfer.length);
                        } else if (body != null) {
                            call.write(body, 0, body.length);
                        } else if (transfer == null && needsBody(currentMethod)) {
                            // MKCOL/DELETE/MOVE/COPY must carry an explicit zero length.
                            call.bodyLength(0);
                        }
                        int status = call.status();
                        if (isRedirect(status)) {
                            String location = call.header("Location");
                            call.close();
                            if (location == null) {
                                throw new IOException("Redirect without a Location header");
                            }
                            url = resolveRedirect(url, location);
                            if (status == 303) {
                                currentMethod = "GET";
                                body = null;
                                transfer = new Transfer(null, null);
                            }
                            continue;
                        }

                        Transport.Call finished = call;
                        String message = safeMessage(finished);
                        String etag = finished.header("ETag");
                        String location = finished.header("Location");
                        String dav = finished.header("DAV");
                        String finalUrl = finished.url();
                        if (dav != null) {
                            serverHeader = dav;
                        }
                        if ("OPTIONS".equals(method)) {
                            String allow = finished.header("Allow");
                            allowedMethods = allow == null ? "" : allow;
                        }

                        byte[] responseBody;
                        if (transfer != null && transfer.sink != null
                                && status >= 200 && status < 300) {
                            finished.readTo(transfer.sink, transfer.progress);
                            responseBody = new byte[0];
                        } else if (readBodyWanted(transfer)) {
                            // Read to parse, or read to show? A body that is parsed has to be
                            // whole; an error page only has to be recognisable.
                            boolean parsed = status < 400;
                            int limit = parsed ? transfer.limit : MAX_ERROR_BODY;
                            responseBody = finished.readBytes(limit);
                            if (parsed && responseBody.length >= limit) {
                                throw new IOException(oversizedBody(method, path, status, finished,
                                        responseBody.length, limit));
                            }
                        } else {
                            responseBody = new byte[0];
                        }
                        Result result = new Result(status, message, responseBody, etag, location,
                                finalUrl, dav);
                        finished.close();
                        return result;
                    } catch (IOException e) {
                        call.close();
                        throw e;
                    }
                }
                throw new IOException("Too many redirects for " + url);
            } catch (SpeculativeRetry e) {
                if (!retryable || attempt == 2) {
                    throw e.cause;
                }
                lastFailure = e.cause;
                sleep(300);
            } catch (IOException e) {
                // A connection that failed before we got a status is worth retrying - and
                // when the failure looks like a TLS negotiation problem, the second attempt
                // switches to the legacy protocol set, which is what old firmware needs.
                if (!retryable || attempt == 2 || isFatal(e)) {
                    throw e;
                }
                if (SslCompat.looksLikeTlsFailure(e)) {
                    tlsFailure = e;
                }
                lastFailure = e;
                sleep(300);
            }
        }
        // A TLS handshake that failed in both modes deserves an explanation in the message.
        if (tlsFailure != null && lastFailure == tlsFailure) {
            throw new javax.net.ssl.SSLException("TLS handshake failed in both modern and "
                    + "legacy modes: " + tlsFailure.getMessage());
        }
        throw lastFailure instanceof IOException ? (IOException) lastFailure
                : new IOException("Request failed: " + method + " " + path);
    }

    /**
     * Prepares the next attempt.
     *
     * @param attempt 1 means the first retry, 2 the second
     * @return false when there is nothing new to try and the loop should stop
     */
    private boolean retryTls(int attempt) {
        if (attempt == 1 && !tlsFallbackDone && tlsFailure != null) {
            // The server refused our handshake; try the TLS 1.0 era settings once.
            tlsFallbackDone = true;
            setLegacyTls(!legacyTls);
            return true;
        }
        // Plain network hiccup: the same settings are worth one more try.
        return attempt == 1;
    }

    /** Thrown when a speculative read of the response body failed, e.g. a closed socket. */
    private static final class SpeculativeRetry extends IOException {
        private static final long serialVersionUID = 1L;
        final IOException cause;

        SpeculativeRetry(IOException cause) {
            super(cause);
            this.cause = cause;
        }
    }

    private static boolean readBodyWanted(Transfer transfer) {
        return transfer != null && transfer.sink == null;
    }

    private static boolean needsBody(String method) {
        return "PUT".equals(method) || "DELETE".equals(method) || "MOVE".equals(method)
                || "COPY".equals(method) || "MKCOL".equals(method) || "PROPFIND".equals(method);
    }

    /**
     * Failures that a retry cannot fix. TLS problems are deliberately not listed here: those
     * are exactly what the legacy fallback retry exists for.
     */
    private static boolean isFatal(IOException e) {
        String message = String.valueOf(e.getMessage()).toLowerCase(Locale.US);
        return message.contains("unknownhost") || message.contains("no address associated")
                || message.contains("cleartext");
    }

    private static String safeMessage(Transport.Call call) {
        try {
            String message = call.statusMessage();
            return message == null ? "" : message;
        } catch (IOException e) {
            return "";
        }
    }

    private void checkSuccess(Result result, String path) throws IOException {
        if (result.status < 200 || result.status >= 300) {
            throw fail(result, path);
        }
    }

    /**
     * Explains a response body that hit {@link #MAX_PARSED_BODY} instead of being parsed.
     *
     * <p>The size alone is not enough to act on, so the answer, its declared length and its
     * content type are added: they tell a failure caused by a genuinely enormous collection
     * apart from one where the server answered a WebDAV verb with something that is not
     * WebDAV at all.</p>
     */
    private static String oversizedBody(String method, String path, int status,
                                        Transport.Call call, int read, int limit) {
        StringBuilder sb = new StringBuilder();
        boolean file = "GET".equals(method);
        sb.append(file ? "The file " : "The listing for ").append(path).append(" is larger than ")
                .append(limit / (1024 * 1024)).append(" MB, which is more than this device can ")
                .append(file ? "hold in memory. Download it instead."
                        : "hold as one document. Open a subfolder, or use a collection with fewer entries.");
        sb.append(" [").append(method).append(' ').append(path).append(" answered ").append(status);
        String type = safeHeader(call, "Content-Type");
        if (type != null && !type.isEmpty()) {
            sb.append(", type ").append(type);
        }
        String encoding = safeContentEncoding(call);
        if (encoding != null && !encoding.isEmpty()) {
            sb.append(", encoding ").append(encoding);
        }
        long declared = -1L;
        try {
            declared = call.contentLength();
        } catch (IOException ignored) {
            // diagnostics must never replace the real failure
        }
        sb.append(", read ").append(read).append(" bytes");
        if (declared >= 0) {
            sb.append(" of ").append(declared).append(" declared");
        }
        sb.append(']');
        return sb.toString();
    }

    private static String safeHeader(Transport.Call call, String name) {
        try {
            return call.header(name);
        } catch (IOException e) {
            return null;
        }
    }

    private static String safeContentEncoding(Transport.Call call) {
        try {
            return call.contentEncoding();
        } catch (IOException e) {
            return null;
        }
    }

    private DavException fail(Result result, String path) {
        String detail = result.message == null ? "" : result.message.trim();
        // Servers usually answer with the bare reason phrase ("Unauthorized"), which tells a
        // user nothing. Fall back to the explanation for well known status codes.
        if (detail.isEmpty() || detail.equalsIgnoreCase(genericReason(result.status))) {
            detail = DavException.defaultMessage(result.status);
        }
        String bodyText = result.text();
        if (bodyText.length() > 0 && bodyText.length() < 400 && bodyText.indexOf('<') < 0) {
            detail = bodyText;
        }
        return new DavException(result.status, detail + " [" + path + "]");
    }

    private static String genericReason(int status) {
        switch (status) {
            case 200: return "OK";
            case 201: return "Created";
            case 204: return "No Content";
            case 207: return "Multi-Status";
            case 301: return "Moved Permanently";
            case 302: return "Found";
            case 304: return "Not Modified";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 409: return "Conflict";
            case 412: return "Precondition Failed";
            case 423: return "Locked";
            case 500: return "Internal Server Error";
            case 501: return "Not Implemented";
            case 502: return "Bad Gateway";
            case 503: return "Service Unavailable";
            case 507: return "Insufficient Storage";
            default: return "";
        }
    }

    /** Turns a filesystem-ish path into an absolute, percent-encoded URL. */
    public String urlFor(String path) {
        String normalized = normalizePath(path);
        StringBuilder url = new StringBuilder(baseUrl);
        while (url.length() > 0 && url.charAt(url.length() - 1) == '/') {
            url.setLength(url.length() - 1);
        }
        if (normalized.isEmpty() || "/".equals(normalized)) {
            return url.length() == 0 ? "/" : url.toString() + "/";
        }
        for (String segment : normalized.substring(1).split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            url.append('/').append(encodePathSegment(segment));
        }
        return url.toString();
    }

    public static String normalizePath(String path) {
        if (path == null) {
            return "/";
        }
        String p = path;
        if (p.isEmpty()) {
            return "/";
        }
        p = p.replace('\\', '/');
        int scheme = p.indexOf("://");
        if (scheme >= 0) {
            int slash = p.indexOf('/', scheme + 3);
            p = slash >= 0 ? p.substring(slash) : "/";
        }
        while (p.contains("//")) {
            p = p.replace("//", "/");
        }
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        while (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    /** Percent-encodes one path segment. It is a file name, so a % in it is a literal %. */
    public static String encodePathSegment(String segment) {
        StringBuilder out = new StringBuilder(segment.length() + 8);
        byte[] bytes;
        try {
            bytes = segment.getBytes("UTF-8");
        } catch (UnsupportedEncodingException e) {
            bytes = segment.getBytes();
        }
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            char c = (char) b;
            if (isUnreserved(c) || c == ':' || c == '@' || c == '&' || c == '=' || c == '+'
                    || c == '$' || c == ',' || c == ';' || c == '!' || c == '*' || c == '\''
                    || c == '(' || c == ')') {
                out.append(c);
            } else {
                out.append('%');
                out.append(Character.toUpperCase(Character.forDigit((b >> 4) & 0xF, 16)));
                out.append(Character.toUpperCase(Character.forDigit(b & 0xF, 16)));
            }
        }
        return out.toString();
    }

    private static boolean isUnreserved(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                || c == '-' || c == '.' || c == '_' || c == '~';
    }

    /** Same scheme, host and port as the saved address, or its upgrade from http to https. */
    public static boolean mayLogInAt(String saved, String target) throws IOException {
        URL a = new URL(saved);
        URL b = new URL(target);
        if (!a.getHost().equalsIgnoreCase(b.getHost())) {
            return false;
        }
        int from = a.getPort() > 0 ? a.getPort() : a.getDefaultPort();
        int to = b.getPort() > 0 ? b.getPort() : b.getDefaultPort();
        return a.getProtocol().equalsIgnoreCase(b.getProtocol()) ? from == to
                : "https".equalsIgnoreCase(b.getProtocol()) && from == 80 && to == 443;
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static String resolveRedirect(String currentUrl, String location) throws IOException {
        String loc = location.trim();
        if (loc.startsWith("http://") || loc.startsWith("https://")) {
            return loc;
        }
        return new URL(new URL(currentUrl), loc).toString();
    }

    static String pathOf(String url) {
        try {
            String path = new URL(url).getPath();
            return path == null || path.isEmpty() ? "/" : path;
        } catch (Exception e) {
            return "/";
        }
    }

    static byte[] utf8(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s.getBytes();
        }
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

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
