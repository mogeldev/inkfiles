package com.dsh.inkfiles.dav;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * TLS plumbing for old devices.
 *
 * <p>Three problems are handled here, all of which matter on Android 4.4:</p>
 *
 * <ul>
 *   <li>KitKat's JSSE enables either TLS 1.2 <em>or</em> TLS 1.0 on a socket, never both, and
 *       the platform default omits TLS 1.2 entirely. So every protocol the device supports is
 *       enabled as a set and the server picks ({@link Mode#MODERN} / {@link Mode#LEGACY}).</li>
 *   <li><b>SNI.</b> A reverse proxy in front of several names (Caddy, nginx) picks its
 *       certificate from the ClientHello's {@code server_name} extension. The old platform
 *       stack does not reliably send one, and a missing SNI makes such a proxy answer with a
 *       handshake failure or the wrong certificate. The hostname is therefore set explicitly
 *       as an SNI server name whenever the device can express one.</li>
 *   <li><b>Visibility.</b> Nothing about the negotiated connection was observable before, so a
 *       phone-side failure was a black box. {@link TlsInfo} now records the protocol, cipher,
 *       peer certificate and verification result of every connection the app makes, and the
 *       connection test shows them.</li>
 * </ul>
 */
public final class SslCompat {

    /**
     * Which protocol versions to offer.
     *
     * <p>{@link #TLS12} exists because of a specific old-platform behaviour. When the socket
     * may negotiate freely, KitKat's JSSE goes through the {@code SSLv23} shim, and a server
     * response whose record version does not match an enabled protocol is reported as the
     * misleading {@code SSL23_GET_SERVER_HELLO:unsupported protocol} - the server's real alert
     * (handshake_failure, internal_error, protocol_version, ...) is lost, which makes the
     * failure impossible to act on. Pinning the version makes JSSE use the TLS 1.2 method
     * directly, so the alert survives to the user, and the ClientHello carries a 0x0303
     * record version instead of the 0x0301 that the compatibility path writes.</p>
     */
    public enum Mode {
        /** TLS 1.2 only, pinned. What every current server speaks. */
        TLS12,
        /** TLS 1.0, 1.1 and 1.2 offered together; the server picks. */
        MODERN,
        /** TLS 1.0 era: adds TLS 1.1/1.0 and SSL 3.0, and every suite the device has. */
        LEGACY
    }

    private static final MultiVersionFactory[] FACTORIES =
            new MultiVersionFactory[Mode.values().length];
    private static volatile MultiVersionFactory insecureFactory;
    private static volatile boolean insecureInstalled;
    /** Details of the most recent connection, for the connection-test report. */
    private static volatile TlsInfo lastInfo;
    /** What the most recent socket was actually told to offer. */
    private static volatile String lastOffered;
    /** Every handshake failure since the last {@link #clearAttempts()}, oldest first. */
    private static final List<String> ATTEMPTS =
            java.util.Collections.synchronizedList(new ArrayList<String>());
    private static volatile String[] cachedPlatformProtocols;
    /**
     * Which {@code createSocket} overloads the platform's HTTP stack actually calls. Only the
     * ones that carry a peer name let the platform send SNI, so this says whether the app can
     * rely on it - and it is the difference between two very different diagnoses.
     */
    private static final List<String> SOCKET_PATHS =
            java.util.Collections.synchronizedList(new ArrayList<String>());

    /** Records one socket-creation path; called by the factory's overrides. */
    static void recordPath(String path) {
        synchronized (SOCKET_PATHS) {
            if (!SOCKET_PATHS.contains(path)) {
                SOCKET_PATHS.add(path);
            }
        }
    }

    /** Forgets the recorded paths; called when the user starts a fresh connection test. */
    public static void clearSocketPaths() {
        SOCKET_PATHS.clear();
    }

    /** The socket-creation paths seen since the last reset, one per call. */
    public static String getSocketPaths() {
        StringBuilder sb = new StringBuilder();
        synchronized (SOCKET_PATHS) {
            for (String path : SOCKET_PATHS) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(path);
            }
        }
        return sb.length() == 0 ? "none recorded" : sb.toString();
    }

    /**
     * Describes the ClientHello this device builds with the app's own settings. The capture
     * happens on loopback, so no server is involved and the real connection is never touched.
     * This is what says whether the device's TLS library produces a hello a current server can
     * parse, and whether it carries the name the proxy needs.
     */
    public static String describeOwnClientHello(String host, int port, Mode mode) {
        return "ClientHello this device builds (captured on loopback):\n  "
                + TlsProbe.captureClientHello(forHost(host, port, false, mode), host, port, true,
                        3000);
    }

    private SslCompat() {
    }

    /** What the last connection actually negotiated. */
    public static final class TlsInfo {
        public final String protocol;
        public final String cipher;
        public final String host;
        public final boolean verified;
        public final String verifyError;
        public final String peerSubject;
        public final String peerIssuer;
        public final String notBefore;
        public final String notAfter;

        TlsInfo(String protocol, String cipher, String host, boolean verified, String verifyError,
                String peerSubject, String peerIssuer, String notBefore, String notAfter) {
            this.protocol = protocol == null ? "?" : protocol;
            this.cipher = cipher == null ? "?" : cipher;
            this.host = host == null ? "?" : host;
            this.verified = verified;
            this.verifyError = verifyError;
            this.peerSubject = peerSubject == null ? "" : peerSubject;
            this.peerIssuer = peerIssuer == null ? "" : peerIssuer;
            this.notBefore = notBefore == null ? "" : notBefore;
            this.notAfter = notAfter == null ? "" : notAfter;
        }

        /** One-line form for the connection test dialog. */
        public String summary() {
            return protocol + ", " + cipher
                    + (peerIssuer.isEmpty() ? "" : ", cert by " + peerIssuer)
                    + (verified ? "" : ", NOT VERIFIED" + (verifyError == null ? "" : " (" + verifyError + ")"));
        }

        public String describeCert() {
            if (peerSubject.isEmpty()) {
                return "no certificate seen";
            }
            return peerSubject + (peerIssuer.isEmpty() ? "" : " issued by " + peerIssuer)
                    + (notAfter.isEmpty() ? "" : ", valid until " + notAfter);
        }

        @Override
        public String toString() {
            return summary() + " [" + host + "]" + (peerSubject.isEmpty() ? "" : " " + describeCert());
        }
    }

    public static TlsInfo getLastInfo() {
        return lastInfo;
    }

    public static void clearLastInfo() {
        lastInfo = null;
    }

    /**
     * Records what a connection negotiated when the transport established TLS itself, as
     * {@link BcTlsTransport} does, rather than through an {@code HttpsURLConnection}.
     */
    public static void record(TlsInfo info) {
        lastInfo = info;
    }

    /** Forgets the recorded attempts; called when the user starts a fresh connection test. */
    public static void clearAttempts() {
        ATTEMPTS.clear();
        lastOffered = null;
    }

    /** What the most recent socket was told to offer, e.g. "TLSv1.2, 9 suites". */
    public static String getLastOffered() {
        return lastOffered;
    }

    /**
     * Records one failed handshake together with the settings that were in force, so the
     * dialog can show the whole sequence instead of one opaque message. Without this the app
     * can only say "the handshake failed", which is what made the phone a black box.
     */
    public static void noteHandshakeFailure(Mode mode, Throwable error) {
        String message = error == null || error.getMessage() == null
                ? String.valueOf(error) : error.getMessage();
        String line = label(mode) + " [" + (lastOffered == null ? "?" : lastOffered) + "] "
                + message;
        synchronized (ATTEMPTS) {
            if (!ATTEMPTS.isEmpty() && line.equals(ATTEMPTS.get(ATTEMPTS.size() - 1))) {
                return; // the same failure twice in a row adds nothing
            }
            ATTEMPTS.add(line);
        }
    }

    /** Every recorded attempt, one per line, oldest first. Empty when nothing failed. */
    public static String describeAttempts() {
        StringBuilder sb = new StringBuilder();
        synchronized (ATTEMPTS) {
            for (String attempt : ATTEMPTS) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(attempt);
            }
        }
        return sb.toString();
    }

    static String label(Mode mode) {
        switch (mode) {
            case TLS12:
                return "TLS 1.2 only";
            case LEGACY:
                return "legacy TLS";
            default:
                return "TLS 1.0-1.2";
        }
    }

    /**
     * What this device can offer at all. Printed in the failure dialog because it decides
     * whether the obstacle is the server, the network, or the phone's own TLS library.
     */
    public static String capabilities() {
        StringBuilder sb = new StringBuilder(join(platformProtocols()));
        String[] suites = null;
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, null, new SecureRandom());
            SSLSocket probe = (SSLSocket) context.getSocketFactory().createSocket();
            suites = probe.getSupportedCipherSuites();
            try {
                probe.close();
            } catch (IOException ignored) {
                // nothing to release
            }
        } catch (Throwable ignored) {
            // leave the count unknown
        }
        sb.append(", ").append(suites == null ? "?" : String.valueOf(suites.length))
                .append(" suites, SNI name settable by this app: ").append(hasSniClass() ? "yes" : "no");
        return sb.toString();
    }

    /**
     * Every protocol the platform's TLS library supports, independent of the context it came
     * from: on Android the context's own answer can be narrower than the library's, and using
     * the narrow answer is what silently turns "TLS 1.2 only" into "TLS 1.0 only".
     */
    static String[] platformProtocols() {
        String[] cached = cachedPlatformProtocols;
        if (cached != null) {
            return cached;
        }
        String[] found = null;
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, null, new SecureRandom());
            SSLSocket probe = (SSLSocket) context.getSocketFactory().createSocket();
            found = probe.getSupportedProtocols();
            try {
                probe.close();
            } catch (IOException ignored) {
                // nothing to release
            }
        } catch (Throwable ignored) {
            // fall through to the conservative default
        }
        if (found == null || found.length == 0) {
            found = new String[]{"TLSv1.2", "TLSv1.1", "TLSv1"};
        }
        cachedPlatformProtocols = found;
        return found;
    }

    /** True when this device can express an SNI name through {@code SSLParameters}. */
    static boolean hasSniClass() {
        try {
            Class.forName("javax.net.ssl.SNIHostName");
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static String join(String[] values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; values != null && i < values.length; i++) {
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(values[i]);
        }
        return sb.length() == 0 ? "?" : sb.toString();
    }

    /**
     * Suites worth putting at the front of the ClientHello. These are what a modern reverse
     * proxy accepts, so naming them first means the handshake succeeds even if something in
     * the path honours client order rather than the server's own preference.
     */
    private static final String[] PREFERRED_SUITES = {
            "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256",
            "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384",
            "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256",
            "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384",
            "TLS_DHE_RSA_WITH_AES_128_GCM_SHA256",
            "TLS_DHE_RSA_WITH_AES_256_GCM_SHA384",
            "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256",
            "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305",
            "TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256",
            "TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA",
            "TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA",
            "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA",
            "TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA",
    };

    /** Reorders the platform's list so {@link #PREFERRED_SUITES} come first. */
    static String[] orderSuites(String[] suites) {
        List<String> ordered = new ArrayList<>(suites.length);
        for (String preferred : PREFERRED_SUITES) {
            for (String candidate : suites) {
                if (preferred.equalsIgnoreCase(candidate) && !ordered.contains(candidate)) {
                    ordered.add(candidate);
                    break;
                }
            }
        }
        for (String candidate : suites) {
            if (!ordered.contains(candidate)) {
                ordered.add(candidate);
            }
        }
        return ordered.toArray(new String[0]);
    }

    /**
     * Drops suites that are not merely weak but offer no protection at all, so a downgrade
     * cannot be negotiated. Only for the modes where the server is assumed to be current; the
     * legacy mode keeps everything, because reaching an old server is the entire point of it.
     */
    static String[] filterSuites(String[] suites, boolean keepEverything) {
        if (keepEverything) {
            return suites;
        }
        List<String> kept = new ArrayList<>(suites.length);
        for (String suite : suites) {
            if (!isUnprotected(suite)) {
                kept.add(suite);
            }
        }
        return kept.toArray(new String[0]);
    }

    private static boolean isUnprotected(String suite) {
        return suite.contains("_NULL_")
                || suite.contains("_ANON_")
                || suite.contains("_EXPORT_")
                || suite.contains("_RC4_")
                || suite.contains("_RC2_")
                || suite.contains("_3DES_")
                || suite.contains("_DES40_")
                || suite.contains("_DES_CBC_");
    }

    /** Applies TLS settings to one connection, including the SNI server name. */
    public static void apply(HttpsURLConnection connection, boolean allowSelfSigned) {
        apply(connection, allowSelfSigned, Mode.TLS12);
    }

    public static void apply(HttpsURLConnection connection, boolean allowSelfSigned, Mode mode) {
        if (allowSelfSigned) {
            MultiVersionFactory factory = insecureFactory();
            if (factory != null) {
                connection.setSSLSocketFactory(factory);
                connection.setHostnameVerifier(TRUST_ALL_HOSTS);
            }
            return;
        }
        MultiVersionFactory factory = factory(mode);
        if (factory != null) {
            connection.setSSLSocketFactory(factory);
        }
    }

    /**
     * Records what a live connection negotiated. Called by the transport once the response
     * headers have arrived, at which point the TLS session is definitely established.
     *
     * @param connection an established HTTPS connection
     */
    public static TlsInfo capture(HttpsURLConnection connection, String host, boolean trusted) {
        if (connection == null) {
            return null;
        }
        String protocol = null;
        String cipher = null;
        // HttpsURLConnection exposes the negotiated suite and the peer chain, but not the
        // protocol version, so that one is read from the session when the platform hands one
        // over. Every call is guarded: none of this may break a real request.
        try {
            cipher = connection.getCipherSuite();
        } catch (Throwable ignored) {
            // connection never completed a handshake
        }
        SSLSession session = null;
        try {
            Object candidate = connection.getContent();
            if (candidate instanceof SSLSession) {
                session = (SSLSession) candidate;
            }
        } catch (Throwable ignored) {
            // not an SSL session, or the body could not be opened
        }
        if (session != null) {
            try {
                protocol = session.getProtocol();
            } catch (Throwable ignored) {
                // invalidated session
            }
            if (cipher == null) {
                try {
                    cipher = session.getCipherSuite();
                } catch (Throwable ignored) {
                    // same
                }
            }
        }
        if (cipher == null && protocol == null) {
            return null; // plain HTTP, or no handshake happened
        }
        String subject = "";
        String issuer = "";
        String notBefore = "";
        String notAfter = "";
        String verifyError = null;
        boolean verified = trusted;
        try {
            java.security.cert.Certificate[] chain = connection.getServerCertificates();
            if (chain != null && chain.length > 0 && chain[0] instanceof X509Certificate) {
                X509Certificate leaf = (X509Certificate) chain[0];
                subject = leaf.getSubjectDN() == null ? "" : String.valueOf(leaf.getSubjectDN());
                issuer = leaf.getIssuerDN() == null ? "" : String.valueOf(leaf.getIssuerDN());
                notBefore = String.valueOf(leaf.getNotBefore());
                notAfter = String.valueOf(leaf.getNotAfter());
                try {
                    leaf.checkValidity();
                } catch (Exception e) {
                    verified = false;
                    verifyError = "certificate date: " + e.getMessage();
                }
            }
        } catch (Throwable ignored) {
            // no peer chain available (self-signed mode, or the handshake failed)
        }
        TlsInfo info = new TlsInfo(protocol, cipher, host, verified, verifyError,
                subject, issuer, notBefore, notAfter);
        lastInfo = info;
        return info;
    }

    /** True when the failure looks like a TLS negotiation problem rather than a wrong host. */
    public static boolean looksLikeTlsFailure(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 8; depth++) {
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(java.util.Locale.US);
                if (lower.contains("ssl") || lower.contains("tls")
                        || lower.contains("handshake") || lower.contains("unsupported protocol")
                        || lower.contains("protocol version") || lower.contains("cipher")
                        || lower.contains("server_name")) {
                    return true;
                }
            }
            if (current instanceof javax.net.ssl.SSLException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * Installs a global socket factory so API 19 phones can talk TLS 1.2 without every call
     * site having to opt in.
     */
    public static void installGlobalTlsFallback() {
        MultiVersionFactory factory = factory(Mode.TLS12);
        if (factory != null) {
            try {
                HttpsURLConnection.setDefaultSSLSocketFactory(factory);
            } catch (Throwable ignored) {
                // Some ROMs refuse; per-connection setup still applies.
            }
        }
    }

    private static MultiVersionFactory factory(Mode mode) {
        int index = mode.ordinal();
        MultiVersionFactory local = FACTORIES[index];
        if (local != null) {
            return local;
        }
        synchronized (SslCompat.class) {
            if (FACTORIES[index] == null) {
                FACTORIES[index] = new MultiVersionFactory(mode, false);
            }
            return FACTORIES[index];
        }
    }

    private static MultiVersionFactory insecureFactory() {
        MultiVersionFactory local = insecureFactory;
        if (local != null) {
            return local;
        }
        synchronized (SslCompat.class) {
            if (insecureFactory == null) {
                insecureFactory = new MultiVersionFactory(Mode.LEGACY, true);
            }
            return insecureFactory;
        }
    }

    /** Tells the platform to accept hostname mismatches; used with the trust-all manager. */
    public static void trustAllHostnames() {
        if (insecureInstalled) {
            return;
        }
        insecureInstalled = true;
        try {
            HttpsURLConnection.setDefaultHostnameVerifier(TRUST_ALL_HOSTS);
        } catch (Throwable ignored) {
            // best effort only
        }
    }

    /**
     * Socket factory that enables the protocol versions and cipher suites the chosen mode
     * wants, strongest suites first, and that sets the SNI server name.
     */
    private static final class MultiVersionFactory extends SSLSocketFactory {

        private final SSLSocketFactory delegate;
        private final Mode mode;
        /** Hostname for the SNI extension, set per connection through {@link #forHost}. */
        private String sniHost;
        /** Port that goes with {@link #sniHost}, or 0 when it is not known. */
        private int sniPort;

        MultiVersionFactory(Mode mode, boolean allowSelfSigned) {
            this.mode = mode;
            this.delegate = buildContext(allowSelfSigned, mode).getSocketFactory();
        }

        /** Returns a factory bound to one host, so the SNI name can be set per connection. */
        MultiVersionFactory forHost(String host, int port) {
            MultiVersionFactory copy = new MultiVersionFactory(this.mode, false, this.delegate);
            copy.sniHost = host;
            copy.sniPort = port;
            return copy;
        }

        private MultiVersionFactory(Mode mode, boolean unused, SSLSocketFactory delegate) {
            this.mode = mode;
            this.delegate = delegate;
        }

        private static SSLContext buildContext(boolean allowSelfSigned, Mode mode) {
            TrustManager[] trustManagers = allowSelfSigned
                    ? new TrustManager[]{TRUST_ALL_CERTS} : null;
            // A context named after a version can refuse to enable another one, so the version
            // named first is the one this mode actually wants, and "TLS" is the permissive
            // fallback. Which protocols ended up enabled is checked afterwards in tune().
            String[] preferred = mode == Mode.TLS12
                    ? new String[]{"TLSv1.2", "TLS", "Default", "TLSv1"}
                    : new String[]{"TLS", "TLSv1.2", "Default", "TLSv1"};
            for (String protocol : preferred) {
                try {
                    SSLContext context = SSLContext.getInstance(protocol);
                    context.init(null, trustManagers, new SecureRandom());
                    return context;
                } catch (NoSuchAlgorithmException e) {
                    // try the next protocol name
                } catch (KeyManagementException e) {
                    // try the next protocol name
                }
            }
            try {
                SSLContext context = SSLContext.getInstance("Default");
                context.init(null, trustManagers, new SecureRandom());
                return context;
            } catch (Exception e) {
                throw new IllegalStateException("No usable TLS context on this device", e);
            }
        }

        private SSLSocket tune(SSLSocket socket) {
            String[] protocols = selectProtocols(socket);
            int suites = selectCipherSuites(socket);
            applySni(socket);
            lastOffered = join(protocols) + ", " + suites + " suites";
            return socket;
        }

        /**
         * Enables the protocol versions this mode wants, then verifies that the pin took
         * effect. On Android the context a socket came from can silently refuse to enable a
         * version it was not created for, and a pinned attempt that quietly degrades to TLS 1.0
         * would look exactly like a server that does not speak TLS 1.2.
         */
        private String[] selectProtocols(SSLSocket socket) {
            String[] wanted;
            switch (mode) {
                case TLS12:
                    wanted = new String[]{"TLSv1.2"};
                    break;
                case LEGACY:
                    wanted = new String[]{"TLSv1.2", "TLSv1.1", "TLSv1", "SSLv3"};
                    break;
                default:
                    wanted = new String[]{"TLSv1.2", "TLSv1.1", "TLSv1"};
                    break;
            }
            List<String> available = intersect(wanted, socket.getSupportedProtocols());
            if (available.isEmpty()) {
                // Some ROMs report only the protocols of the context the socket came from.
                // The platform list is the wider truth.
                available = intersect(wanted, platformProtocols());
            }
            if (!available.isEmpty()) {
                try {
                    socket.setEnabledProtocols(available.toArray(new String[0]));
                } catch (Throwable ignored) {
                    // keep whatever the platform enabled
                }
            }
            String[] enabled = socket.getEnabledProtocols();
            if (mode == Mode.TLS12 && !contains(enabled, "TLSv1.2")) {
                // The pin was refused, so offer every version instead: that is still far more
                // likely to reach a server than offering none of the ones it speaks.
                List<String> wider = intersect(new String[]{"TLSv1.2", "TLSv1.1", "TLSv1"},
                        platformProtocols());
                if (!wider.isEmpty()) {
                    try {
                        socket.setEnabledProtocols(wider.toArray(new String[0]));
                        enabled = socket.getEnabledProtocols();
                    } catch (Throwable ignored) {
                        // the platform's own choice stands
                    }
                }
            }
            if (enabled != null && enabled.length > 0) {
                return enabled;
            }
            return available.toArray(new String[0]);
        }

        /**
         * Enables the cipher suites worth offering, strongest first, and reports how many. The
         * ordering matters because a server - or anything between the phone and it - may pick
         * the first suite it recognises, and the suites a modern reverse proxy accepts are the
         * AEAD ECDSA ones, not whatever the platform happens to list first.
         */
        private int selectCipherSuites(SSLSocket socket) {
            String[] supported = socket.getSupportedCipherSuites();
            if (supported == null || supported.length == 0) {
                return 0;
            }
            String[] wanted = orderSuites(filterSuites(supported, mode == Mode.LEGACY));
            if (wanted.length == 0) {
                wanted = supported;
            }
            try {
                socket.setEnabledCipherSuites(wanted);
            } catch (Throwable ignored) {
                // some ROMs refuse to hand out the full list
            }
            String[] enabled = socket.getEnabledCipherSuites();
            return enabled == null ? 0 : enabled.length;
        }

        /** Sends the hostname in the ClientHello so name-based proxies pick the right cert. */
        private void applySni(SSLSocket socket) {
            if (sniHost == null || sniHost.isEmpty() || isIpLiteral(sniHost)) {
                return;
            }
            SniCompat.apply(socket, sniHost);
        }

        private static boolean isIpLiteral(String host) {
            for (int i = 0; i < host.length(); i++) {
                char c = host.charAt(i);
                if (!(Character.isDigit(c) || c == '.' || c == ':' || c == '[' || c == ']')) {
                    return false;
                }
            }
            return true;
        }

        private static boolean contains(String[] values, String wanted) {
            for (int i = 0; values != null && i < values.length; i++) {
                if (wanted.equalsIgnoreCase(values[i])) {
                    return true;
                }
            }
            return false;
        }

        private static List<String> intersect(String[] wanted, String[] supported) {
            List<String> available = new ArrayList<>();
            if (supported == null) {
                return available;
            }
            for (String candidate : wanted) {
                for (String actual : supported) {
                    if (candidate.equalsIgnoreCase(actual)) {
                        available.add(actual);
                        break;
                    }
                }
            }
            return available;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket() throws IOException {
            recordPath("bare socket");
            // An HTTP stack may create the socket this way and connect it afterwards. A socket
            // with no peer name makes the platform send no SNI, and a name-based proxy then has
            // no certificate to choose - which looks exactly like a server that refuses us. The
            // name is therefore bound here, layered over a socket that is still unconnected, so
            // the caller can connect it as usual and the hello carries the name.
            if (sniHost != null && !sniHost.isEmpty() && sniPort > 0) {
                try {
                    return tune((SSLSocket) delegate.createSocket(new Socket(), sniHost, sniPort,
                            true));
                } catch (Throwable ignored) {
                    // fall through to the platform's own behaviour
                }
            }
            return tune((SSLSocket) delegate.createSocket());
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            recordPath("layered over a connected socket, with the host name");
            return tune((SSLSocket) delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            recordPath("host and port");
            return tune((SSLSocket) delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
                throws IOException {
            recordPath("host and port, bound locally");
            return tune((SSLSocket) delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            recordPath("address and port, so NO NAME for SNI");
            // This overload connects, so it cannot be given a different address: the name is
            // used instead of the address, which resolves to the same host and gives SNI.
            if (sniHost != null && !sniHost.isEmpty() && sniPort > 0) {
                try {
                    return tune((SSLSocket) delegate.createSocket(sniHost, port));
                } catch (Throwable ignored) {
                    // fall through to the platform's own behaviour
                }
            }
            return tune((SSLSocket) delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress,
                                   int localPort) throws IOException {
            recordPath("address and port bound locally, so NO NAME for SNI");
            if (sniHost != null && !sniHost.isEmpty() && sniPort > 0) {
                try {
                    return tune((SSLSocket) delegate.createSocket(sniHost, port, localAddress,
                            localPort));
                } catch (Throwable ignored) {
                    // fall through to the platform's own behaviour
                }
            }
            return tune((SSLSocket) delegate.createSocket(address, port, localAddress, localPort));
        }

        /** Retained so a wrapped engine still gets the same parameters. */
        @SuppressWarnings("unused")
        private SSLEngine engine(SSLEngine engine) {
            return engine;
        }
    }

    /**
     * Builds a socket factory for one host, so the SNI extension can name it. Falls back to
     * the shared factory when the host is unknown.
     */
    public static SSLSocketFactory forHost(String host, boolean allowSelfSigned, Mode mode) {
        return forHost(host, 0, allowSelfSigned, mode);
    }

    /**
     * As above, but with the port, so a socket the caller creates without arguments can still
     * be bound to the peer name and carry SNI.
     */
    public static SSLSocketFactory forHost(String host, int port, boolean allowSelfSigned,
                                          Mode mode) {
        MultiVersionFactory base = allowSelfSigned ? insecureFactory() : factory(mode);
        return base == null ? null : base.forHost(host, port);
    }

    /**
     * The SNI call site for platforms that have the API, kept in its own class deliberately.
     *
     * <p>{@code SNIHostName} and {@code SSLParameters.setServerNames} do not exist before
     * API 24, and a method that <em>references</em> a missing class can fail verification when
     * the class is loaded - a failure that a {@code try/catch} inside that same method cannot
     * catch. Keeping the reference in a class that is only ever reached when
     * {@link #hasSniClass()} is true means the API 19 path never loads it.</p>
     */
    private static final class SniSetter {
        static boolean tryApply(SSLSocket socket, String host) {
            SSLParameters parameters = socket.getSSLParameters();
            List<SNIServerName> names = new ArrayList<>();
            names.add(new SNIHostName(host));
            parameters.setServerNames(names);
            // Hostname checking stays with the platform verifier, which the transport reports.
            parameters.setEndpointIdentificationAlgorithm(null);
            socket.setSSLParameters(parameters);
            return true;
        }
    }

    /**
     * Puts the host name in the ClientHello on devices whose TLS library does not do it by
     * itself, and works out which mechanism actually succeeds.
     *
     * <p>This exists because of a measured fact: on the target ROM, being handed the peer name
     * is not enough - the hello goes out with no {@code server_name} extension at all, which a
     * name-based reverse proxy answers with a fatal alert. Three mechanisms are tried, in the
     * order most likely to work: the platform API (API 24+), the socket's own hostname field
     * (which the platform's handshake reads when it builds the extension), and finally the
     * platform's native SNI setter called directly with the socket's handle. Which one works is
     * decided by capturing the hello, because the only trustworthy answer is the bytes that
     * actually go on the wire.</p>
     */
    private static final class SniCompat {

        /** Null until a strategy has been resolved; see {@link #discover}. */
        private static volatile String strategy;

        private static final String PARAMETERS = "platform SSLParameters API";
        private static final String FIELD = "socket hostname field";
        private static final String NATIVE = "native SNI setter";

        private static final String[] NATIVE_CRYPTO = {
                "org.apache.harmony.xnet.provider.jsse.NativeCrypto", // Android 4.4
                "com.android.org.conscrypt.NativeCrypto",             // Android 5+
                "org.conscrypt.NativeCrypto",
        };

        static void apply(SSLSocket socket, String host) {
            String chosen = strategy;
            if (chosen != null) {
                applyOne(socket, host, chosen);
                return;
            }
            // Not resolved yet: try them all. Setting the same name twice is harmless.
            for (String candidate : new String[]{PARAMETERS, FIELD, NATIVE}) {
                applyOne(socket, host, candidate);
            }
        }

        static boolean applyOne(SSLSocket socket, String host, String candidate) {
            try {
                if (PARAMETERS.equals(candidate)) {
                    return hasSniClass() && SniSetter.tryApply(socket, host);
                }
                if (FIELD.equals(candidate)) {
                    return setHostnameField(socket, host);
                }
                if (NATIVE.equals(candidate)) {
                    return setSniNatively(socket, host);
                }
            } catch (Throwable ignored) {
                // this mechanism is not usable here
            }
            return false;
        }

        /**
         * Tries each mechanism and returns the one whose ClientHello actually carries the name,
         * remembering it for later connections.
         */
        static String discover(String host, int port, Mode mode) {
            String known = strategy;
            if (known != null) {
                return known + " (already determined)";
            }
            if (hasSniClass()) {
                strategy = PARAMETERS;
                return PARAMETERS + " is available";
            }
            for (String candidate : new String[]{FIELD, NATIVE}) {
                strategy = candidate;
                String hello = TlsProbe.captureClientHello(forHost(host, port, false, mode), host,
                        port, true, 2500);
                if (hello.contains("SNI \"")) {
                    return candidate + " - confirmed by capture";
                }
            }
            strategy = null; // nothing verified; connections keep trying every mechanism
            return "none of the mechanisms this app can reach produced an SNI name";
        }

        /** Sets the peer name the platform keeps, which its own SNI code reads. */
        private static boolean setHostnameField(SSLSocket socket, String host) {
            for (Class<?> type = socket.getClass(); type != null; type = type.getSuperclass()) {
                try {
                    java.lang.reflect.Field field = type.getDeclaredField("hostname");
                    field.setAccessible(true);
                    field.set(socket, host);
                    return true;
                } catch (NoSuchFieldException e) {
                    // keep walking up the hierarchy
                } catch (Throwable e) {
                    return false;
                }
            }
            return false;
        }

        /** Calls the platform's own SNI setter with the socket's native handle. */
        private static boolean setSniNatively(SSLSocket socket, String host) {
            Long pointer = null;
            for (Class<?> type = socket.getClass(); type != null && pointer == null;
                 type = type.getSuperclass()) {
                try {
                    java.lang.reflect.Field field = type.getDeclaredField("sslNativePointer");
                    field.setAccessible(true);
                    pointer = Long.valueOf(field.getLong(socket));
                } catch (NoSuchFieldException e) {
                    // keep walking up the hierarchy
                } catch (Throwable e) {
                    return false;
                }
            }
            if (pointer == null || pointer.longValue() == 0L) {
                return false;
            }
            for (String className : NATIVE_CRYPTO) {
                try {
                    Class<?> crypto = Class.forName(className);
                    java.lang.reflect.Method method = crypto
                            .getMethod("SSL_set_tlsext_host_name", long.class, String.class);
                    method.invoke(null, pointer, host);
                    return true;
                } catch (Throwable ignored) {
                    // try the next class name
                }
            }
            return false;
        }
    }

    /**
     * Works out how to get the host name into the ClientHello on this device, verified by
     * capturing the hello. Called from the connection test's failure path, so the next attempt
     * uses the mechanism that is known to work.
     */
    public static String discoverSniStrategy(String host, int port, Mode mode) {
        try {
            return SniCompat.discover(host, port, mode);
        } catch (Throwable e) {
            return "could not be determined: " + e;
        }
    }

    private static final TrustManager TRUST_ALL_CERTS = new X509TrustManager() {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    };

    private static final HostnameVerifier TRUST_ALL_HOSTS = new HostnameVerifier() {
        @Override
        public boolean verify(String hostname, SSLSession session) {
            return true;
        }
    };
}
