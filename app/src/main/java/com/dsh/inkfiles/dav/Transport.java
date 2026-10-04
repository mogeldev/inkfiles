package com.dsh.inkfiles.dav;

import java.io.IOException;
import java.io.OutputStream;

/**
 * The HTTP layer {@link DavClient} talks to.
 *
 * <p>The app uses {@link HttpUrlTransport} (a {@code HttpURLConnection}) on the device. The
 * JVM test harness plugs in a plain socket transport instead, because the desktop
 * {@code HttpURLConnection} refuses methods such as PROPFIND and MKCOL - so the client
 * logic itself can still be tested end to end.</p>
 */
public interface Transport {

    /** One request/response exchange. */
    interface Call {

        Call header(String name, String value);

        /** Body length in bytes, or -1 when it is not known in advance. */
        Call bodyLength(long length);

        Call timeout(int connectMs, int readMs);

        /** Progress reporter for a streamed request body (uploads). */
        Call progress(DavClient.Progress progress);

        Call write(String body) throws IOException;

        Call write(byte[] body, int offset, int length) throws IOException;

        Call writeFrom(java.io.InputStream source, long length) throws IOException;

        int status() throws IOException;

        String statusMessage() throws IOException;

        String header(String name) throws IOException;

        /** Absolute URL the response finally came from. */
        String url();

        byte[] readBytes(int limit) throws IOException;

        String readText(int limit) throws IOException;

        void readTo(OutputStream sink, DavClient.Progress progress) throws IOException;

        long contentLength() throws IOException;

        /** The response's {@code Content-Encoding}, or null. Used for diagnostics only. */
        String contentEncoding() throws IOException;

        void close();
    }

    Call open(String method, String url) throws IOException;

    /** True when this transport was built for a legacy (TLS 1.0 era) server. */
    boolean isLegacyTls();
}
