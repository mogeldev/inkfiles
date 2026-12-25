package com.dsh.inkfiles.dav;

import org.bouncycastle.crypto.tls.Certificate;
import org.bouncycastle.crypto.tls.CertificateRequest;
import org.bouncycastle.crypto.tls.CipherSuite;
import org.bouncycastle.crypto.tls.DefaultTlsClient;
import org.bouncycastle.crypto.tls.ProtocolVersion;
import org.bouncycastle.crypto.tls.ServerName;
import org.bouncycastle.crypto.tls.ServerNameList;
import org.bouncycastle.crypto.tls.TlsAuthentication;
import org.bouncycastle.crypto.tls.TlsCredentials;
import org.bouncycastle.crypto.tls.TlsExtensionsUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.KeyStore;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Set;
import java.util.Vector;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * The TLS client for HTTPS, implemented by BouncyCastle's pure-Java stack instead of by the
 * platform's own.
 *
 * <p>Why this exists: the target device's TLS library cannot negotiate a handshake with a
 * modern server. Measured on the device, its ClientHello offered no ECDHE-ECDSA-GCM suite at
 * all - only CBC ones - while the server accepts nothing but ECDHE-ECDSA-GCM, so the two had
 * no cipher suite in common and every attempt ended in {@code handshake_failure}. That is a
 * property of the ROM's OpenSSL build and cannot be configured away from inside the app.</p>
 *
 * <p>BouncyCastle's lightweight TLS is pure Java and brings its own cryptography, so it does
 * not use that library at all: it offers ECDHE-ECDSA-GCM, sends SNI, and validates the chain
 * against the platform's own trust anchors. The negotiated details are recorded through
 * {@link SslCompat} so the connection diagnostics stay truthful.</p>
 */
final class BcTlsClient extends DefaultTlsClient {

    /** RFC 6066 name type for a host name. */
    private static final short NAME_TYPE_HOST = 0;

    /**
     * Offered in order. What a current server accepts comes first, then the older key
     * exchanges so an old server is still reachable.
     */
    private static final int[] SUITES_MODERN = {
            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA,
            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA,
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA,
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA,
    };

    private static final int[] SUITES_LEGACY = {
            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA,
            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA,
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA,
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA,
            CipherSuite.TLS_DHE_RSA_WITH_AES_128_CBC_SHA,
            CipherSuite.TLS_DHE_RSA_WITH_AES_256_CBC_SHA,
            CipherSuite.TLS_RSA_WITH_AES_128_CBC_SHA,
            CipherSuite.TLS_RSA_WITH_AES_256_CBC_SHA,
    };

    private final String host;
    private final boolean legacy;
    private final boolean allowSelfSigned;

    // What the handshake produced, read by the transport afterwards.
    volatile ProtocolVersion serverVersion;
    volatile int selectedSuite = -1;
    volatile boolean verified;
    volatile String verifyError;
    volatile X509Certificate[] chain = new X509Certificate[0];

    BcTlsClient(String host, boolean legacy, boolean allowSelfSigned) {
        this.host = host;
        this.legacy = legacy;
        this.allowSelfSigned = allowSelfSigned;
    }

    @Override
    public ProtocolVersion getClientVersion() {
        return ProtocolVersion.TLSv12;
    }

    @Override
    public ProtocolVersion getMinimumVersion() {
        // TLS 1.2 is what current servers speak; the legacy plan also accepts 1.0 and 1.1.
        return legacy ? ProtocolVersion.TLSv10 : ProtocolVersion.TLSv12;
    }

    @Override
    public int[] getCipherSuites() {
        return legacy ? SUITES_LEGACY.clone() : SUITES_MODERN.clone();
    }

    @Override
    public Hashtable getClientExtensions() throws IOException {
        Hashtable extensions = TlsExtensionsUtils.ensureExtensionsInitialised(
                super.getClientExtensions());
        // SNI, the extension the platform library on this device never managed to send. A
        // name-based reverse proxy has no certificate to choose without it.
        Vector<ServerName> names = new Vector<ServerName>();
        names.add(new ServerName(NAME_TYPE_HOST, host));
        TlsExtensionsUtils.addServerNameExtension(extensions, new ServerNameList(names));
        return extensions;
    }

    @Override
    public void notifyServerVersion(ProtocolVersion version) throws IOException {
        this.serverVersion = version;
        super.notifyServerVersion(version);
    }

    @Override
    public void notifySelectedCipherSuite(int suite) {
        this.selectedSuite = suite;
        // Required: DefaultTlsClient builds the key exchange from the field this sets, and
        // without it that field stays 0 and the handshake dies with internal_error.
        super.notifySelectedCipherSuite(suite);
    }

