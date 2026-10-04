import com.dsh.inkfiles.dav.BcTlsTransport;
import com.dsh.inkfiles.dav.DavClient;
import com.dsh.inkfiles.dav.SslCompat;
import com.dsh.inkfiles.dav.Transport;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Base64;

/**
 * Runs the app's own BouncyCastle TLS transport against a real server, from a desktop JVM.
 * Run it with tools\run-bc-tls-check.cmd.
 *
 * <p>This is the closest thing to a device test available here: the same code that ships -
 * {@code BcTlsTransport} over {@code BcTlsClient} - speaks TLS 1.2 with SNI and then WebDAV,
 * so a pass means the handshake and the HTTP layer both work. Set DAV_USER and DAV_PASSWORD
 * to exercise an upload, a download and a delete as well.</p>
 */
public final class BcTlsCheck {

    private static String authorization;

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || args[0].isEmpty()) {
            System.err.println("usage: run-bc-tls-check.cmd <collection-url>");
            System.err.println("   e.g. https://cloud.example.com/remote.php/dav/files/yourname");
            System.exit(2);
        }
        String base = args[0];
        String user = System.getenv("DAV_USER");
        String password = System.getenv("DAV_PASSWORD");
        if (user != null && !user.isEmpty()) {
            authorization = "Basic " + Base64.getEncoder().encodeToString(
                    (user + ":" + (password == null ? "" : password)).getBytes("UTF-8"));
            System.out.println("using credentials for " + user);
        } else {
            System.out.println("no credentials in DAV_USER/DAV_PASSWORD: the server should "
                    + "answer 401, which still proves the handshake");
        }
        String root = base.endsWith("/") ? base : base + "/";

        BcTlsTransport transport = new BcTlsTransport("DshWebDavFileManager/1.0 (check)", authorization,
                false, false);

        System.out.println();
        System.out.println("--- OPTIONS " + root);
        print(transport, "OPTIONS", root, null, 0);

        System.out.println();
        System.out.println("--- PROPFIND Depth: 1 " + root);
        String body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<d:propfind xmlns:d=\"DAV:\"><d:prop>"
                + "<d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>";
        print(transport, "PROPFIND", root, body, 1);

        if (authorization != null) {
            battery(transport, root);
        } else {
            System.out.println();
            System.out.println("(skipping the upload battery: no credentials)");
        }
    }

    /** Create a folder, upload, download, compare, move and delete - in an isolated folder. */
    private static void battery(BcTlsTransport transport, String root) throws Exception {
        String folder = root + "_bccheck-" + System.currentTimeMillis() + "/";
        String file = folder + "payload.bin";
        byte[] payload = new byte[60000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i * 31 + 7);
        }
        try {
            System.out.println();
            System.out.println("--- MKCOL " + folder);
            print(transport, "MKCOL", folder, null, 0);

            System.out.println();
            System.out.println("--- PUT " + payload.length + " bytes (streamed, with progress)");
            Transport.Call call = transport.open("PUT", file);
            call.timeout(20000, 60000);
            call.header("Authorization", authorization);
            call.progress(new DavClient.Progress() {
                @Override
                public boolean onProgress(long done, long total) {
                    if (total > 0 && done == total) {
                        System.out.println("    progress: " + done + "/" + total);
                    }
                    return true;
                }
            });
            call.writeFrom(new ByteArrayInputStream(payload), payload.length);
            System.out.println("    -> " + call.status() + " " + call.statusMessage());
            call.close();

            System.out.println();
            System.out.println("--- GET and compare");
            Transport.Call get = transport.open("GET", file);
            get.timeout(20000, 60000);
            get.header("Authorization", authorization);
            ByteArrayOutputStream sink = new ByteArrayOutputStream();
            get.readTo(sink, null);
            int status = get.status();
            get.close();
            byte[] downloaded = sink.toByteArray();
            System.out.println("    -> " + status + ", " + downloaded.length + " bytes, identical: "
                    + (java.util.Arrays.equals(payload, downloaded)));

            System.out.println();
            System.out.println("--- MOVE then DELETE");
            Transport.Call move = transport.open("MOVE", file);
            move.timeout(20000, 60000);
            move.header("Authorization", authorization);
            move.header("Destination", file + ".moved");
            move.bodyLength(0);
            System.out.println("    MOVE -> " + move.status());
            move.close();
            Transport.Call delete = transport.open("DELETE", file + ".moved");
            delete.timeout(20000, 60000);
            delete.header("Authorization", authorization);
            System.out.println("    DELETE -> " + delete.status());
            delete.close();
        } finally {
            Transport.Call cleanup = transport.open("DELETE", folder);
            cleanup.timeout(20000, 60000);
            cleanup.header("Authorization", authorization);
            System.out.println("    cleanup DELETE " + folder + " -> " + cleanup.status());
            cleanup.close();
        }
    }

    private static void print(BcTlsTransport transport, String method, String url, String body,
                              int depth) throws Exception {
        long start = System.currentTimeMillis();
        Transport.Call call = transport.open(method, url);
        call.timeout(20000, 60000);
        if (authorization != null) {
            call.header("Authorization", authorization);
        }
        if (depth > 0) {
            call.header("Depth", String.valueOf(depth));
            call.header("Content-Type", "application/xml; charset=utf-8");
        }
        if (body != null) {
            call.write(body);
        } else if ("PROPFIND".equals(method)) {
            call.bodyLength(0);
        }
        int status = call.status();
        long elapsed = System.currentTimeMillis() - start;
        String text = body == null ? "" : call.readText(200000);
        System.out.println("    -> " + status + " " + call.statusMessage() + " (" + elapsed + " ms, "
                + (text == null ? 0 : text.length()) + " bytes)");
        if ("OPTIONS".equals(method)) {
            System.out.println("    DAV: " + call.header("DAV") + "   Allow: " + call.header("Allow"));
        }
        if (text != null && text.contains("<d:response>")) {
            int count = 0;
            int at = 0;
            while ((at = text.indexOf("<d:response>", at)) >= 0) {
                count++;
                at++;
            }
            System.out.println("    " + count + " resources in the collection");
        }
        System.out.println("    TLS: " + SslCompat.getLastInfo());
        call.close();
    }

    private BcTlsCheck() {
    }
}
