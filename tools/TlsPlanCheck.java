import com.dsh.inkfiles.dav.SslCompat;
import com.dsh.inkfiles.dav.TlsProbe;

import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.net.InetSocketAddress;
import java.security.cert.X509Certificate;

/**
 * Exercises the app's own TLS code ({@link SslCompat}) against a real server, from a desktop
 * JVM. Run it with tools\run-tls-plan-check.cmd.
 *
 * <p>The JVM's TLS provider is not KitKat's, so a pass here does not prove the phone works.
 * What it does prove is that the plan itself is sound: that the protocol pinning, the cipher
 * ordering and the SNI setup negotiate with the server in question, and that the settings the
 * diagnostics dialog reports are the ones actually offered. When a phone fails and a desktop
 * succeeds with this, the difference is the phone's TLS library or the network path, not the
 * app's configuration.</p>
 */
public final class TlsPlanCheck {

    public static void main(String[] args) {
        if (args.length == 0 || args[0].isEmpty()) {
            System.err.println("usage: run-tls-plan-check.cmd <host> [port]");
            System.exit(2);
        }
        String host = args[0];
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 443;
        for (SslCompat.Mode mode : SslCompat.Mode.values()) {
            SSLSocket socket = null;
            try {
                SSLSocketFactory factory = SslCompat.forHost(host, port, false, mode);
                socket = (SSLSocket) factory.createSocket();
                socket.connect(new InetSocketAddress(host, port), 15000);
                socket.startHandshake();
                SSLSession session = socket.getSession();
                String subject = "?";
                try {
                    subject = String.valueOf(((X509Certificate) session.getPeerCertificates()[0])
                            .getSubjectDN());
                } catch (Exception ignored) {
                    // no chain available
                }
                System.out.println(mode + ": OK   " + session.getProtocol() + " / "
                        + session.getCipherSuite());
                System.out.println("      offered: " + SslCompat.getLastOffered());
                System.out.println("      cert: " + subject);
            } catch (Exception e) {
                System.out.println(mode + ": FAIL " + e);
                System.out.println("      offered: " + SslCompat.getLastOffered());
            } finally {
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (Exception ignored) {
                        // nothing to release
                    }
                }
            }
        }
        System.out.println("--- raw socket probe (what the server actually sends back) ---");
        System.out.println(TlsProbe.probe(host, port, 8000).describe());
        System.out.println();
        System.out.println("--- ClientHello this JVM builds (captured on loopback) ---");
        System.out.println(SslCompat.describeOwnClientHello(host, port, SslCompat.Mode.TLS12));
        byte[] own = TlsProbe.captureClientHelloBytes(
                SslCompat.forHost(host, port, false, SslCompat.Mode.TLS12), host, port, true, 3000);
        if (own != null && own.length > 0) {
            System.out.println();
            System.out.println("--- the server's answer to that exact hello ---");
            System.out.println(TlsProbe.probeWith(host, port, 8000, own).describe());
        }
        System.out.println();
        System.out.println("capabilities:  " + SslCompat.capabilities());
        System.out.println("attempts:      " + SslCompat.describeAttempts().replace('\n', '|'));
    }

    private TlsPlanCheck() {
    }
}
