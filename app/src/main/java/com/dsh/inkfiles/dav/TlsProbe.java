package com.dsh.inkfiles.dav;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * Asks the server the one question the TLS libraries will not answer: what are the first bytes
 * it sends back?
 *
 * <p>JSSE hides the reply behind its own error mapping. On Android 4.4 that mapping is the
 * {@code SSLv23} compatibility shim, which collapses everything it cannot classify into
 * "unsupported protocol" - so a captive portal, a blocking middlebox, a wrong host and a
 * genuine protocol mismatch all look identical from the app. This probe sends a hand-built
 * TLS 1.2 ClientHello over a plain socket, so no TLS library is involved, reads the first
 * record the server sends, and says what it actually is.</p>
 *
 * <p>Nothing here is Android-specific, which is deliberate: the same code runs on a desktop
 * JVM (tools\run-tls-plan-check.cmd) so the phone's answer can be compared with a machine that
 * is known to reach the server.</p>
 */
public final class TlsProbe {

    /** Cipher suites a modern client would offer, so a correct server answers with a hello. */
    private static final int[] SUITES = {
            0xc02b, // ECDHE-ECDSA-AES128-GCM-SHA256
            0xc02c, // ECDHE-ECDSA-AES256-GCM-SHA384
            0xc02f, // ECDHE-RSA-AES128-GCM-SHA256
            0xc030, // ECDHE-RSA-AES256-GCM-SHA384
            0xc013, // ECDHE-RSA-AES128-SHA
            0xc014, // ECDHE-RSA-AES256-SHA
            0x002f, // AES128-SHA
            0x0035, // AES256-SHA
            0x00ff, // TLS_EMPTY_RENEGOTIATION_INFO_SCSV
    };

    private static final String[] ALERT_NAMES = {
            "close_notify", "unexpected_message", null, null, null, null, null, null, null, null,
            "bad_record_mac", null, null, null, null, null, null, null, null, null,
            "bad_record_mac", null, "record_overflow", null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            "handshake_failure", null, "bad_certificate", "unsupported_certificate",
            "certificate_revoked", "certificate_expired", "certificate_unknown",
            "illegal_parameter", "unknown_ca", "access_denied", "decode_error", "decrypt_error",
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null,
            "protocol_version", "insufficient_security", null, null, null, null, null, null, null,
            "internal_error", null, null, null, null, null, "inappropriate_fallback",
    };

    private TlsProbe() {
    }

    /** What the probe found. */
    public static final class Report {
        public final String host;
        public final int port;
        public final List<String> addresses = new ArrayList<>();
        public String outcome = "no reply";
        public String note = "";
        public String hex = "";

        Report(String host, int port) {
            this.host = host;
            this.port = port;
        }

        /** Multi-line form for the diagnostics dialog. */
        public String describe() {
            StringBuilder sb = new StringBuilder("Server probe (plain socket, no TLS library): ");
            sb.append(host).append(':').append(port);
            sb.append('\n').append(addresses.isEmpty()
                    ? "the host name did not resolve" : "resolved: " + joinAddresses());
            sb.append('\n').append(outcome);
            if (note != null && note.length() > 0) {
                sb.append('\n').append(note);
            }
            if (hex.length() > 0) {
                sb.append('\n').append("first bytes: ").append(hex);
            }
            return sb.toString();
        }

