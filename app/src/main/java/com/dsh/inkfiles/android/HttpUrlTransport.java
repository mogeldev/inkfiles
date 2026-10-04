package com.dsh.inkfiles.android;

import com.dsh.inkfiles.dav.DavClient;
import com.dsh.inkfiles.dav.SslCompat;
import com.dsh.inkfiles.dav.Transport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * {@link Transport} on top of {@code HttpURLConnection}: present on every Android version
 * and the only HTTP client this app needs, which keeps the APK free of extra libraries.
 */
public class HttpUrlTransport implements Transport {

    private final String userAgent;
    private final String authorization;
    private final boolean allowSelfSigned;
    private final boolean legacyTls;
    private final com.dsh.inkfiles.dav.DavClient.Progress progress;

    public HttpUrlTransport(String userAgent, String authorizationHeader, boolean allowSelfSigned) {
        this(userAgent, authorizationHeader, allowSelfSigned, false);
    }

    public HttpUrlTransport(String userAgent, String authorizationHeader, boolean allowSelfSigned,
                            boolean legacyTls) {
        this(userAgent, authorizationHeader, allowSelfSigned, legacyTls, null);
    }

    public HttpUrlTransport(String userAgent, String authorizationHeader, boolean allowSelfSigned,
                            boolean legacyTls, com.dsh.inkfiles.dav.DavClient.Progress progress) {
        this.userAgent = userAgent;
        this.authorization = authorizationHeader;
        this.allowSelfSigned = allowSelfSigned;
        this.legacyTls = legacyTls;
        this.progress = progress;
    }

    @Override
    public boolean isLegacyTls() {
        return legacyTls;
    }

    /**
     * Which TLS plan this transport offers. The default is deliberately the pinned TLS 1.2
     * one: it is what current servers speak, and pinning is what makes JSSE report the
     * server's real alert instead of the old SSLv23 shim's "unsupported protocol".
     */
    SslCompat.Mode tlsMode() {
        return legacyTls ? SslCompat.Mode.LEGACY : SslCompat.Mode.TLS12;
    }

    /** Streams a request body, reporting progress and honouring cancellation. */
    static void writeWithProgress(InputStream source, OutputStream out, long total,
                                  com.dsh.inkfiles.dav.DavClient.Progress progress) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long done = 0;
        int read;
        int lastPercent = -1;
        while ((read = source.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            done += read;
            if (progress != null) {
                int percent = total > 0 ? (int) (done * 100 / total) : -1;
                if (percent != lastPercent) {
                    lastPercent = percent;
                    if (!progress.onProgress(done, total)) {
                        throw new IOException("Cancelled");
                    }
                }
            }
        }
        if (progress != null) {
            progress.onProgress(done, total);
        }
    }

    @Override
    public Call open(String method, String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setRequestProperty("User-Agent", userAgent);
        connection.setRequestProperty("Accept", "*/*");
        if (authorization != null) {
            connection.setRequestProperty("Authorization", authorization);
        }
        if (connection instanceof javax.net.ssl.HttpsURLConnection) {
            javax.net.ssl.HttpsURLConnection https = (javax.net.ssl.HttpsURLConnection) connection;
            SslCompat.Mode mode = tlsMode();
            SslCompat.apply(https, allowSelfSigned, mode);
            // Bind the socket factory to this host so the ClientHello carries the SNI
            // server_name. Name-based reverse proxies need it to choose the certificate.
            try {
                URL target = new URL(url);
                int port = target.getPort() > 0 ? target.getPort()
                        : ("https".equalsIgnoreCase(target.getProtocol()) ? 443 : 80);
                javax.net.ssl.SSLSocketFactory factory =
                        SslCompat.forHost(target.getHost(), port, allowSelfSigned, mode);
                if (factory != null) {
                    https.setSSLSocketFactory(factory);
                }
            } catch (Throwable ignored) {
                // the shared factory from apply() is already installed
            }
            https.setHostnameVerifier(new javax.net.ssl.HostnameVerifier() {
                @Override
                public boolean verify(String hostname, javax.net.ssl.SSLSession session) {
                    return true; // record the verdict ourselves, then report it to the user
                }
            });
        }
        return new UrlCall(connection);
    }

    private final class UrlCall implements Call {

        private final HttpURLConnection connection;
        private final Map<String, String> headers = new LinkedHashMap<>();
        private long length = -1L;
        private int connectTimeout = 15000;
        private int readTimeout = 30000;
        private boolean wroteBody;
        private com.dsh.inkfiles.dav.DavClient.Progress progress;

        UrlCall(HttpURLConnection connection) {
            this.connection = connection;
        }

        @Override
        public Call header(String name, String value) {
            if (value != null) {
                headers.put(name, value);
            }
            return this;
        }

