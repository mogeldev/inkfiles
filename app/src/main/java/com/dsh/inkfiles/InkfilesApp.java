package com.dsh.inkfiles;

import android.app.Application;

import com.dsh.inkfiles.android.HttpUrlTransport;
import com.dsh.inkfiles.dav.BcTlsTransport;
import com.dsh.inkfiles.dav.DavClient;
import com.dsh.inkfiles.dav.SslCompat;
import com.dsh.inkfiles.dav.Transport;

import java.io.IOException;

/**
 * Wires the platform pieces together at startup.
 *
 * <p>{@link DavClient} deliberately knows nothing about Android, so the HTTP transport it uses
 * is registered here. Referencing the transports from this class also makes sure they are
 * compiled and packed - the client itself only names one of them by reflection.</p>
 *
 * <p>{@code https://} is served by {@link BcTlsTransport}, which uses BouncyCastle's pure-Java
 * TLS, because the platform's own TLS library cannot reach a current server from this device:
 * its ClientHello offers no ECDHE-ECDSA-GCM suite at all, and that is a property of the ROM
 * that no amount of configuration in the app can change. Plain {@code http://} keeps using
 * {@link HttpUrlTransport}, whose behaviour is unchanged.</p>
 */
public class InkfilesApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        SslCompat.installGlobalTlsFallback();
        DavClient.setTransportFactory(new DavClient.TransportFactory() {
            @Override
            public Transport create(String userAgent, String authorization,
                                    boolean allowSelfSigned, final boolean legacyTls) {
                final HttpUrlTransport plain =
                        new HttpUrlTransport(userAgent, authorization, allowSelfSigned, legacyTls);
                final BcTlsTransport secure =
                        new BcTlsTransport(userAgent, authorization, allowSelfSigned, legacyTls);
                return new Transport() {
                    @Override
                    public Call open(String method, String url) throws IOException {
                        Transport chosen = url != null
                                && url.regionMatches(true, 0, "https:", 0, 6) ? secure : plain;
                        return chosen.open(method, url);
                    }

                    @Override
                    public boolean isLegacyTls() {
                        return legacyTls;
                    }
                };
            }
        });
    }
}