        /** Joined without String.join, which does not exist before API 26. */
        private String joinAddresses() {
            StringBuilder sb = new StringBuilder();
            for (String address : addresses) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(address);
            }
            return sb.toString();
        }
    }

    /**
     * Connects to the host and reports the first record it sends back.
     *
     * @param timeoutMs used for both the connection and the wait for the reply
     */
    public static Report probe(String host, int port, int timeoutMs) {
        return probeWith(host, port, timeoutMs, clientHello(host));
    }

    /**
     * Sends exactly these bytes instead of a ClientHello of our own. That makes it possible to
     * ask the server what it does with the hello this device actually builds, which is the one
     * question an error message cannot answer.
     */
    public static Report probeWith(String host, int port, int timeoutMs, byte[] bytes) {
        Report report = new Report(host, port);
        InetAddress[] resolved;
        try {
            resolved = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            report.outcome = "cannot resolve the host name";
            report.note = "the device's DNS does not know this name";
            return report;
        }
        for (InetAddress address : resolved) {
            report.addresses.add(address.getHostAddress());
        }
        if (resolved.length > 1) {
            report.note = "(" + resolved.length + " addresses; probing the first)";
        }

        Socket socket = null;
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(resolved[0], port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            OutputStream out = socket.getOutputStream();
            out.write(bytes);
            out.flush();
            byte[] reply = readRecord(socket.getInputStream());
            classify(report, reply);
        } catch (SocketTimeoutException e) {
            report.outcome = "connected, but nothing came back within " + timeoutMs + " ms";
            report.note = "a TLS server answers the ClientHello immediately, so this is not one";
        } catch (IOException e) {
            report.outcome = "the connection itself failed: " + e.getMessage();
        } catch (Throwable e) {
            report.outcome = "the probe failed: " + e;
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // nothing to release
                }
            }
        }
        return report;
    }

    /** Reads one record, or whatever arrives first. */
    static byte[] readRecord(InputStream in) throws IOException {
        byte[] head = new byte[5];
        int got = readFully(in, head, head.length);
        if (got <= 0) {
            return new byte[0];
        }
        int declared = head[0] < 0 ? 0 : (head[0] & 0x80) != 0
                ? ((head[0] & 0x7f) << 8) | (head[1] & 0xff)   // SSLv2 two byte header
                : head.length > 4 ? ((head[3] & 0xff) << 8) | (head[4] & 0xff) : 0;
        int total = Math.min(head.length + Math.max(declared, 0), 512);
        byte[] buffer = new byte[total];
        System.arraycopy(head, 0, buffer, 0, got);
        int more = readFully(in, buffer, got, total - got);
        int length = got + Math.max(more, 0);
        byte[] result = new byte[length];
        System.arraycopy(buffer, 0, result, 0, length);
        return result;
    }

    private static int readFully(InputStream in, byte[] buffer, int length) throws IOException {
        return readFully(in, buffer, 0, length);
    }

    private static int readFully(InputStream in, byte[] buffer, int offset, int length)
            throws IOException {
        int done = 0;
        while (done < length) {
            int read = in.read(buffer, offset + done, length - done);
            if (read == -1) {
                break;
            }
            done += read;
        }
        return done;
    }

    /** Works out what the reply is and says so in plain words. */
    private static void classify(Report report, byte[] reply) {
        if (reply.length == 0) {
            report.outcome = "the server closed the connection without answering";
            return;
        }
        report.hex = hex(reply, 40);
        int first = reply[0] & 0xff;
        if (first == 0x16) { // handshake
            int version = reply.length >= 3 ? ((reply[1] & 0xff) << 8) | (reply[2] & 0xff) : 0;
            if (reply.length >= 6 && (reply[5] & 0xff) == 2) {
                int sessionId = reply.length > 43 ? (reply[43] & 0xff) : 0;
                int cipherAt = 44 + sessionId;
                int cipher = reply.length >= cipherAt + 2
                        ? ((reply[cipherAt] & 0xff) << 8) | (reply[cipherAt + 1] & 0xff) : 0;
                report.outcome = "a real TLS server: ServerHello, " + versionName(version)
                        + ", cipher 0x" + Integer.toHexString(cipher);
            } else {
                report.outcome = "a TLS handshake record, but not a ServerHello (type "
                        + (reply.length >= 6 ? String.valueOf(reply[5] & 0xff) : "?") + ") in a "
                        + versionName(version) + " record";
            }
            return;
        }
        if (first == 0x15) { // alert
            int version = reply.length >= 3 ? ((reply[1] & 0xff) << 8) | (reply[2] & 0xff) : 0;
            int level = reply.length >= 6 ? reply[5] & 0xff : -1;
            int description = reply.length >= 7 ? reply[6] & 0xff : -1;
            report.outcome = "a TLS alert " + description + " (" + alertName(description) + "), "
                    + (level == 2 ? "fatal" : level == 1 ? "warning" : "level " + level)
                    + ", in a " + versionName(version) + " record";
            report.note = "this is the server's own answer, and it is the detail JSSE replaces "
                    + "with \"unsupported protocol\"";
            return;
        }
        if ((first & 0x80) != 0) {
            report.outcome = "not TLS: an SSLv2-format record (the high bit is set)";
            report.note = "no current server sends this";
            return;
        }
        if (first == 'H' || first == 'G' || first == 'P') {
            report.outcome = "not TLS at all: this is an HTTP response";
            report.note = "the text is below - something on the network is answering instead of "
                    + "the WebDAV server:\n  " + firstLine(reply);
            return;
        }
        report.outcome = "not TLS: unrecognised reply (first byte 0x" + Integer.toHexString(first) + ")";
    }

    private static String firstLine(byte[] reply) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < reply.length && i < 120; i++) {
            int c = reply[i] & 0xff;
            if (c == '\r' || c == '\n') {
                break;
            }
            sb.append(c >= 32 && c < 127 ? (char) c : '.');
        }
        return sb.toString();
    }

    private static String alertName(int description) {
        if (description >= 0 && description < ALERT_NAMES.length && ALERT_NAMES[description] != null) {
            return ALERT_NAMES[description];
        }
        return "unknown alert";
    }

    private static String versionName(int version) {
        switch (version) {
            case 0x0300: return "SSL 3.0";
            case 0x0301: return "TLS 1.0";
            case 0x0302: return "TLS 1.1";
            case 0x0303: return "TLS 1.2";
            case 0x0304: return "TLS 1.3";
            case 0x0000: return "an unset version";
            default: return "version 0x" + Integer.toHexString(version);
        }
    }

    private static String hex(byte[] data, int limit) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < data.length && i < limit; i++) {
            sb.append(String.format("%02x", data[i] & 0xff));
        }
        if (data.length > limit) {
            sb.append("...");
        }
        return sb.toString();
    }

    /**
     * Captures the ClientHello this device's TLS stack builds for the given factory, by
     * pointing a connection at a listener on loopback and reading what arrives. The real
     * connection is untouched, no server is involved, and the answer says what the TLS library
     * actually produces - which is the one thing that cannot be inferred from an error message.
     *
     * @param passHostname true to hand the socket a peer name (the path the platform uses when
     *                     it layers TLS over an established connection), false for a socket
     *                     created with no peer name at all
     */
    static String captureClientHello(javax.net.ssl.SSLSocketFactory factory, String host, int port,
                                     boolean passHostname, int timeoutMs) {
        return describeClientHello(captureClientHelloBytes(factory, host, port, passHostname,
                timeoutMs));
    }

    /**
     * Captures the raw ClientHello bytes this device's TLS stack builds for the given factory,
     * by pointing a connection at a listener on loopback and reading what arrives. The real
     * connection is untouched and no server is involved.
     *
     * @param passHostname true to hand the socket a peer name (the path the platform uses when
     *                     it layers TLS over an established connection), false for a socket
     *                     created with no peer name at all
     * @return the bytes that were sent, or null when nothing could be captured
     */
    public static byte[] captureClientHelloBytes(javax.net.ssl.SSLSocketFactory factory, String host,
                                          int port, boolean passHostname, int timeoutMs) {
        if (factory == null) {
            return null;
        }
        java.net.ServerSocket listener = null;
        final java.util.concurrent.atomic.AtomicReference<byte[]> captured =
                new java.util.concurrent.atomic.AtomicReference<byte[]>();
        try {
            listener = new java.net.ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            final int localPort = listener.getLocalPort();
            final java.net.ServerSocket socket = listener;

            Thread accepter = new Thread(new Runnable() {
                @Override
                public void run() {
                    java.net.Socket accepted = null;
                    try {
                        socket.setSoTimeout(timeoutMs);
                        accepted = socket.accept();
                        accepted.setSoTimeout(timeoutMs);
                        captured.set(readRecord(accepted.getInputStream()));
                    } catch (Throwable ignored) {
                        // nothing arrived; the caller reports that
                    } finally {
                        if (accepted != null) {
                            try {
                                accepted.close();
                            } catch (IOException ignored) {
                                // nothing to release
                            }
                        }
                    }
                }
            });
            accepter.setDaemon(true);
            accepter.start();

            final javax.net.ssl.SSLSocketFactory used = factory;
            Thread client = new Thread(new Runnable() {
                @Override
                public void run() {
                    javax.net.ssl.SSLSocket ssl = null;
                    try {
                        java.net.Socket plain = new java.net.Socket("127.0.0.1", localPort);
                        ssl = passHostname
                                ? (javax.net.ssl.SSLSocket) used.createSocket(plain, host, port, true)
                                : (javax.net.ssl.SSLSocket) used.createSocket();
                        if (!passHostname) {
                            ssl.connect(new java.net.InetSocketAddress("127.0.0.1", localPort),
                                    timeoutMs);
                        }
                        ssl.setSoTimeout(timeoutMs);
                        // No server answers here, so this blocks until it times out. The
                        // ClientHello has been written by then, which is all we want.
                        ssl.startHandshake();
                    } catch (Throwable ignored) {
                        // expected: nothing on the other end speaks TLS
                    } finally {
                        if (ssl != null) {
                            try {
                                ssl.close();
                            } catch (IOException ignored) {
                                // nothing to release
                            }
                        }
                    }
                }
            });
            client.setDaemon(true);
            client.start();
            accepter.join(timeoutMs + 1000);
            client.join(500);
        } catch (Throwable e) {
            return null;
        } finally {
            if (listener != null) {
                try {
                    listener.close();
                } catch (IOException ignored) {
                    // nothing to release
                }
            }
        }
        return captured.get();
    }

    /** Says what a captured ClientHello is, in the terms that matter for compatibility. */
    public static String describeClientHello(byte[] hello) {
        if (hello == null || hello.length == 0) {
            return "nothing arrived, so this path cannot be inspected";
        }
        if ((hello[0] & 0x80) != 0) {
            return "SSLv2-format hello, " + hello.length + " bytes - the compatibility shape that "
                    + "no current server parses as TLS";
        }
        if ((hello[0] & 0xff) != 0x16 || hello.length < 44) {
            return "not a TLS handshake record (first byte 0x"
                    + Integer.toHexString(hello[0] & 0xff) + "), " + hello.length + " bytes";
        }
        try {
            int recordVersion = ((hello[1] & 0xff) << 8) | (hello[2] & 0xff);
            int clientVersion = ((hello[9] & 0xff) << 8) | (hello[10] & 0xff);
            int pos = 11 + 32;
            pos += 1 + (hello[pos] & 0xff); // session id
            int suiteBytes = ((hello[pos] & 0xff) << 8) | (hello[pos + 1] & 0xff);
            pos += 2 + suiteBytes;
            pos += 1 + (hello[pos] & 0xff); // compression methods

            StringBuilder extensions = new StringBuilder();
            boolean sni = false;
            String sniName = "";
            if (pos + 2 <= hello.length) {
                int total = ((hello[pos] & 0xff) << 8) | (hello[pos + 1] & 0xff);
                pos += 2;
                int end = Math.min(hello.length, pos + total);
                while (pos + 4 <= end) {
                    int type = ((hello[pos] & 0xff) << 8) | (hello[pos + 1] & 0xff);
                    int length = ((hello[pos + 2] & 0xff) << 8) | (hello[pos + 3] & 0xff);
                    int body = pos + 4;
                    if (type == 0 && length >= 5 && body + 5 <= hello.length) {
                        sni = true;
                        int nameLength = ((hello[body + 3] & 0xff) << 8) | (hello[body + 4] & 0xff);
                        int from = body + 5;
                        int to = Math.min(hello.length, from + nameLength);
                        sniName = new String(hello, from, Math.max(0, to - from), "UTF-8");
                    }
                    if (extensions.length() > 0) {
                        extensions.append(',');
                    }
                    extensions.append(type).append(extensionName(type));
                    pos = body + length;
                }
            }
            return "record " + versionName(recordVersion) + ", handshake "
                    + versionName(clientVersion) + ", " + (suiteBytes / 2) + " cipher suites, "
                    + "SNI " + (sni ? "\"" + sniName + "\"" : "ABSENT")
                    + ", extensions [" + extensions + "]"
                    + "\n  bytes: " + hex(hello, 96);
        } catch (Throwable e) {
            return "unreadable hello (" + e + "), " + hello.length + " bytes";
        }
    }

    private static String extensionName(int type) {
        switch (type) {
            case 0: return "(server_name)";
            case 10: return "(supported_groups)";
            case 11: return "(ec_point_formats)";
            case 13: return "(signature_algorithms)";
            case 16: return "(ALPN)";
            case 23: return "(extended_master_secret)";
            case 35: return "(session_ticket)";
            case 43: return "(supported_versions)";
            case 65281: return "(renegotiation_info)";
            default: return "";
        }
    }

    /**
     * A hand-built TLS 1.2 ClientHello with an SNI name, in the framing OpenSSL uses: a TLS 1.0
     * record header carrying a TLS 1.2 handshake.
     */
    static byte[] clientHello(String host) {
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(0x03);
        body.write(0x03); // client_version = TLS 1.2
        write(body, random);
        body.write(0); // empty session id
        writeShort(body, SUITES.length * 2);
        for (int suite : SUITES) {
            writeShort(body, suite);
        }
        body.write(1);
        body.write(0); // compression: null only
        byte[] extensions = extensions(host);
        writeShort(body, extensions.length);
        write(body, extensions);

        byte[] handshakeBody = body.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x16); // handshake record
        writeShort(out, 0x0301); // record version TLS 1.0, as OpenSSL writes it
        writeShort(out, handshakeBody.length + 4);
        out.write(0x01); // ClientHello
        out.write((handshakeBody.length >> 16) & 0xff);
        out.write((handshakeBody.length >> 8) & 0xff);
        out.write(handshakeBody.length & 0xff);
        write(out, handshakeBody);
        return out.toByteArray();
    }

    private static byte[] extensions(String host) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] name = utf8(host);
        ByteArrayOutputStream sni = new ByteArrayOutputStream();
        writeShort(sni, name.length + 3);
        sni.write(0); // host_name
        writeShort(sni, name.length);
        write(sni, name);
        writeExtension(out, 0x0000, sni.toByteArray()); // server_name

        ByteArrayOutputStream groups = new ByteArrayOutputStream();
        writeShort(groups, 4);
        writeShort(groups, 23); // secp256r1
        writeShort(groups, 24); // secp384r1
        writeExtension(out, 0x000a, groups.toByteArray());

        writeExtension(out, 0x000b, new byte[]{1, 0}); // ec_point_formats: uncompressed

        ByteArrayOutputStream sigAlgs = new ByteArrayOutputStream();
        writeShort(sigAlgs, 8);
        writeShort(sigAlgs, 0x0403); // ecdsa_secp256r1_sha256
        writeShort(sigAlgs, 0x0401); // rsa_pkcs1_sha256
        writeShort(sigAlgs, 0x0503); // ecdsa_secp384r1_sha384
        writeShort(sigAlgs, 0x0203); // ecdsa_sha1
        writeExtension(out, 0x000d, sigAlgs.toByteArray());

        writeExtension(out, 0xff01, new byte[]{0}); // renegotiation_info
        return out.toByteArray();
    }

    private static void writeExtension(ByteArrayOutputStream out, int type, byte[] body) {
        writeShort(out, type);
        writeShort(out, body.length);
        write(out, body);
    }

    private static byte[] utf8(String text) {
        try {
            return text.getBytes("UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return text.getBytes();
        }
    }

    private static void write(ByteArrayOutputStream out, byte[] data) {
        out.write(data, 0, data.length);
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write((value >> 8) & 0xff);
        out.write(value & 0xff);
    }
}
