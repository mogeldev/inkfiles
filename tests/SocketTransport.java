import com.dsh.inkfiles.dav.DavClient;
import com.dsh.inkfiles.dav.Transport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A minimal HTTP/1.1 client used by the JVM test harness.
 *
 * <p>The desktop {@code HttpURLConnection} refuses non-standard methods such as PROPFIND
 * and MKCOL, so the tests speak HTTP over a socket instead. The code under test is the
 * real {@link DavClient}; only the transport differs from the phone build.</p>
 */
final class SocketTransport implements Transport {

    private final String host;
    private final int port;
    private final boolean legacyTls;

    SocketTransport(String baseUrl) throws IOException {
        this(baseUrl, false);
    }

    SocketTransport(String baseUrl, boolean legacyTls) throws IOException {
        java.net.URL url = new java.net.URL(baseUrl);
        this.host = url.getHost();
        this.port = url.getPort() > 0 ? url.getPort() : 80;
        this.legacyTls = legacyTls;
    }

    @Override
    public boolean isLegacyTls() {
        return legacyTls;
    }

    @Override
    public Call open(String method, String url) throws IOException {
        return new SocketCall(method, url);
    }

    private final class SocketCall implements Call {

        private final String method;
        private final String url;
        private final Map<String, String> headers = new LinkedHashMap<>();
        private long length = -1L;
        private boolean sendBody;
        private int connectTimeout = 5000;
        private int readTimeout = 10000;
        private byte[] requestBody = new byte[0];

        // response state
        private Socket socket;
        private InputStream in;
        private int status = -1;
        private String statusMessage = "";
        private final Map<String, String> responseHeaders = new LinkedHashMap<>();
        private boolean chunked;
        private long contentLength = -1;
        private boolean eof;

        SocketCall(String method, String url) {
            this.method = method;
            this.url = url;
        }

        @Override
        public Call header(String name, String value) {
            headers.put(name, value);
            return this;
        }

        @Override
        public Call bodyLength(long byteLength) {
            this.length = byteLength;
            this.sendBody = true;
            return this;
        }

        @Override
        public Call timeout(int connectMs, int readMs) {
            this.connectTimeout = connectMs;
            this.readTimeout = readMs;
            return this;
        }

        @Override
        public Call write(String body) throws IOException {
            return write(body.getBytes("UTF-8"), 0, body.getBytes("UTF-8").length);
        }

        @Override
        public Call write(byte[] body, int offset, int count) throws IOException {
            byte[] copy = new byte[count];
            System.arraycopy(body, offset, copy, 0, count);
            this.requestBody = copy;
            this.length = count;
            this.sendBody = true;
            return this;
        }

        @Override
        public Call progress(DavClient.Progress reporter) {
            this.progress = reporter;
            return this;
        }

        @Override
        public Call writeFrom(InputStream source, long byteLength) throws IOException {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            long done = 0;
            int lastPercent = -1;
            while ((read = source.read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
                done += read;
                if (progress != null) {
                    int percent = byteLength > 0 ? (int) (done * 100 / byteLength) : -1;
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        if (!progress.onProgress(done, byteLength)) {
                            throw new IOException("Cancelled");
                        }
                    }
                }
            }
            if (progress != null) {
                progress.onProgress(done, byteLength);
            }
            this.requestBody = buffer.toByteArray();
            this.sendBody = true;
            // Keep the declared length when the caller knew it (fixed length encoding),
            // otherwise fall back to chunked transfer encoding.
            this.length = byteLength < 0 ? -1 : byteLength;
            return this;
        }

        private DavClient.Progress progress;

        private void ensureResponse() throws IOException {
            if (status >= 0) {
                return;
            }
            java.net.URL parsed = new java.net.URL(url);
            String path = parsed.getFile();
            if (path == null || path.isEmpty()) {
                path = "/";
            }
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), connectTimeout);
            socket.setSoTimeout(readTimeout);
            OutputStream out = socket.getOutputStream();