        /** Applies every collected header to the connection, in insertion order. */
        private void applyHeaders() {
            if (authorization != null && !headers.containsKey("Authorization")) {
                connection.setRequestProperty("Authorization", authorization);
            }
            for (Map.Entry<String, String> header : headers.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
        }

        @Override
        public Call bodyLength(long byteLength) {
            this.length = byteLength;
            return this;
        }

        @Override
        public Call timeout(int connectMs, int readMs) {
            this.connectTimeout = connectMs;
            this.readTimeout = readMs;
            return this;
        }

        @Override
        public Call progress(com.dsh.inkfiles.dav.DavClient.Progress reporter) {
            this.progress = reporter;
            return this;
        }

        @Override
        public Call write(String body) throws IOException {
            return write(body.getBytes("UTF-8"), 0, body.getBytes("UTF-8").length);
        }

        @Override
        public Call write(byte[] body, int offset, int count) throws IOException {
            bodyLength(count);
            prepareBody();
            OutputStream out = connection.getOutputStream();
            out.write(body, offset, count);
            out.flush();
            wroteBody = true;
            return this;
        }

        @Override
        public Call writeFrom(InputStream source, long byteLength) throws IOException {
            bodyLength(byteLength);
            prepareBody();
            OutputStream out = connection.getOutputStream();
            try {
                writeWithProgress(source, out, byteLength, progress);
            } finally {
                out.flush();
            }
            wroteBody = true;
            return this;
        }

        private void prepareBody() {
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(readTimeout);
            applyHeaders();
            if (length >= 0 && length <= Integer.MAX_VALUE) {
                connection.setFixedLengthStreamingMode((int) length);
            } else {
                connection.setChunkedStreamingMode(64 * 1024);
            }
            connection.setDoOutput(true);
        }

        @Override
        public int status() throws IOException {
            connection.setConnectTimeout(connectTimeout);
            connection.setReadTimeout(readTimeout);
            applyHeaders();
            int status;
            try {
                status = connection.getResponseCode();
            } catch (IOException e) {
                // The handshake happens here, on the first real I/O. Recording the settings
                // that were in force turns "the handshake failed" into something the user can
                // act on when the failure is reported back.
                if (connection instanceof javax.net.ssl.HttpsURLConnection) {
                    try {
                        SslCompat.noteHandshakeFailure(tlsMode(), e);
                    } catch (Throwable ignored) {
                        // diagnostics must never mask the real failure
                    }
                }
                throw e;
            }
            // The handshake is definitely finished now, so record what it negotiated. This is
            // what makes a phone-side failure diagnosable from the device itself.
            if (connection instanceof javax.net.ssl.HttpsURLConnection) {
                try {
                    SslCompat.capture((javax.net.ssl.HttpsURLConnection) connection,
                            connection.getURL().getHost(), true);
                } catch (Throwable ignored) {
                    // never let diagnostics break a request
                }
            }
            return status;
        }

        @Override
        public String statusMessage() throws IOException {
            return connection.getResponseMessage();
        }

        @Override
        public String header(String name) {
            return connection.getHeaderField(name);
        }

        @Override
        public String url() {
            return connection.getURL().toString();
        }

        @Override
        public long contentLength() {
            return connection.getContentLength();
        }

        @Override
        public String contentEncoding() throws IOException {
            return connection.getContentEncoding();
        }

        @Override
        public byte[] readBytes(int limit) throws IOException {
            InputStream in = stream();
            if (in == null) {
                return new byte[0];
            }
            try {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream(
                        limit > 0 ? Math.min(Math.max(64, (int) contentLength()), limit) : 4096);
                byte[] chunk = new byte[8192];
                int read;
                int total = 0;
                while ((read = in.read(chunk)) != -1) {
                    if (limit > 0 && total + read > limit) {
                        read = limit - total;
                    }
                    if (read <= 0) {
                        break;
                    }
                    buffer.write(chunk, 0, read);
                    total += read;
                    if (limit > 0 && total >= limit) {
                        break;
                    }
                }
                return buffer.toByteArray();
            } finally {
                DavClient.closeQuietly(in);
            }
        }

        @Override
        public String readText(int limit) throws IOException {
            return new String(readBytes(limit), "UTF-8");
        }

        @Override
        public void readTo(OutputStream sink, DavClient.Progress progress) throws IOException {
            InputStream in = stream();
            if (in == null) {
                return;
            }
            long total = contentLength();
            try {
                byte[] buffer = new byte[64 * 1024];
                long done = 0;
                int read;
                int lastPercent = -1;
                while ((read = in.read(buffer)) != -1) {
                    sink.write(buffer, 0, read);
                    done += read;
                    if (progress != null) {
                        int percent = total > 0 ? (int) (done * 100 / total) : -1;
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            if (!progress.onProgress(done, total)) {
                                throw new IOException("Cancelled");
                            }
                        }
                    }
                }
                sink.flush();
                if (progress != null) {
                    progress.onProgress(done, total);
                }
            } finally {
                DavClient.closeQuietly(in);
            }
        }

        private InputStream stream() throws IOException {
            InputStream in = null;
            try {
                in = status() >= 400 ? connection.getErrorStream() : connection.getInputStream();
            } catch (IOException e) {
                in = connection.getErrorStream();
                if (in == null) {
                    throw e;
                }
            }
            if (in == null) {
                return null;
            }
            if ("gzip".equalsIgnoreCase(connection.getContentEncoding())) {
                return new GZIPInputStream(in);
            }
            return in;
        }

        @Override
        public void close() {
            connection.disconnect();
        }
    }
}
