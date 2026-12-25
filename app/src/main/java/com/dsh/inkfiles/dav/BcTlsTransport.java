package com.dsh.inkfiles.dav;

import org.bouncycastle.crypto.tls.TlsClientProtocol;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * HTTPS for devices whose own TLS library cannot manage it, speaking HTTP/1.1 over a socket
 * wrapped by BouncyCastle's TLS client.
 *
 * <p>{@link HttpUrlTransport} still serves plain {@code http://} URLs; this one is used for
 * {@code https://} so that the TLS layer is one the app controls. That matters on the target
 * device, where the platform library offers no cipher suite a modern server accepts - see
 * {@link BcTlsClient} for the measurement.</p>
 *
 * <p>Request bodies are streamed: an upload is copied straight from its source to the socket
 * with progress reported as it goes, so a large file is never held in memory. Responses are
 * decoded from {@code Content-Length}, chunked encoding, or end of stream, and gunzipped if
 * the server compressed them. Each connection carries one request and is closed afterwards,
 * which is slower than reusing it but leaves no half-read response behind for the next one.</p>
 */
public final class BcTlsTransport implements Transport {

    private static final byte[] CRLF = {'\r', '\n'};
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String userAgent;
    private final String authorization;
    private final boolean allowSelfSigned;
    private final boolean legacyTls;

    public BcTlsTransport(String userAgent, String authorization, boolean allowSelfSigned,
                          boolean legacyTls) {
        this.userAgent = userAgent == null ? "WebDAV" : userAgent;
        this.authorization = authorization;
        this.allowSelfSigned = allowSelfSigned;
        this.legacyTls = legacyTls;
    }

    @Override
    public boolean isLegacyTls() {
        return legacyTls;
    }

    @Override
    public Call open(String method, String url) throws IOException {
        return new BcCall(method, url);
    }

    private final class BcCall implements Call {

        private final String method;
        private final String url;
        private final Map<String, String> headers = new LinkedHashMap<String, String>();

        private byte[] body;
        private InputStream bodySource;
        private long bodyLength = -1;
        private boolean hasBody;
        private int connectTimeout = 15000;
        private int readTimeout = 30000;
        private DavClient.Progress progress;

        private Socket socket;
        private TlsClientProtocol protocol;
        private InputStream in;
        private OutputStream out;

        private int status = -1;
        private String statusMessage = "";
        private final Map<String, String> responseHeaders = new LinkedHashMap<String, String>();
        private long contentLength = -1;
        private boolean chunked;
        private boolean bodyEof;
        private long bodyRead;
        private long chunkRemaining;
        private InputStream bodyStream;

        BcCall(String method, String url) {
            this.method = method;
            this.url = url;
        }

        @Override
        public Call header(String name, String value) {
            if (value != null) {
                headers.put(name, value);
            }
            return this;
        }

        @Override
        public Call bodyLength(long length) {
            this.bodyLength = length;
            this.hasBody = true;
            return this;
        }

        @Override
        public Call timeout(int connectMs, int readMs) {
            this.connectTimeout = connectMs;
            this.readTimeout = readMs;
            return this;
        }

        @Override
        public Call progress(DavClient.Progress reporter) {
            this.progress = reporter;
            return this;
        }

        @Override
        public Call write(String body) throws IOException {
            byte[] bytes = body.getBytes("UTF-8");
            return write(bytes, 0, bytes.length);
        }

        @Override
        public Call write(byte[] data, int offset, int count) {
            byte[] copy = new byte[count];
            System.arraycopy(data, offset, copy, 0, count);
            this.body = copy;
            this.bodyLength = count;
            this.hasBody = true;
            return this;
        }

        @Override
        public Call writeFrom(InputStream source, long length) {
            this.bodySource = source;
            this.bodyLength = length;
            this.hasBody = true;
            return this;
        }

        // ------------------------------------------------------------------ request

        /** Sends the request the first time anything needs the response. */
        private void send() throws IOException {
            if (status >= 0) {
                return;
            }
            URL parsed = new URL(url);
            boolean https = "https".equalsIgnoreCase(parsed.getProtocol());
            int port = parsed.getPort() > 0 ? parsed.getPort() : (https ? 443 : 80);
            String host = parsed.getHost();

            Socket raw = new Socket();
            raw.connect(new InetSocketAddress(host, port), connectTimeout);
            raw.setSoTimeout(readTimeout);
            raw.setTcpNoDelay(true);
            socket = raw;

            if (https) {
                BcTlsClient client = new BcTlsClient(host, legacyTls, allowSelfSigned);
                TlsClientProtocol tls = new TlsClientProtocol(raw.getInputStream(),
                        raw.getOutputStream(), RANDOM);
                tls.connect(client);
                protocol = tls;
                out = tls.getOutputStream();
                in = new BufferedInputStream(tls.getInputStream(), 8192);
                record(host, client);
            } else {
                out = raw.getOutputStream();
                in = new BufferedInputStream(raw.getInputStream(), 8192);
            }

            writeHead(parsed, port);
            writeBody();
            out.flush();
            readHead();
        }

        private void writeHead(URL parsed, int port) throws IOException {
            String path = parsed.getFile();
            if (path == null || path.isEmpty()) {
                path = "/";
            }
            boolean defaultPort = ("https".equalsIgnoreCase(parsed.getProtocol()) && port == 443)
                    || ("http".equalsIgnoreCase(parsed.getProtocol()) && port == 80);
            StringBuilder head = new StringBuilder(256);
            head.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            head.append("Host: ").append(parsed.getHost());
            if (!defaultPort) {
                head.append(':').append(port);
            }
            head.append("\r\n");
            head.append("User-Agent: ").append(userAgent).append("\r\n");
            head.append("Accept: */*\r\n");
            if (authorization != null && !headers.containsKey("Authorization")) {
                head.append("Authorization: ").append(authorization).append("\r\n");
            }
            if (hasBody && bodyLength >= 0) {
                head.append("Content-Length: ").append(bodyLength).append("\r\n");
            } else if (hasBody && bodySource != null) {
                head.append("Transfer-Encoding: chunked\r\n");
            }
            for (Map.Entry<String, String> header : headers.entrySet()) {
                head.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
            }
            // One request per connection: no half-read response can be mistaken for the next
            // request's answer.
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes("ISO-8859-1"));
        }

        private void writeBody() throws IOException {
            if (!hasBody) {
                return;
            }
            if (body != null) {
                out.write(body);
                if (progress != null) {
                    progress.onProgress(body.length, body.length);
                }
                return;
            }
            if (bodySource == null) {
                return; // an explicit zero length, already declared in the header
            }
            byte[] buffer = new byte[16 * 1024];
            long done = 0;
            int lastPercent = -1;
            if (bodyLength >= 0) {
                while (done < bodyLength) {
                    int want = (int) Math.min(buffer.length, bodyLength - done);
                    int read = bodySource.read(buffer, 0, want);
                    if (read <= 0) {
                        throw new IOException("The upload ended after " + done + " of "
                                + bodyLength + " bytes");
                    }
                    out.write(buffer, 0, read);
                    done += read;
                    lastPercent = report(done, bodyLength, lastPercent);
                }
            } else {
                int read;
                while ((read = bodySource.read(buffer)) > 0) {
                    out.write(Integer.toHexString(read).getBytes("ISO-8859-1"));
                    out.write(CRLF);
                    out.write(buffer, 0, read);
                    out.write(CRLF);
                    done += read;
                    lastPercent = report(done, -1, lastPercent);
                }
                out.write("0\r\n\r\n".getBytes("ISO-8859-1"));
            }
            if (progress != null) {
                progress.onProgress(done, bodyLength);
            }
        }

        private int report(long done, long total, int lastPercent) throws IOException {
            if (progress == null) {
                return lastPercent;
            }
            int percent = total > 0 ? (int) (done * 100 / total) : -1;
            if (percent != lastPercent) {
                if (!progress.onProgress(done, total)) {
                    throw new IOException("Cancelled");
                }
                return percent;
            }
            return lastPercent;
        }

        // ----------------------------------------------------------------- response

        private void readHead() throws IOException {
            String statusLine = readLine();
            // Skip informational responses such as "100 Continue".
            while (statusLine != null && statusLine.startsWith("HTTP/1.") && isInformational(statusLine)) {
                String line;
                while ((line = readLine()) != null && !line.isEmpty()) {
                    // discard interim headers
                }
                statusLine = readLine();
            }
            if (statusLine == null) {
                throw new IOException("The server closed the connection without answering");
            }
            String[] parts = statusLine.split(" ", 3);
            if (parts.length < 2) {
                throw new IOException("Malformed status line: " + statusLine);
            }
            try {
                status = Integer.parseInt(parts[1].trim());
            } catch (NumberFormatException e) {
                throw new IOException("Malformed status line: " + statusLine, e);
            }
            statusMessage = parts.length > 2 ? parts[2] : "";
            String line;
            while ((line = readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    responseHeaders.put(line.substring(0, colon).trim().toLowerCase(Locale.US),
                            line.substring(colon + 1).trim());
                }
            }
            chunked = "chunked".equalsIgnoreCase(responseHeaders.get("transfer-encoding"));
            String declared = responseHeaders.get("content-length");
            contentLength = declared == null ? -1 : Long.parseLong(declared);
            if ("HEAD".equals(method) || status == 204 || status == 304
                    || (status >= 100 && status < 200)) {
                bodyEof = true; // no body follows, so there is nothing to wait for
            }
        }

        private boolean isInformational(String statusLine) {
            String[] parts = statusLine.split(" ", 3);
            if (parts.length < 2) {
                return false;
            }
            try {
                int code = Integer.parseInt(parts[1].trim());
                return code >= 100 && code < 200;
            } catch (NumberFormatException e) {
                return false;
            }
        }

        private String readLine() throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream(64);
            int c;
            while ((c = in.read()) != -1) {
                if (c == '\n') {
                    break;
                }
                if (c != '\r') {
                    line.write(c);
                }
            }
            if (c == -1 && line.size() == 0) {
                return null;
            }
            return new String(line.toByteArray(), "ISO-8859-1");
        }

        /** The response body, framed and gunzipped when needed. */
        private InputStream bodyStream() {
            if (bodyStream == null) {
                InputStream framed = new InputStream() {
                    @Override
                    public int read() throws IOException {
                        byte[] one = new byte[1];
                        int read = read(one, 0, 1);
                        return read <= 0 ? -1 : one[0] & 0xff;
                    }

                    @Override
                    public int read(byte[] buffer, int offset, int length) throws IOException {
                        if (length == 0) {
                            return 0;
                        }
                        if (bodyEof) {
                            return -1;
                        }
                        if (chunked) {
                            return readChunk(buffer, offset, length);
                        }
                        if (contentLength >= 0) {
                            long remaining = contentLength - bodyRead;
                            if (remaining <= 0) {
                                bodyEof = true;
                                return -1;
                            }
                            int read = in.read(buffer, offset, (int) Math.min(length, remaining));
                            if (read > 0) {
                                bodyRead += read;
                            } else if (read == -1) {
                                throw cutOff();
                            }
                            return read;
                        }
                        int read = in.read(buffer, offset, length);
                        if (read == -1) {
                            bodyEof = true;
                        }
                        return read;
                    }
                };
                if ("gzip".equalsIgnoreCase(responseHeaders.get("content-encoding"))) {
                    try {
                        bodyStream = new GZIPInputStream(framed, 8192);
                    } catch (IOException e) {
                        bodyStream = framed;
                    }
                } else {
                    bodyStream = framed;
                }
            }
            return bodyStream;
        }

        private IOException cutOff() {
            return new IOException("The connection ended before the whole answer had arrived");
        }

        private int readChunk(byte[] buffer, int offset, int length) throws IOException {
            if (chunkRemaining == 0) {
                String sizeLine = readLine();
                if (sizeLine == null) {
                    throw cutOff();
                }
                int semicolon = sizeLine.indexOf(';');
                if (semicolon >= 0) {
                    sizeLine = sizeLine.substring(0, semicolon);
                }
                int size;
                try {
                    size = Integer.parseInt(sizeLine.trim(), 16);
                } catch (NumberFormatException e) {
                    throw new IOException("Malformed chunk size: " + sizeLine, e);
                }
                if (size == 0) {
                    String trailer;
                    while ((trailer = readLine()) != null && !trailer.isEmpty()) {
                        // discard trailers
                    }
                    bodyEof = true;
                    return -1;
                }
                chunkRemaining = size;
            }
            int read = in.read(buffer, offset, (int) Math.min(length, chunkRemaining));
            if (read == -1) {
                throw cutOff();
            }
            chunkRemaining -= read;
            if (chunkRemaining == 0) {
                readLine(); // the CRLF that ends the chunk
            }
            return read;
        }

        // -------------------------------------------------------------- Transport

        @Override
        public int status() throws IOException {
            send();
            return status;
        }

        @Override
        public String statusMessage() throws IOException {
            send();
            return statusMessage;
        }

        @Override
        public String header(String name) throws IOException {
            send();
            return responseHeaders.get(name.toLowerCase(Locale.US));
        }

        @Override
        public String url() {
            return url;
        }

        @Override
        public long contentLength() throws IOException {
            send();
            return contentLength;
        }

        @Override
        public String contentEncoding() throws IOException {
            send();
            return responseHeaders.get("content-encoding");
        }

        @Override
        public byte[] readBytes(int limit) throws IOException {
            send();
            InputStream source = bodyStream();
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = source.read(chunk)) > 0) {
                if (limit > 0 && buffer.size() + read > limit) {
                    read = limit - buffer.size();
                }
                if (read <= 0) {
                    break;
                }
                buffer.write(chunk, 0, read);
                if (limit > 0 && buffer.size() >= limit) {
                    break;
                }
            }
            return buffer.toByteArray();
        }

        @Override
        public String readText(int limit) throws IOException {
            return new String(readBytes(limit), "UTF-8");
        }

        @Override
        public void readTo(OutputStream sink, DavClient.Progress reporter) throws IOException {
            send();
            InputStream source = bodyStream();
            byte[] buffer = new byte[64 * 1024];
            long done = 0;
            int lastPercent = -1;
            int read;
            while ((read = source.read(buffer)) > 0) {
                sink.write(buffer, 0, read);
                done += read;
                if (reporter != null) {
                    int percent = contentLength > 0 ? (int) (done * 100 / contentLength) : -1;
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        if (!reporter.onProgress(done, contentLength)) {
                            throw new IOException("Cancelled");
                        }
                    }
                }
            }
            sink.flush();
            if (reporter != null) {
                reporter.onProgress(done, contentLength);
            }
        }

        @Override
        public void close() {
            try {
                if (protocol != null) {
                    protocol.close(); // sends close_notify
                }
            } catch (IOException ignored) {
                // the connection is going away regardless
            }
            try {
                if (socket != null) {
                    socket.close();
                }
            } catch (IOException ignored) {
                // same
            }
        }

        /** Records what the handshake produced, for the connection diagnostics. */
        private void record(String host, BcTlsClient client) {
            try {
                X509Certificate leaf = client.chain.length > 0 ? client.chain[0] : null;
                String subject = leaf == null ? "" : String.valueOf(leaf.getSubjectDN());
                String issuer = leaf == null ? "" : String.valueOf(leaf.getIssuerDN());
                String notBefore = leaf == null ? "" : String.valueOf(leaf.getNotBefore());
                String notAfter = leaf == null ? "" : String.valueOf(leaf.getNotAfter());
                String version = client.serverVersion == null ? "?"
                        : client.serverVersion.toString();
                SslCompat.record(new SslCompat.TlsInfo(version,
                        BcTlsClient.suiteName(client.selectedSuite), host, client.verified,
                        client.verifyError, subject, issuer, notBefore, notAfter));
            } catch (Throwable ignored) {
                // diagnostics must never break a request
            }
        }
    }
}