            StringBuilder head = new StringBuilder();
            head.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            head.append("Host: ").append(host).append(':').append(port).append("\r\n");
            if (sendBody && length >= 0) {
                head.append("Content-Length: ").append(length).append("\r\n");
            } else if (sendBody) {
                head.append("Transfer-Encoding: chunked\r\n");
            }
            for (Map.Entry<String, String> header : headers.entrySet()) {
                head.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
            }
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes("ISO-8859-1"));

            if (sendBody && length < 0) {
                out.write((Integer.toHexString(requestBody.length) + "\r\n").getBytes("ISO-8859-1"));
                out.write(requestBody);
                out.write("\r\n0\r\n\r\n".getBytes("ISO-8859-1"));
            } else if (sendBody && requestBody.length > 0) {
                out.write(requestBody);
            }
            out.flush();

            in = socket.getInputStream();
            String statusLine = readLine();
            // Skip 1xx informational responses such as "100 Continue" that a server sends
            // when a request carries "Expect: 100-Continue".
            while (statusLine != null && statusLine.startsWith("HTTP/1.1 1")) {
                String interim;
                while ((interim = readLine()) != null && !interim.isEmpty()) {
                    // discard interim headers
                }
                statusLine = readLine();
            }
            if (statusLine == null) {
                throw new IOException("No response from the server");
            }
            String[] parts = statusLine.split(" ", 3);
            status = Integer.parseInt(parts[1]);
            statusMessage = parts.length > 2 ? parts[2] : "";
            String line;
            while ((line = readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String name = line.substring(0, colon).trim();
                    String value = line.substring(colon + 1).trim();
                    responseHeaders.put(name.toLowerCase(java.util.Locale.US), value);
                }
            }
            chunked = "chunked".equalsIgnoreCase(responseHeaders.get("transfer-encoding"));
            String declared = responseHeaders.get("content-length");
            contentLength = declared == null ? -1 : Long.parseLong(declared);
        }

        private boolean sendsBody() {
            return "PUT".equals(method) || "PROPFIND".equals(method) || "POST".equals(method);
        }

        private String readLine() throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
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

        @Override
        public int status() throws IOException {
            ensureResponse();
            return status;
        }

        @Override
        public String statusMessage() throws IOException {
            ensureResponse();
            return statusMessage;
        }

        @Override
        public String header(String name) throws IOException {
            ensureResponse();
            return responseHeaders.get(name.toLowerCase(java.util.Locale.US));
        }

        @Override
        public String url() {
            return url;
        }

        @Override
        public long contentLength() throws IOException {
            ensureResponse();
            return contentLength;
        }

        @Override
        public String contentEncoding() throws IOException {
            ensureResponse();
            return responseHeaders.get("content-encoding");
        }

        @Override
        public byte[] readBytes(int limit) throws IOException {
            ensureResponse();
            if ("HEAD".equals(method)) {
                // A HEAD response advertises a length but carries no body.
                return new byte[0];
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = readBody(chunk)) > 0) {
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
        public void readTo(OutputStream sink, DavClient.Progress progress) throws IOException {
            ensureResponse();
            byte[] chunk = new byte[16 * 1024];
            long done = 0;
            int read;
            while ((read = readBody(chunk)) > 0) {
                sink.write(chunk, 0, read);
                done += read;
                if (progress != null && !progress.onProgress(done, contentLength)) {
                    throw new IOException("Cancelled");
                }
            }
            sink.flush();
            if (progress != null) {
                progress.onProgress(done, contentLength);
            }
        }

        /** Reads decoded body bytes, honouring chunked encoding. */
        private int readBody(byte[] buffer) throws IOException {
            if (eof) {
                return -1;
            }
            if (chunked) {
                if (chunkRemaining == 0) {
                    String sizeLine = readLine();
                    if (sizeLine == null) {
                        eof = true;
                        return -1;
                    }
                    int semicolon = sizeLine.indexOf(';');
                    if (semicolon >= 0) {
                        sizeLine = sizeLine.substring(0, semicolon);
                    }
                    int size = Integer.parseInt(sizeLine.trim(), 16);
                    if (size == 0) {
                        // consume trailers
                        String trailer;
                        while ((trailer = readLine()) != null && !trailer.isEmpty()) {
                            // discard
                        }
                        eof = true;
                        return -1;
                    }
                    chunkRemaining = size;
                }
                int toRead = (int) Math.min(buffer.length, chunkRemaining);
                int read = in.read(buffer, 0, toRead);
                if (read == -1) {
                    eof = true;
                    return -1;
                }
                chunkRemaining -= read;
                if (chunkRemaining == 0) {
                    readLine(); // trailing CRLF of the chunk
                }
                return read;
            }
            int read = in.read(buffer);
            if (read == -1) {
                eof = true;
            }
            return read;
        }

        private long chunkRemaining;

        @Override
        public void close() {
            try {
                if (socket != null) {
                    socket.close();
                }
            } catch (IOException ignored) {
                // nothing useful to do
            }
        }
    }
}