    @Override
    public TlsAuthentication getAuthentication() {
        return new TlsAuthentication() {
            @Override
            public void notifyServerCertificate(Certificate serverCertificate) throws IOException {
                chain = toX509(serverCertificate);
                verifyChain();
                if (verified && !namesHost()) {
                    verified = false;
                    verifyError = "the certificate was issued for another name than " + host;
                }
                if (!verified && !allowSelfSigned) {
                    throw new IOException("The server's certificate was not accepted"
                            + (verifyError == null ? "" : ": " + verifyError));
                }
            }

            @Override
            public TlsCredentials getClientCredentials(CertificateRequest request) {
                return null; // no client certificate authentication
            }
        };
    }

    private boolean namesHost() throws IOException {
        try {
            return HostNames.matches(chain[0].getSubjectAlternativeNames(), host);
        } catch (java.security.cert.CertificateParsingException e) {
            throw new IOException("Could not read the server's certificate: " + e, e);
        }
    }

    private static X509Certificate[] toX509(Certificate certificate) throws IOException {
        if (certificate == null || certificate.isEmpty()) {
            return new X509Certificate[0];
        }
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            List<X509Certificate> parsed = new ArrayList<X509Certificate>();
            for (int i = 0; i < certificate.getLength(); i++) {
                byte[] encoded = certificate.getCertificateAt(i).getEncoded();
                parsed.add((X509Certificate) factory.generateCertificate(
                        new ByteArrayInputStream(encoded)));
            }
            return parsed.toArray(new X509Certificate[0]);
        } catch (Exception e) {
            throw new IOException("Could not read the server's certificate: " + e, e);
        }
    }

    /**
     * Validates the chain against the platform's own trust anchors, so the app trusts exactly
     * what the device trusts. The verdict is recorded rather than assumed, which is what makes
     * the "certificate trusted" line in the diagnostics mean something.
     */
    private void verifyChain() {
        if (chain.length == 0) {
            verified = false;
            verifyError = "the server presented no certificate";
            return;
        }
        try {
            CertPathValidator validator = CertPathValidator.getInstance("PKIX");
            PKIXParameters parameters = new PKIXParameters(trustAnchors());
            parameters.setRevocationEnabled(false);
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            List<X509Certificate> list = new ArrayList<X509Certificate>();
            for (X509Certificate certificate : chain) {
                list.add(certificate);
            }
            validator.validate(factory.generateCertPath(list), parameters);
            verified = true;
            verifyError = null;
        } catch (Throwable e) {
            verified = false;
            String message = e.getMessage();
            verifyError = message == null || message.isEmpty() ? e.toString() : message;
        }
    }

    private static volatile Set<TrustAnchor> cachedAnchors;

    private static Set<TrustAnchor> trustAnchors() throws Exception {
        Set<TrustAnchor> anchors = cachedAnchors;
        if (anchors != null) {
            return anchors;
        }
        Set<TrustAnchor> found = new HashSet<TrustAnchor>();
        TrustManagerFactory factory = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null); // the system trust store
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509TrustManager) {
                for (X509Certificate certificate : ((X509TrustManager) manager)
                        .getAcceptedIssuers()) {
                    found.add(new TrustAnchor(certificate, null));
                }
            }
        }
        if (found.isEmpty()) {
            throw new IllegalStateException("this device has no trusted certificate authorities");
        }
        cachedAnchors = found;
        return found;
    }

    /** JSSE-style name for a negotiated suite, for the diagnostics report. */
    static String suiteName(int suite) {
        switch (suite) {
            case CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256:
                return "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256";
            case CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384:
                return "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384";
            case CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256:
                return "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256";
            case CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384:
                return "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384";
            case CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA:
                return "TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA";
            case CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA:
                return "TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA";
            case CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA:
                return "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA";
            case CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA:
                return "TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA";
            case CipherSuite.TLS_DHE_RSA_WITH_AES_128_CBC_SHA:
                return "TLS_DHE_RSA_WITH_AES_128_CBC_SHA";
            case CipherSuite.TLS_DHE_RSA_WITH_AES_256_CBC_SHA:
                return "TLS_DHE_RSA_WITH_AES_256_CBC_SHA";
            case CipherSuite.TLS_RSA_WITH_AES_128_CBC_SHA:
                return "TLS_RSA_WITH_AES_128_CBC_SHA";
            case CipherSuite.TLS_RSA_WITH_AES_256_CBC_SHA:
                return "TLS_RSA_WITH_AES_256_CBC_SHA";
            default:
                return "0x" + Integer.toHexString(suite);
        }
    }
}
