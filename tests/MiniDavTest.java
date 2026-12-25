import com.dsh.inkfiles.core.FileOps;
import com.dsh.inkfiles.fs.ReadOnlyFileSystem;
import com.dsh.inkfiles.dav.HostNames;
import com.dsh.inkfiles.android.TransferTask;
import com.dsh.inkfiles.core.JvmNames;
import com.dsh.inkfiles.core.MimeUtil;
import com.dsh.inkfiles.core.ZipUtil;
import com.dsh.inkfiles.data.ConnectionFile;
import com.dsh.inkfiles.data.ServerConfig;
import com.dsh.inkfiles.dav.Base64;
import com.dsh.inkfiles.dav.DavClient;
import com.dsh.inkfiles.dav.DavException;
import com.dsh.inkfiles.dav.DavParser;
import com.dsh.inkfiles.dav.PathUtil;
import com.dsh.inkfiles.dav.Transport;
import com.dsh.inkfiles.fs.Entry;
import com.dsh.inkfiles.fs.FileSystem;
import com.dsh.inkfiles.fs.LocalFileSystem;
import com.dsh.inkfiles.fs.SmbFileSystem;
import com.dsh.inkfiles.fs.TransferListener;
import com.dsh.inkfiles.fs.WebDavFileSystem;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Exercises the pure-Java half of the app (dav, core, fs) against a real WebDAV server
 * implemented on com.sun.net.httpserver, which needs no dependencies beyond the JDK.
 *
 * Run:  javac -d build/test-classes ... && java -cp build/test-classes MiniDavTest
 */
public final class MiniDavTest {

    private static int passed;
    private static final List<String> failures = new ArrayList<>();
    private static DavServer serverInstance;

    /** The harness server behind {@code base}, so a test can register generated resources. */
    private static DavServer serverFor(String base) {
        if (serverInstance == null) {
            throw new IllegalStateException("no harness server is running");
        }
        return serverInstance;
    }

    private static DavClient newClient(String base) throws Exception {
        return new DavClient(base, "user", "pass", 5000, 5000, newTransport(base));
    }

    private static DavClient newClientPassword(String base, String password) {
        return new DavClient(base, "user", password, 5000, 5000, newTransport(base));
    }

    private static WebDavFileSystem newFs(String base) {
        return new WebDavFileSystem("Test", base, "user", "pass", false, 5000, 5000, newTransport(base));
    }

    private static Transport newTransport(String base) {
        return newTransport(base, false);
    }

    private static Transport newTransport(String base, boolean legacyTls) {
        try {
            // The transport the app itself ships, over plain http here. Running the whole
            // suite through it is what checks the request/response framing, the streaming
            // upload path and the chunked decoder that the HTTPS side relies on too.
            return new com.dsh.inkfiles.dav.BcTlsTransport("MiniDavTest/1.0", null, false, legacyTls);
        } catch (RuntimeException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        DavServer server = new DavServer();
        server.start();
        serverInstance = server;
        String base = "http://127.0.0.1:" + server.port() + "/dav/root";

        try {
            testParserFixtures();
            testPathUtil();
            testEncodingRoundTrip();
            testClientBasics(base);
            testListingAndFiltering(base);
            testLargeListing(base);
            testUploadDownloadRoundTrip(base, server);
            testMoveCopyDelete(base);
            testMkcolRecursive(base);
            testErrors(base);
            testQuota(base);
            testLocalFileSystem();
            testSmbFileSystem();
            testCrossBackendCopy(base);
            testLargeDownload(base);
            testZip();
            testMisc();
            testConnectionFile();
            testSmbConnections();
            testAesCmac();
            testTlsFallback(base);
            testConnectReport(base);
            testDataSafety(base);
        } finally {
            server.stop();
        }

        System.out.println();
        System.out.println("passed: " + passed + ", failed: " + failures.size());
        for (String failure : failures) {
            System.out.println("FAIL " + failure);
        }
        if (!failures.isEmpty()) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------- passwords and lost files

    private interface Attempt {
        void run() throws Exception;
    }

    private static void checkFails(Attempt attempt, String what) {
        try {
            attempt.run();
            check(false, what);
        } catch (Exception expected) {
            check(true, what);
        }
    }

    private static void write(File file, String text) throws IOException {
        java.nio.file.Files.write(file.toPath(), text.getBytes("UTF-8"));
    }

    private static List<java.util.List<?>> names(Object... typeAndName) {
        List<java.util.List<?>> out = new ArrayList<>();
        for (int i = 0; i < typeAndName.length; i += 2) {
            out.add(java.util.Arrays.asList(typeAndName[i], typeAndName[i + 1]));
        }
        return out;
    }

    private static void testDataSafety(final String base) throws Exception {
        section("data safety");

        // Certificates and logins.
        check(HostNames.matches(names(2, "nas.example.com"), "NAS.example.com"), "exact name");
        check(HostNames.matches(names(2, "*.example.com"), "nas.example.com"), "wildcard");
        check(!HostNames.matches(names(2, "*.example.com"), "a.b.example.com"), "one label only");
        check(!HostNames.matches(names(2, "*.com"), "example.com"), "no wildcard over a suffix");
        check(!HostNames.matches(names(2, "evil.test"), "nas.example.com"), "other name refused");
        check(HostNames.matches(names(7, "127.0.0.1"), "127.0.0.1"), "IP entry");
        check(!HostNames.matches(names(2, "127.0.0.1"), "127.0.0.1"), "IP needs an IP entry");
        check(!HostNames.matches(null, "nas"), "no names, no match");
        check(DavClient.mayLogInAt("https://a.example.com/x", "https://a.example.com:443/y"), "same origin");
        check(DavClient.mayLogInAt("http://a.example.com/", "https://a.example.com/"), "upgrade to https");
        check(!DavClient.mayLogInAt("https://a.example.com/", "http://a.example.com/"), "no downgrade");
        check(!DavClient.mayLogInAt("https://a.example.com/", "https://b.example.com/"), "other host");
        check(!DavClient.mayLogInAt("https://a.example.com/", "https://a.example.com:8443/"), "other port");

        // Local files.
        File root = Files.createTempDir("davtest-safety");
        final LocalFileSystem local = new LocalFileSystem(root, "Local", "storage");
        write(new File(root, "n.txt"), "keep");
        write(new File(root, " n.txt"), "remove");
        local.delete("/ n.txt");
        check(new File(root, "n.txt").exists(), "a leading space names another file");

        local.replace("/n.txt", "new".getBytes("UTF-8"));
        checkEquals(3L, new File(root, "n.txt").length(), "replace wrote the new content");
        checkEquals(1, root.list().length, "replace left no temporary file");

        new File(root, "a/b").mkdirs();
        checkFails(() -> FileOps.copy(local, local.stat("/a"), local, "/a/b/a", null), "copy into itself");
        check(!new File(root, "a/b/a").exists(), "nothing was created");

        for (final String bad : new String[]{"..", "..\\x", "a/b"}) {
            final Entry hostile = new Entry(local, "/n.txt", bad, false, 3L, 0L, null, null);
            checkFails(() -> FileOps.copy(local, hostile, local, "/a/" + bad, null), "unsafe name " + bad);
        }

        TransferTask.Result moved = new TransferTask().transfer(local,
                Collections.singletonList(local.stat("/n.txt")), local, "/", true, false, null);
        checkEquals(1, moved.succeeded, "move to the same folder");
        check(new File(root, "n.txt").exists(), "and the name stayed");

        checkFails(() -> ZipUtil.zip(local, Collections.singletonList(local.stat("/n.txt")), "/n.zip",
                "n.zip", new TransferListener() {
                    @Override
                    public boolean onProgress(long transferred, long total) {
                        return false;
                    }

                    @Override
                    public boolean isCancelled() {
                        return true;
                    }
                }), "cancelled zip");
        check(!new File(root, "n.zip").exists(), "no partial archive");

        final FileSystem readOnly = new ReadOnlyFileSystem(local);
        checkFails(() -> readOnly.delete("/n.txt"), "read-only delete");
        checkFails(() -> readOnly.replace("/n.txt", new byte[0]), "read-only save");
        check(new File(root, "n.txt").exists(), "read-only kept the file");

        // WebDAV.
        final WebDavFileSystem dav = newFs(base);
        dav.mkdir("/safety");
        dav.replace("/safety/one.txt", "one".getBytes("UTF-8"));
        dav.replace("/safety/two.txt", "two".getBytes("UTF-8"));
        checkFails(() -> dav.rename("/safety/one.txt", "two.txt"), "rename onto an existing file");
        check(dav.exists("/safety/one.txt") && dav.exists("/safety/two.txt"), "both files survived");

        final WebDavFileSystem unreachable = newFs("http://127.0.0.1:1/dav");
        checkFails(() -> FileOps.uniqueTargetName(unreachable, "/", "x"), "a failed check is not a free name");

        // A server that hangs up half way through a file.
        final java.net.ServerSocket half = new java.net.ServerSocket(0);
        Thread answer = new Thread(() -> {
            try (java.net.Socket socket = half.accept()) {
                socket.getInputStream().read(new byte[4096]);
                socket.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nshort".getBytes("UTF-8"));
            } catch (IOException ignored) {
                // the assertion below reports what went wrong
            }
        });
        answer.start();
        final com.dsh.inkfiles.dav.BcTlsTransport transport =
                new com.dsh.inkfiles.dav.BcTlsTransport("MiniDavTest/1.0", null, false, false);
        checkFails(() -> transport.open("GET", "http://127.0.0.1:" + half.getLocalPort() + "/f")
                .readTo(new ByteArrayOutputStream(), null), "cut off download");
        answer.join();
        half.close();
    }

    // ------------------------------------------------------------- assertions

    private static void check(boolean condition, String what) {
        if (condition) {
            passed++;
        } else {
            failures.add(what);
            System.out.println("  ! " + what);
        }
    }

    private static void checkEquals(Object expected, Object actual, String what) {
        boolean equal = expected == null ? actual == null : expected.equals(actual);
        if (!equal && expected instanceof Number && actual instanceof Number) {
            // Compare numbers by value so a Long and an Integer still match.
            equal = ((Number) expected).longValue() == ((Number) actual).longValue();
        }
        if (!equal) {
            failures.add(what + " (expected <" + expected + "> but was <" + actual + ">)");
            System.out.println("  ! " + what + " expected <" + expected + "> but was <" + actual + ">");
        } else {
            passed++;
        }
    }

    private static void section(String name) {
        System.out.println("- " + name);
    }

    // ----------------------------------------------------------- pure parsing

    private static void testParserFixtures() throws Exception {
        section("DavParser");
        String xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<D:multistatus xmlns:D=\"DAV:\">\n"
                + "  <D:response>\n"
                + "    <D:href>/dav/root/</D:href>\n"
                + "    <D:propstat>\n"
                + "      <D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>\n"
                + "      <D:status>HTTP/1.1 200 OK</D:status>\n"
                + "    </D:propstat>\n"
                + "  </D:response>\n"
                + "  <D:response>\n"
                + "    <D:href>/dav/root/Re%C3%A7eteler/</D:href>\n"
                + "    <D:propstat>\n"
                + "      <D:prop>\n"
                + "        <D:resourcetype><D:collection/></D:resourcetype>\n"
                + "        <D:getlastmodified>Thu, 12 Mar 2015 14:03:11 GMT</D:getlastmodified>\n"
                + "        <D:displayname>Re\u00e7eteler</D:displayname>\n"
                + "      </D:prop>\n"
                + "      <D:status>HTTP/1.1 200 OK</D:status>\n"
                + "    </D:propstat>\n"
                + "  </D:response>\n"
                + "  <D:response>\n"
                + "    <D:href>/dav/root/photo%201.jpg</D:href>\n"
                + "    <D:propstat>\n"
                + "      <D:prop>\n"
                + "        <D:resourcetype/>\n"
                + "        <D:getcontentlength>1234</D:getcontentlength>\n"
                + "        <D:getcontenttype>image/jpeg</D:getcontenttype>\n"
                + "        <D:getetag>\"abc123\"</D:getetag>\n"
                + "      </D:prop>\n"
                + "      <D:status>HTTP/1.1 200 OK</D:status>\n"
                + "    </D:propstat>\n"
                + "  </D:response>\n"
                + "</D:multistatus>";

        List<DavParser.Resource> resources = DavParser.parseMultiStatus(xml.getBytes("UTF-8"), true);
        checkEquals(3, resources.size(), "three response elements parsed");
        check(resources.get(1).collection, "collection flagged from resourcetype");
        checkEquals(1234L, resources.get(2).contentLength, "content length parsed");
        checkEquals("image/jpeg", resources.get(2).contentType, "content type parsed");
        checkEquals("\"abc123\"", resources.get(2).etag, "etag parsed");
        checkEquals("Re\u00e7eteler", DavParser.nameFromHref("/dav/root/Re%C3%A7eteler/"),
                "percent encoded href decoded");
        checkEquals("photo 1.jpg", DavParser.nameFromHref("/dav/root/photo%201.jpg"), "space decoded");
        long stamp = DavParser.parseHttpDate("Thu, 12 Mar 2015 14:03:11 GMT");
        check(stamp > 0, "RFC1123 date parsed: " + stamp);
        checkEquals(200, DavParser.parseStatusLine("HTTP/1.1 200 OK"), "status line parsed");

        // A server that answers with a different namespace prefix must still work.
        String alt = "<d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>/x/f.txt</d:href>"
                + "<d:propstat><d:prop><d:resourcetype/><d:getcontentlength>7</d:getcontentlength>"
                + "</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>";
        List<DavParser.Resource> altResources = DavParser.parseMultiStatus(alt.getBytes("UTF-8"), true);
        checkEquals(1, altResources.size(), "lowercase namespace prefix handled");
        checkEquals(7L, altResources.get(0).contentLength, "lowercase prefix content length");
    }

    private static void testPathUtil() {
        section("PathUtil");
        checkEquals("/Photos/2014", PathUtil.relative("/dav/root/Photos/2014/", "/dav/root"),
                "base path stripped");
        checkEquals("/", PathUtil.relative("/dav/root/", "/dav/root"), "collection itself maps to root");
        checkEquals("/a/b.txt", PathUtil.relative("http://host/dav/root/a/b.txt?x=1", "/dav/root"),
                "absolute href with query stripped");
        checkEquals("/Re\u00e7eteler", PathUtil.relative("/dav/root/Re%C3%A7eteler/", "/dav/root"),
                "decoded path used for listing");
        checkEquals("/a%20b/Re%C3%A7ete.txt", PathUtil.encode("/a b/Re\u00e7ete.txt"),
                "encoding of spaces and non-ascii");
    }

    private static void testEncodingRoundTrip() {
        section("URL encoding");
        checkEquals("plain.txt", DavClient.encodePathSegment("plain.txt"), "unreserved kept");
        checkEquals("a%20b", DavClient.encodePathSegment("a b"), "space encoded");
        checkEquals("100%25", DavClient.encodePathSegment("100%"), "lone percent escaped");
        checkEquals("a%2520b", DavClient.encodePathSegment("a%20b"), "a % in a name is literal");
        checkEquals("/a/b", DavClient.normalizePath("a//b/"), "path normalised");
        checkEquals("/x", DavClient.normalizePath("http://host/x"), "url reduced to path");
        checkEquals("Basic dXNlcjpwYXNz", "Basic " + Base64.encode("user:pass".getBytes()),
                "basic auth header built");
    }

    // --------------------------------------------------------------- over HTTP

    private static void testClientBasics(String base) throws Exception {
        section("DavClient over HTTP");
        DavClient client = newClient(base);
        DavClient.Result options = client.options("/");
        check(options.status == 200 || options.status == 204, "OPTIONS answered: " + options.status);
        check(client.getAllowedMethods().contains("PROPFIND"),
                "Allow header captured: " + client.getAllowedMethods());
        check(options.dav != null && options.dav.contains("1"), "DAV header captured: " + options.dav);

        put(client, "/hello.txt", "hello webdav");
        byte[] fetched = client.getBytes("/hello.txt");
        checkEquals("hello webdav", new String(fetched, "UTF-8"), "GET returns what was PUT");
        check(client.exists("/hello.txt"), "exists() true for an uploaded file");
        check(!client.exists("/nope.txt"), "exists() false for a missing file");

        DavClient.Result head = client.head("/hello.txt");
        checkEquals(200, head.status, "HEAD answered");
        check(head.etag != null && head.etag.startsWith("\""), "HEAD reported an ETag: " + head.etag);
    }

    private static void testListingAndFiltering(String base) throws Exception {
        section("listings");
        DavClient client = newClient(base);
        put(client, "/alpha.txt", "a");
        put(client, "/beta.txt", "b");
        client.mkcol("/folder");
        put(client, "/folder/inner.txt", "c");
        put(client, "/.hidden.txt", "h");
        put(client, "/Re\u00e7ete defteri.txt", "t");

        WebDavFileSystem fs = newFs(base);
        List<Entry> entries = fs.list("/", false);
        List<String> names = new ArrayList<>();
        for (Entry entry : entries) {
            names.add(entry.name);
        }
        check(names.contains("alpha.txt"), "alpha listed: " + names);
        check(names.contains("folder"), "folder listed");
        check(names.contains("Re\u00e7ete defteri.txt"), "non-ascii name listed: " + names);
        check(!names.contains(".hidden.txt"), "dot file hidden by default");
        check(!names.contains("root"), "collection itself not listed as a child");

        List<String> withHidden = new ArrayList<>();
        for (Entry entry : fs.list("/", true)) {
            withHidden.add(entry.name);
        }
        check(withHidden.contains(".hidden.txt"), "dot file shown when asked");

        Entry folder = null;
        for (Entry entry : entries) {
            if ("folder".equals(entry.name)) {
                folder = entry;
            }
        }
        check(folder != null && folder.directory, "folder marked as directory");
        Entry alpha = null;
        for (Entry entry : entries) {
            if ("alpha.txt".equals(entry.name)) {
                alpha = entry;
            }
        }
        check(alpha != null && alpha.size == 1, "file size reported");
        check(alpha != null && alpha.mimeType != null && alpha.mimeType.startsWith("text/"),
                "mime type inferred: " + (alpha == null ? null : alpha.mimeType));
        check(alpha != null && alpha.lastModified > 0, "last modified reported");

        List<Entry> folderListing = fs.list("/folder", false);
        checkEquals(1, folderListing.size(), "sub collection listed");
        checkEquals("inner.txt", folderListing.get(0).name, "child name");

        Entry stat = fs.stat("/folder/inner.txt");
        check(!stat.directory, "stat says file");
        checkEquals("/folder/inner.txt", stat.path, "stat path");
    }

    private static void testUploadDownloadRoundTrip(String base, DavServer server) throws Exception {
        section("upload / download");
        WebDavFileSystem fs = newFs(base);

        byte[] payload = new byte[300 * 1024];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i % 251);
        }
        InputStream source = new ByteArrayInputStream(payload);
        final long[] progress = new long[1];
        final long[] last = new long[1];
        fs.writeFile("/big.bin", source, payload.length, new TransferListener() {
            @Override
            public boolean onProgress(long transferred, long total) {
                progress[0] += transferred - last[0];
                last[0] = transferred;
                return true;
            }
        });
        checkEquals((long) payload.length, progress[0], "progress reached the full size");
        checkEquals((long) payload.length, server.sizeOf("/big.bin"), "server stored every byte");

        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        fs.readInto("/big.bin", sink, TransferListener.NONE);
        byte[] downloaded = sink.toByteArray();
        checkEquals(payload.length, downloaded.length, "downloaded length matches");
        boolean identical = true;
        for (int i = 0; i < payload.length; i++) {
            if (payload[i] != downloaded[i]) {
                identical = false;
                break;
            }
        }
        check(identical, "downloaded bytes are identical");

        // A stream of unknown length must still upload (chunked encoding).
        fs.writeFile("/chunked.bin", new ByteArrayInputStream("chunky".getBytes("UTF-8")), -1, null);
        checkEquals(6, server.sizeOf("/chunked.bin"), "unknown length upload stored");

        // Cancelling through the listener must abort and clean up.
        try {
            fs.writeFile("/cancelled.bin", new ByteArrayInputStream(payload), payload.length,
                    new TransferListener() {
                        @Override
                        public boolean onProgress(long transferred, long total) {
                            return false;
                        }
                    });
            check(false, "cancelled upload threw");
        } catch (IOException expected) {
            check(true, "cancelled upload aborted");
        }
        check(!fs.exists("/cancelled.bin"), "cancelled upload left nothing behind");
    }

    private static void testMoveCopyDelete(String base) throws Exception {
        section("move / copy / delete");
        DavClient client = newClient(base);
        client.mkcol("/work");
        put(client, "/work/one.txt", "one");

        WebDavFileSystem fs = newFs(base);
        fs.rename("/work/one.txt", "two.txt");
        check(fs.exists("/work/two.txt"), "renamed file exists");
        check(!fs.exists("/work/one.txt"), "old name gone");

        client.copy("/work/two.txt", "/work/three.txt", true);
        check(fs.exists("/work/three.txt"), "COPY created the target");

        client.move("/work/three.txt", "/work/four.txt", true);
        check(fs.exists("/work/four.txt") && !fs.exists("/work/three.txt"), "MOVE relocated the file");

        fs.delete("/work");
        check(!fs.exists("/work"), "recursive delete removed the collection");
        fs.delete("/work"); // deleting a missing collection must not throw
        check(true, "deleting a missing collection is tolerated");
    }

    private static void testMkcolRecursive(String base) throws Exception {
        section("mkdir -p");
        DavClient client = newClient(base);
        client.mkcolRecursive("/a/b/c");
        check(client.exists("/a"), "first level created");
        check(client.exists("/a/b"), "second level created");
        check(client.exists("/a/b/c"), "third level created");
        client.mkcolRecursive("/a/b/c");
        check(true, "mkdir -p is idempotent");
        client.delete("/a");
    }

    private static void testErrors(String base) throws Exception {
        section("error reporting");
        DavClient good = newClient(base);
        try {
            good.getBytes("/definitely-missing.txt");
            check(false, "missing file should throw");
        } catch (DavException e) {
            check(e.isNotFound(), "404 reported as not found: " + e.getMessage());
        }

        DavClient badPassword = newClientPassword(base, "wrong");
        try {
            badPassword.propFind("/", "1");
            check(false, "wrong password should throw");
        } catch (DavException e) {
            check(e.isAuthError(), "401 reported as auth error: " + e.getStatusCode());
            check(e.getMessage().contains("Authentication"), "auth error message is helpful: " + e.getMessage());
        }

        DavClient anonymous = new DavClient("http://127.0.0.1:1/nothing", null, "", 1500, 1500, newTransport("http://127.0.0.1:1/nothing"));
        try {
            anonymous.propFind("/", "1");
            check(false, "connection refused should throw");
        } catch (IOException e) {
            check(true, "unreachable server reports an IOException");
        }
    }

    /**
     * A collection whose listing is larger than the cap the client used to apply to every body.
     *
     * <p>The body was silently truncated at 64 KB, and the XML parser then failed with a message
     * that blamed the address for what was really a size problem. The assertions below check the
     * listing really is that big, so this test cannot quietly stop exercising the boundary.</p>
     */
    private static void testLargeListing(String base) throws Exception {
        section("large listing");
        WebDavFileSystem fs = newFs(base);
        try {
            fs.mkdir("/big");
            for (int i = 0; i < 400; i++) {
                String name = "/big/a-file-with-a-deliberately-long-name-" + i + ".txt";
                byte[] body = "x".getBytes("UTF-8");
                fs.writeFile(name, new ByteArrayInputStream(body), body.length,
                        TransferListener.NONE);
            }

            DavClient client = newClient(base);
            byte[] xml = client.propFindBody("/big", "1", DavClient.PROPFIND_BODY);
            check(xml.length > 64 * 1024,
                    "the listing is larger than the old 64 KB cap (" + xml.length + " bytes)");
            String text = new String(xml, "UTF-8").trim();
            String lower = text.toLowerCase(java.util.Locale.US);
            int responses = 0;
            int at = 0;
            while ((at = lower.indexOf("<d:response", at)) >= 0) {
                responses++;
                at++;
            }
            // 400 files plus the collection itself. Prefix-agnostic: the fixtures use D:, the
            // test server writes D: as well, and real servers may use anything.
            check(responses == 401, "the large listing arrived complete: " + responses
                    + " responses, " + text.length() + " bytes, tail \""
                    + text.substring(Math.max(0, text.length() - 20)).replace('\n', ' ') + "\"");
            check(lower.endsWith("</d:multistatus>"), "the listing document is closed");

            List<Entry> entries = fs.list("/big", true);
            check(entries.size() == 400, "every entry parsed: " + entries.size());
        } finally {
            fs.close();
        }
    }

    private static void testQuota(String base) throws Exception {
        section("quota");
        WebDavFileSystem fs = newFs(base);
        long free = fs.getFreeSpace();
        check(free > 0, "free space read from quota-available-bytes: " + free);
        long total = fs.getTotalSpace();
        check(total > free, "total derives from used + available: " + total);
    }

    private static void testLocalFileSystem() throws Exception {
        section("local file system");
        File root = Files.createTempDir("davtest-local");
        LocalFileSystem fs = new LocalFileSystem(root, "Local", "storage");
        check(fs.getReference() == null, "a local volume is not a saved connection");
        fs.mkdir("/docs");
        fs.mkdir("/docs/nested");
        fs.writeFile("/docs/note.txt", new ByteArrayInputStream("line one\nline two\n".getBytes("UTF-8")),
                18, TransferListener.NONE);
        fs.writeFile("/docs/.secret", new ByteArrayInputStream("x".getBytes("UTF-8")), 1, TransferListener.NONE);

        List<Entry> listed = fs.list("/docs", false);
        List<String> names = new ArrayList<>();
        for (Entry entry : listed) {
            names.add(entry.name);
        }
        check(names.contains("note.txt"), "file listed: " + names);
        check(names.contains("nested"), "folder listed");
        check(!names.contains(".secret"), "hidden file filtered");
        checkEquals("nested", listed.get(0).name, "folders sort first");

        Entry note = fs.stat("/docs/note.txt");
        checkEquals(18L, note.size, "local size");
        check(note.lastModified > 0, "local timestamp");

        fs.rename("/docs/note.txt", "renamed.txt");
        check(fs.exists("/docs/renamed.txt"), "local rename worked");

        try {
            fs.rename("/docs/renamed.txt", "bad/name");
            check(false, "rename with a slash should fail");
        } catch (IOException expected) {
            check(true, "rename validates the new name");
        }

        try {
            fs.delete("/");
            check(false, "deleting the root should fail");
        } catch (IOException expected) {
            check(true, "deleting the storage root is refused");
        }

        fs.delete("/docs");
        check(!fs.exists("/docs"), "recursive local delete");
        check(fs.getTotalSpace() > 0, "total space reported");
    }

    /**
     * The SMB backend without a server.
     *
     * <p>Everything a share cannot be asked about is here: how a share-relative path becomes an
     * SMB address, and what dialect the client will offer. The trailing separator is the part
     * worth pinning down - jcifs builds a child address by resolving the parent URL against the
     * child name, so a parent without one silently loses a level, and the mistake would only
     * show up on the device as a folder opening the wrong contents.</p>
     *
     * <p>jcifs reports these as share-relative UNC paths, so the share itself does not appear in
     * them: the root of {@code smb://host/books} is {@code \}, and {@code /Photos} is
     * {@code \Photos\}. That is exactly what makes it a good check on the walk - every level
     * past the share root has to survive.</p>
     *
     * <p>The addresses used here are loopback on purpose. A realistic private address in a test
     * fixture is indistinguishable from somebody's actual server, and the release check rightly
     * refuses to ship one - see the IP rule in {@code tools/check-release.mjs}.</p>
     */
    private static void testSmbFileSystem() throws Exception {
        section("smb paths");

        SmbFileSystem fs = new SmbFileSystem("NAS", "127.0.0.1", 0, "books", "WORKGROUP",
                "reader", "secret", false, null, 20000, 45000);
        check(fs.isRemote(), "smb backend reports remote");
        check(fs.hasShare(), "smb backend knows it was given a share");
        checkEquals("smb://127.0.0.1/books", fs.getDisplayRoot(), "smb display root");

        checkEquals("\\", fs.uncPathOf("/", true), "share root");
        checkEquals("\\Photos\\", fs.uncPathOf("/Photos", true), "one level down");
        checkEquals("\\Photos\\2014\\", fs.uncPathOf("/Photos/2014", true), "two levels down");
        checkEquals("\\Photos\\2014\\book.pdf",
                fs.uncPathOf("/Photos/2014/book.pdf", false), "a file two levels down");
        checkEquals("\\a\\b\\c.txt", fs.uncPathOf("a/b/c.txt", false),
                "no segment is dropped from a deep path");
        checkEquals("\\Photos\\", fs.uncPathOf("/Photos/", true),
                "a trailing slash in the path is harmless");

        // Without a share the root is the server itself, which is where its share list lives.
        SmbFileSystem shares = new SmbFileSystem("NAS", "127.0.0.1", 0, "", "", "reader", "x",
                false, null, 20000, 45000);
        check(!shares.hasShare(), "no share configured");
        checkEquals("smb://127.0.0.1", shares.getDisplayRoot(), "server display root");
        checkEquals("\\", shares.uncPathOf("/", true), "the server root resolves");

        // A non-standard port has to survive into the address the user is shown.
        SmbFileSystem ported = new SmbFileSystem("NAS", "nas.local", 4450, "books", "", "reader",
                "x", false, null, 20000, 45000);
        checkEquals("smb://nas.local:4450/books", ported.getDisplayRoot(), "custom port kept");
        checkEquals("\\Photos\\", ported.uncPathOf("/Photos", true), "a custom port still walks");

        // Dialect: the default has to reach SMB3, an unknown name must not be a failure, and
        // the name is accepted whatever case it arrives in.
        checkEquals("SMB311", SmbFileSystem.DEFAULT_DIALECT, "the default dialect reaches SMB3");
        checkEquals("SMB311", fs.getDialect(), "the default is what gets offered");
        checkEquals("SMB300", new SmbFileSystem("N", "h", 0, "s", "", "u", "p", false, "smb300",
                1, 1).getDialect(), "a dialect name is case insensitive");
        checkEquals("SMB311", new SmbFileSystem("N", "h", 0, "s", "", "u", "p", false, "SMB9",
                1, 1).getDialect(), "an unknown dialect falls back to the default");
        checkEquals("SMB1", new SmbFileSystem("N", "h", 0, "s", "", "u", "p", false, "SMB1",
                1, 1).getDialect(), "SMB1 can still be asked for by hand");

        // Total space is honestly unknown for SMB; asking for free space here would be a
        // network call to an address that does not exist.
        checkEquals(-1L, fs.getTotalSpace(), "smb total space is reported as unknown");

        // The connection screen and the back end judge a dialect by the same rule.
        check(SmbFileSystem.isKnownDialect(" smb302 "), "a dialect is known in any case");
        check(!SmbFileSystem.isKnownDialect("SMB9"), "an unknown dialect is not known");
        check(!SmbFileSystem.isKnownDialect(null), "no dialect is not a known one");

        try {
            new SmbFileSystem("N", "   ", 0, "s", "", "u", "p", false, null, 1, 1);
            check(false, "an empty host should be refused");
        } catch (IOException expected) {
            check(true, "an empty host is refused");
        }

        // What people paste into the server field: a URL prefix or a UNC path's backslashes.
        SmbFileSystem pasted = new SmbFileSystem("NAS", " smb://nas.local/ ", 0, "\\books\\", "",
                "reader", "x", false, null, 20000, 45000);
        checkEquals("smb://nas.local/books", pasted.getDisplayRoot(), "an smb:// prefix is dropped");
        checkEquals("smb://nas.local", new SmbFileSystem("NAS", "\\\\nas.local", 0, "", "",
                "reader", "x", false, null, 1, 1).getDisplayRoot(), "UNC backslashes are dropped");
        checkEquals(pasted.getDisplayRoot(), SmbFileSystem.referenceOf("smb://nas.local", 0, "books"),
                "the reference follows the same cleaning as the back end");

        // A path, a port or URL syntax in the wrong field is refused rather than mangled: a share
        // of "Photos/2014" used to become "Photos2014" without a word.
        check(!SmbFileSystem.isValidShare("Photos/2014"), "a folder in the share field is refused");
        check(!SmbFileSystem.isValidShare("My#Books"), "a # in the share is refused");
        check(SmbFileSystem.isValidShare("My Books"), "a space in the share is fine");
        check(SmbFileSystem.isValidShare(""), "an empty share lists the shares");
        check(!SmbFileSystem.isValidHost("nas.local:4450"), "a port in the host field is refused");
        check(!SmbFileSystem.isValidHost(SmbFileSystem.cleanHost("\\\\nas\\books")),
                "a pasted UNC path with a share is refused");
        try {
            new SmbFileSystem("N", "nas.local", 0, "Photos/2014", "", "u", "p", false, null, 1, 1);
            check(false, "a share with a separator should be refused");
        } catch (IOException expected) {
            check(true, "a share with a separator is refused");
        }

        // Closing is final: a closed share must not quietly build a new connection that nothing
        // would ever close again.
        fs.close();
        try {
            fs.uncPathOf("/Photos", true);
            check(false, "a closed share should not reconnect");
        } catch (IOException expected) {
            check(true, "a closed share does not reconnect");
        }
        shares.close();
        ported.close();
        pasted.close();
    }

    private static void testCrossBackendCopy(String base) throws Exception {
        section("cross back end transfers");
        File root = Files.createTempDir("davtest-cross");
        LocalFileSystem local = new LocalFileSystem(root, "Local", "storage");
        WebDavFileSystem remote = newFs(base);

        local.mkdir("/upload");
        local.mkdir("/upload/sub");
        local.writeFile("/upload/a.txt", new ByteArrayInputStream("A".getBytes("UTF-8")), 1, null);
        local.writeFile("/upload/sub/b.txt", new ByteArrayInputStream("BB".getBytes("UTF-8")), 2, null);

        long copied = 0;
        List<Entry> entries = local.list("/upload", true);
        for (Entry entry : entries) {
            copied += FileOps.copy(local, entry, remote, "/from-local/" + entry.name, null);
        }
        check(copied >= 3, "bytes copied across back ends: " + copied);
        check(remote.exists("/from-local/a.txt"), "file landed on the server");
        check(remote.exists("/from-local/sub/b.txt"), "nested folder landed on the server");

        Entry remoteFolder = remote.stat("/from-local");
        FileOps.copy(remote, remoteFolder, local, "/downloaded", null);
        check(local.exists("/downloaded/a.txt"), "folder copied back down");
        check(local.exists("/downloaded/sub/b.txt"), "nested file copied back down");

        Entry remoteFile = remote.stat("/from-local/a.txt");
        FileOps.move(remote, remoteFile, local, "/moved-a.txt", null);
        check(local.exists("/moved-a.txt"), "move across back ends arrives");
        check(!remote.exists("/from-local/a.txt"), "move across back ends removes the source");

        // Same-backend move must use MOVE rather than a re-upload.
        remote.mkdir("/mv");
        remote.writeFile("/mv/one.txt", new ByteArrayInputStream("1".getBytes("UTF-8")), 1, null);
        Entry mvOne = remote.stat("/mv/one.txt");
        FileOps.move(remote, mvOne, remote, "/mv/two.txt", null);
        check(remote.exists("/mv/two.txt") && !remote.exists("/mv/one.txt"), "server side MOVE worked");

        checkEquals("photo.jpg", FileOps.uniqueTargetName(remote, "/mv", "photo.jpg"),
                "a free name is used unchanged");
        remote.writeFile("/mv/photo.jpg", new ByteArrayInputStream("p".getBytes("UTF-8")), 1, null);
        checkEquals("photo (2).jpg", FileOps.uniqueTargetName(remote, "/mv", "photo.jpg"),
                "unique name chosen when the plain name is taken");

        remote.delete("/from-local");
        remote.delete("/mv");
    }

    /**
     * A download of a file bigger than the in-memory cap.
     *
     * <p>This is the case that made the app unusable for large books: the copy path used to read
     * the whole remote file through {@code openInput} before writing a single byte, so a 100 MB
     * PDF died at 8 MB with "the listing ... is larger than 8 MB". The stream target on the
     * local side is what fixes it, and this test fails if that path is ever removed.</p>
     *
     * <p>The harness serves the resource as a generated stream, so nothing on either side ever
     * holds the whole file - only a real stream gets through.</p>
     */
    private static void testLargeDownload(String base) throws Exception {
        section("large download");
        File root = Files.createTempDir("davtest-large");
        LocalFileSystem local = new LocalFileSystem(root, "Local", "storage");
        WebDavFileSystem remote = newFs(base);
        DavServer server = serverFor(base);

        int size = 9 * 1024 * 1024 + 4096;   // comfortably past the 8 MB cap
        int seed = 7;
        // The generator writes this fixed-width line before every 64 byte block:
        //   "<size>\n<size>\n<offset as 10 hex digits>\n"
        int header = String.valueOf(size).length() * 2 + 10 + 3;
        byte[] headerBytes = generatedHeader(size, 0);
        long expected = (long) header * (size / 64) + size;
        remote.mkdir("/huge");
        server.generate("/huge/stream.bin", size, seed);

        Entry entry = remote.stat("/huge/stream.bin");
        checkEquals(expected, entry.size, "the streamed resource reports its full size");

        long[] progress = new long[1];
        long written = FileOps.copy(remote, entry, local, "/book.pdf", new TransferListener() {
            @Override
            public boolean onProgress(long transferred, long total) {
                progress[0] = transferred;
                return true;
            }
        });
        checkEquals(expected, written, "every byte is accounted for");
        checkEquals(expected, progress[0], "progress reached the full size");

        File landed = new File(root, "book.pdf");
        check(landed.isFile(), "the file arrived on local storage");
        checkEquals(expected, landed.length(), "the local file has the whole payload");
        check(patternMatches(landed, size, seed), "the payload survived the trip byte for byte");

        // A cancelled transfer must not leave a file that looks complete.
        final boolean[] cut = new boolean[1];
        try {
            FileOps.copy(remote, entry, local, "/cut.pdf", new TransferListener() {
                @Override
                public boolean onProgress(long transferred, long total) {
                    cut[0] = true;
                    return false; // stop in the middle of the body
                }
            });
            check(false, "a cancelled download reports a failure");
        } catch (IOException expectedFailure) {
            check(cut[0], "the transfer really was cancelled mid-stream");
        }
        check(!new File(root, "cut.pdf").exists(), "no partial file is left behind");

        remote.delete("/huge");
        local.delete("/book.pdf");
    }

    /**
     * What the streaming endpoint serves: a line header before every 64 byte block.
     *
     * <p>The three lines are the payload size twice and the block offset in hex, so the client
     * can tell a truncated stream from a complete one.</p>
     */
    private static byte[] generatedHeader(int size, int offset) {
        String header = size + "\n" + size + "\n"
                + String.format(Locale.US, "%010x", offset) + "\n";
        try {
            return header.getBytes("UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e); // UTF-8 always exists
        }
    }

    /** Recomputes what the streaming endpoint produced and compares it with the local file. */
    private static boolean patternMatches(File file, int size, int seed) throws IOException {
        int header = generatedHeader(size, 0).length;
        InputStream in = new FileInputStream(file);
        try {
            byte[] buffer = new byte[64 * 1024];
            long position = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                for (int i = 0; i < read; i++) {
                    long block = position / (header + 64);
                    int inBlock = (int) (position % (header + 64));
                    byte expected;
                    if (inBlock < header) {
                        expected = generatedHeader(size, (int) block * 64)[inBlock];
                    } else {
                        int offset = inBlock - header;
                        expected = (byte) (((block * 64 + offset) * seed + 11) & 0xFF);
                    }
                    if (buffer[i] != expected) {
                        return false;
                    }
                    position++;
                }
            }
            return position == (long) header * (size / 64) + size;
        } finally {
            in.close();
        }
    }

    private static void testZip() throws Exception {
        section("zip");
        File root = Files.createTempDir("davtest-zip");
        LocalFileSystem fs = new LocalFileSystem(root, "Local", "storage");
        fs.mkdir("/src");
        fs.writeFile("/src/one.txt", new ByteArrayInputStream("first".getBytes("UTF-8")), 5, null);
        fs.writeFile("/src/two.txt", new ByteArrayInputStream("second".getBytes("UTF-8")), 6, null);

        List<Entry> entries = fs.list("/src", true);
        long written = ZipUtil.zip(fs, entries, "/bundle.zip", "bundle.zip", null);
        check(written > 0, "zip bytes written: " + written);
        check(fs.exists("/bundle.zip"), "zip file created");

        Map<String, String> contents = new HashMap<>();
        ZipInputStream zip = new ZipInputStream(new FileInputStream(
                ((LocalFileSystem) fs).toFile("/bundle.zip")));
        ZipEntry entry;
        while ((entry = zip.getNextEntry()) != null) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[1024];
            int read;
            while ((read = zip.read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
            }
            contents.put(entry.getName(), new String(buffer.toByteArray(), "UTF-8"));
        }
        zip.close();
        checkEquals("first", contents.get("one.txt"), "zip entry contents");
        checkEquals("second", contents.get("two.txt"), "second zip entry contents");
    }

    private static void testMisc() {
        section("misc");
        checkEquals("holiday (2).jpg", JvmNames.uniqueName("holiday.jpg", new JvmNames.Exists() {
            @Override
            public boolean exists(String name) {
                return "holiday.jpg".equals(name);
            }
        }), "unique name numbering");

        checkEquals("/a/b/c", JvmNames.join("/a/b", "c"), "join");
        checkEquals("/a/b", JvmNames.parent("/a/b/c.txt"), "parent");
        checkEquals("c.txt", JvmNames.name("/a/b/c.txt"), "name");
        checkEquals("/", JvmNames.parent("/top.txt"), "parent of a top level file");

        checkEquals("image/png", MimeUtil.forName("shot.PNG"), "mime from upper case extension");
        check(MimeUtil.isTextLike("text/plain", "x"), "text mime detected");
        check(MimeUtil.isTextLike(null, "notes.md"), "text detected by extension");
        check(!MimeUtil.isTextLike("image/jpeg", "x.jpg"), "image is not text");
        checkEquals("application/octet-stream", MimeUtil.forName("mystery"), "unknown type fallback");

        check(com.dsh.inkfiles.core.Format.bytes(1536).startsWith("1.5"), "size formatting");
        checkEquals("", com.dsh.inkfiles.core.Format.dateTime(-1), "unknown date formats empty");
    }

    /**
     * The connection file: one format for export and import, so what the app writes is what it
     * reads. These checks are why the format is plain Java and not something only a device could
     * exercise - a round trip that quietly loses the password would otherwise be found by a user.
     */
    private static void testConnectionFile() {
        section("connection file");

        ServerConfig one = new ServerConfig();
        one.name = "my server";
        one.url = "https://dav.example.com/remote.php/dav/files/name";
        one.username = "name";
        one.password = "p=a#ss word";
        one.anonymous = false;
        one.allowSelfSigned = true;
        one.readOnly = true;
        one.legacyTls = true;

        ServerConfig two = new ServerConfig();
        two.url = "http://dav.example.net/dav";
        two.anonymous = true;

        List<ServerConfig> before = new ArrayList<>();
        before.add(one);
        before.add(two);
        ConnectionFile.Parsed roundTrip = ConnectionFile.read(ConnectionFile.write(before));
        checkEquals(2, roundTrip.servers.size(), "round trip keeps both connections");
        check(roundTrip.problems.isEmpty(), "round trip reports no problems: " + roundTrip.problems);
        if (roundTrip.servers.size() == 2) {
            ServerConfig first = roundTrip.servers.get(0);
            checkEquals("my server", first.name, "name survives");
            checkEquals(one.url, first.url, "url survives");
            checkEquals("name", first.username, "user name survives");
            checkEquals("p=a#ss word", first.password, "a password with = and # survives");
            check(!first.anonymous, "anonymous stays false");
            check(first.allowSelfSigned, "self-signed stays true");
            check(first.readOnly, "read-only stays true");
            check(first.legacyTls, "legacy TLS stays true");
            ServerConfig second = roundTrip.servers.get(1);
            check(second.anonymous, "anonymous stays true");
            check(!second.readOnly, "an unset flag reads back as false");
            checkEquals("dav.example.net", ServerConfig.hostOf(second.url), "host of the second url");
        }

        // What a person writes by hand: a comment, one server, only the fields that matter.
        ConnectionFile.Parsed minimal = ConnectionFile.read(
                "# my servers\n"
                + "url = https://dav.example.org/remote.php/dav/files/me\n"
                + "user = me\n"
                + "pass = hunter2\n");
        checkEquals(1, minimal.servers.size(), "a block without a heading parses");
        check(minimal.problems.isEmpty(), "a minimal file reports no problems");
        if (minimal.servers.size() == 1) {
            checkEquals("me", minimal.servers.get(0).username, "user is an accepted alias");
            checkEquals("hunter2", minimal.servers.get(0).password, "pass is an accepted alias");
            check(!minimal.servers.get(0).readOnly, "an omitted flag defaults to false");
        }

        // Windows line endings and a byte order mark, which is what an editor on a PC produces.
        ConnectionFile.Parsed windows = ConnectionFile.read(
                "\ufeff[connection]\r\n"
                + "url = https://dav.example.org/a\r\n"
                + "readonly = yes\r\n");
        checkEquals(1, windows.servers.size(), "CRLF and a BOM parse");
        check(windows.problems.isEmpty(), "CRLF and a BOM report no problems: " + windows.problems);
        if (windows.servers.size() == 1) {
            check(windows.servers.get(0).readOnly, "yes counts as true");
        }

        ConnectionFile.Parsed broken = ConnectionFile.read(
                "[connection]\n"
                + "name = no address here\n"
                + "\n"
                + "[connection]\n"
                + "url = https://dav.example.org/b\n"
                + "colour = blue\n"
                + "readonly = perhaps\n");
        checkEquals(1, broken.servers.size(), "a block without a url is skipped");
        checkEquals(1, broken.skipped, "the skipped block is counted");
        checkEquals(3, broken.problems.size(), "three problems are reported: " + broken.problems);
        check(broken.problems.contains("line 6: unknown field \"colour\""),
                "an unknown field names its line: " + broken.problems);
        check(!broken.servers.isEmpty() && !broken.servers.get(0).readOnly,
                "an unusable yes/no value leaves the flag off");

        checkEquals(0, ConnectionFile.read("").servers.size(), "an empty file yields nothing");
        checkEquals(0, ConnectionFile.read("# only a comment\n").servers.size(),
                "a comment-only file yields nothing");

        // A field the writer never emits is still accepted on the way in, so a hand-written file
        // does not have to guess the exact spelling of a heading.
        checkEquals(1, ConnectionFile.read("[CONNECTION]\nurl = https://dav.example.org/c\n")
                .servers.size(), "the heading is case insensitive");
    }

    private static void put(DavClient client, String path, String body) throws Exception {
        client.put(path, body.getBytes("UTF-8"), "text/plain");
    }

    /**
     * An SMB share has to travel in and out of the connection file as faithfully as a
     * collection does, and the address a saved connection reports has to be the same one the
     * back end calls itself - that string is how the browser finds the connection again.
     */
    private static void testSmbConnections() {
        section("smb connections");

        ServerConfig nas = ServerConfig.smb("Books", "nas.local", "books", "reader", "secret");
        nas.domain = "WORKGROUP";
        nas.dialect = "SMB302";
        nas.port = 4450;
        nas.readOnly = true;

        List<ServerConfig> one = new ArrayList<>();
        one.add(nas);
        String text = ConnectionFile.write(one);
        check(text.contains("type = smb"), "an SMB connection is written as smb");
        check(text.contains("host = nas.local"), "the host is written");
        check(text.contains("share = books"), "the share is written");
        check(text.contains("port = 4450"), "the port is written");

        ConnectionFile.Parsed parsed = ConnectionFile.read(text);
        checkEquals(1, parsed.servers.size(), "the SMB connection reads back");
        check(parsed.problems.isEmpty(), "a written SMB file has no problems: " + parsed.problems);
        ServerConfig back = parsed.servers.get(0);
        check(back.isSmb(), "the type survives");
        checkEquals("nas.local", back.host, "the host survives");
        checkEquals("books", back.share, "the share survives");
        checkEquals(4450, back.port, "the port survives");
        checkEquals("WORKGROUP", back.domain, "the domain survives");
        checkEquals("SMB302", back.dialect, "the dialect survives");
        check(back.readOnly, "read only survives");
        checkEquals("smb://nas.local:4450/books", back.reference(), "the reference is the SMB address");
        checkEquals(text, ConnectionFile.write(parsed.servers), "write -> read -> write is stable");

        // A file exported before SMB existed carries no type line, and must still import.
        ConnectionFile.Parsed older = ConnectionFile.read(
                "[connection]\nurl = https://cloud.example.com/dav\nusername = bob\n");
        checkEquals(1, older.servers.size(), "an older file still imports");
        check(older.servers.get(0).isWebDav(), "a connection with no type is WebDAV");
        checkEquals("https://cloud.example.com/dav", older.servers.get(0).url, "the old url survives");

        // A block filled in by hand, using the aliases the header documents.
        ConnectionFile.Parsed hand = ConnectionFile.read(
                "[connection]\ntype = smb\nserver = 127.0.0.1\nshare = media\nworkgroup = HOME\n");
        check(hand.problems.isEmpty(), "a hand written SMB block parses: " + hand.problems);
        checkEquals(1, hand.servers.size(), "the hand written connection is accepted");
        checkEquals("127.0.0.1", hand.servers.get(0).host, "server is an alias for host");
        checkEquals("HOME", hand.servers.get(0).domain, "workgroup is an alias for domain");

        // An SMB block with nowhere to connect is skipped rather than imported broken.
        ConnectionFile.Parsed broken = ConnectionFile.read("[connection]\ntype = smb\nshare = media\n");
        checkEquals(0, broken.servers.size(), "an SMB block with no host is skipped");
        checkEquals(1, broken.skipped, "and it is counted as skipped");

        // A port that is not a number is reported, not silently turned into something else.
        ConnectionFile.Parsed badPort = ConnectionFile.read(
                "[connection]\ntype = smb\nhost = nas\nport = soon\n");
        check(!badPort.problems.isEmpty(), "a bad port is reported");
        checkEquals(1, badPort.servers.size(), "the rest of the block still imports");
        checkEquals(0, badPort.servers.get(0).port, "a bad port falls back to the default");

        try {
            SmbFileSystem fs = new SmbFileSystem("Books", "nas.local", 4450, "books", "WORKGROUP",
                    "reader", "secret", false, "SMB302", 20000, 45000);
            checkEquals(nas.reference(), fs.getDisplayRoot(),
                    "the saved reference is the address the back end reports");
            checkEquals(nas.reference(), fs.getReference(),
                    "the back end's reference is the saved connection's");
            fs.close();
        } catch (IOException e) {
            check(false, "building an SMB back end should not need a server: " + e);
        }
    }

    /**
     * AES-CMAC: the one JCE service Android does not provide, and the one SMB3 signs with.
     *
     * <p>Checked against the RFC 4493 vectors on purpose. A wrong CMAC does not fail loudly - it
     * produces a well formed signature over the wrong bytes, and the server then refuses every
     * message after the first, which reads like a protocol fault rather than a crypto one.</p>
     */
    private static void testAesCmac() throws Exception {
        section("AES-CMAC");
        byte[] key = bytesOf("2b7e151628aed2a6abf7158809cf4f3c");
        Mac mac = Mac.getInstance("AESCMAC", new jcifs.util.AesCmacProvider());

        mac.init(new SecretKeySpec(key, "AES"));
        checkEquals("bb1d6929e95937287fa37d129b756746", hexOf(mac.doFinal(new byte[0])),
                "RFC 4493: the empty message");

        mac.init(new SecretKeySpec(key, "AES"));
        mac.update(bytesOf("6bc1bee22e409f96e93d7e117393172a"));
        checkEquals("070a16b46b4d4144f79bdd9dd04a287c", hexOf(mac.doFinal()),
                "RFC 4493: one block");

        // Two signatures in a row with no init in between. The platform's own Macs reset on
        // doFinal, and jcifs-ng signs one message after another relying on exactly that, so a
        // second signature over the same bytes has to equal the first.
        mac.init(new SecretKeySpec(key, "AES"));
        mac.update(bytesOf("6bc1bee22e409f96e93d7e117393172a"));
        String first = hexOf(mac.doFinal());
        mac.update(bytesOf("6bc1bee22e409f96e93d7e117393172a"));
        checkEquals(first, hexOf(mac.doFinal()), "a second signature matches the first");

        checkEquals(16, mac.getMacLength(), "SMB signing uses the full length CMAC");
    }

    private static byte[] bytesOf(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String hexOf(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            String one = Integer.toHexString(b & 0xff);
            if (one.length() == 1) {
                sb.append('0');
            }
            sb.append(one);
        }
        return sb.toString();
    }

    /**
     * The legacy TLS fallback: a server whose modern handshake fails must be retried with the
     * TLS 1.0 era settings, and the client has to remember that it did so.
     *
     * <p>A real TLS 1.0-only server cannot be stood up here, so this drives the retry logic
     * through the transport factory seam: the "modern" transport fails the handshake, the
     * "legacy" one answers normally. The actual protocol negotiation lives in
     * {@code SslCompat} and is exercised by the device, not by this harness.</p>
     */
    private static void testTlsFallback(final String base) throws Exception {
        section("legacy TLS fallback");
        DavClient.setTransportFactory(new DavClient.TransportFactory() {
            @Override
            public Transport create(String userAgent, String authorization, boolean allowSelfSigned,
                                    boolean legacyTls) {
                if (!legacyTls) {
                    return new FailingTransport();
                }
                return newTransport(base, true);
            }
        });
        try {
            DavClient client = new DavClient(base, "user", "pass", 5000, 5000);
            byte[] listing = client.propFind("/", "0");
            check(listing.length > 0, "request succeeded after the TLS handshake fallback");
            check(client.isLegacyTls(), "client reports that it switched to legacy TLS");

            // A client told up front to use legacy TLS must not need a fallback at all.
            DavClient direct = new DavClient(base, "user", "pass", 5000, 5000)
                    .withLegacyTls(true);
            check(direct.propFind("/", "0").length > 0, "explicit legacy TLS works without retry");
            check(direct.isLegacyTls(), "explicit legacy TLS stays set");

            // A plain network error must still be reported when there is nothing to fall back to.
            DavClient broken = new DavClient("http://127.0.0.1:1/nope", null, "", 1500, 1500);
            try {
                broken.propFind("/", "0");
                check(false, "an unreachable server should still fail");
            } catch (IOException expected) {
                check(true, "unreachable server still reported: " + expected.getClass().getSimpleName());
            }
        } finally {
            DavClient.setTransportFactory(null);
        }
    }

    /**
     * The connection report the "Test connection" button now shows: metadata about the server
     * plus a listing summary. The TLS fields are populated by the Android transport, so this
     * checks the parts the protocol layer owns.
     */
    private static void testConnectReport(String base) throws Exception {
        section("connection report");
        DavClient client = newClient(base);
        client.mkcol("/report-dir");
        put(client, "/report-file.txt", "x");

        WebDavFileSystem fs = newFs(base);
        WebDavFileSystem.ConnectReport report = fs.connectAndReport();
        check(report.url != null && report.url.contains("127.0.0.1"), "report carries the URL: " + report.url);
        check(!report.legacyTls, "report says a modern connection was used");
        check(report.davHeader != null && report.davHeader.contains("1"),
                "report carries the DAV class header: " + report.davHeader);
        check(report.allowedMethods != null && report.allowedMethods.contains("PROPFIND"),
                "report carries the allowed methods: " + report.allowedMethods);
        check(report.itemCount >= 2, "report counted the root entries: " + report.itemCount);
        check(report.folderCount >= 1, "report counted folders: " + report.folderCount);
        check(report.fileCount >= 1, "report counted files: " + report.fileCount);

        // A wrong password must fail the report rather than returning something half-filled.
        try {
            new WebDavFileSystem("Test", base, "user", "wrong", false, 5000, 5000, newTransport(base))
                    .connectAndReport();
            check(false, "a wrong password should fail the report");
        } catch (DavException e) {
            check(e.isAuthError(), "wrong password reported as an auth error: " + e.getStatusCode());
        }
        fs.delete("/report-dir");
        fs.delete("/report-file.txt");
    }

    /** Transport whose very first request fails the way a refused TLS handshake does. */    private static final class FailingTransport implements Transport {
        @Override
        public Call open(String method, String url) throws IOException {
            throw new javax.net.ssl.SSLException(
                    "SSL handshake aborted: ssl=0x0: Failure in SSL library, usually a protocol error "
                            + "(SSL routines:SSL23_GET_SERVER_HELLO:unsupported protocol)");
        }

        @Override
        public boolean isLegacyTls() {
            return false;
        }
    }

    // ============================================================ test doubles

    /** Small helper namespace so the test does not need java.nio.file (API 19 style code). */
    static final class Files {
        static File createTempDir(String prefix) throws IOException {
            File dir = File.createTempFile(prefix, "");
            if (!dir.delete() || !dir.mkdirs()) {
                throw new IOException("cannot create temp dir");
            }
            return dir;
        }
    }

    /**
     * A WebDAV server with just enough behaviour to be a fair counterpart: PROPFIND with
     * Depth 1, GET/PUT/DELETE/MKCOL/MOVE/COPY, Basic auth, chunked uploads, and a quota.
     */
    static final class DavServer {

        private final Map<String, byte[]> files = Collections.synchronizedMap(new TreeMap<String, byte[]>());
        private final Map<String, Long> modified = Collections.synchronizedMap(new TreeMap<String, Long>());
        private HttpServer server;
        private int port;
        private int requestedPort;

        /** @param port fixed port for external clients (0 picks a free one) */
        void start(int port) throws IOException {
            this.requestedPort = port;
            files.put("/", new byte[0]);
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
            this.port = server.getAddress().getPort();
            // The client's base URL carries the path prefix, so the handler sees it too.
            server.createContext("/dav/root", new Handler());
            server.setExecutor(null);
            server.start();
        }

        void start() throws IOException {
            start(0);
        }

        int port() {
            return port;
        }

        void stop() {
            server.stop(0);
        }

        long sizeOf(String path) {
            byte[] data = files.get(path);
            return data == null ? -1 : data.length;
        }

        private String strip(HttpExchange exchange) {
            String path = exchange.getRequestURI().getRawPath();
            String prefix = "/dav/root";
            if (path.startsWith(prefix)) {
                path = path.substring(prefix.length());
            }
            if (path.isEmpty()) {
                path = "/";
            }
            try {
                path = URLDecoder.decode(path, "UTF-8");
            } catch (Exception ignored) {
                // leave as is
            }
            return path;
        }

        private final class Handler implements HttpHandler {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                String method = exchange.getRequestMethod();
                String path = strip(exchange);
                try {
                    String auth = exchange.getRequestHeaders().getFirst("Authorization");
                    String expected = "Basic " + Base64.encode("user:pass".getBytes());
                    if (!expected.equals(auth)) {
                        exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"test\"");
                        send(exchange, 401, "text/plain", new byte[0]);
                        return;
                    }
                    if ("OPTIONS".equals(method)) {
                        Headers headers = exchange.getResponseHeaders();
                        headers.add("Allow", "OPTIONS,GET,HEAD,PUT,DELETE,PROPFIND,MKCOL,MOVE,COPY");
                        headers.add("DAV", "1,2");
                        send(exchange, 200, "text/plain", new byte[0]);
                    } else if ("PROPFIND".equals(method)) {
                        propfind(exchange, path);
                    } else if ("GET".equals(method) || "HEAD".equals(method)) {
                        get(exchange, path, "HEAD".equals(method));
                    } else if ("PUT".equals(method)) {
                        put(exchange, path);
                    } else if ("DELETE".equals(method)) {
                        delete(exchange, path);
                    } else if ("MKCOL".equals(method)) {
                        mkcol(exchange, path);
                    } else if ("MOVE".equals(method) || "COPY".equals(method)) {
                        moveOrCopy(exchange, path, "COPY".equals(method));
                    } else {
                        send(exchange, 405, "text/plain", new byte[0]);
                    }
                } catch (Exception e) {
                    byte[] message = ("server error: " + e).getBytes("UTF-8");
                    send(exchange, 500, "text/plain", message);
                } finally {
                    exchange.close();
                }
            }
        }

        private void propfind(HttpExchange exchange, String path) throws IOException {            boolean isCollection = files.containsKey(path.endsWith("/") ? path : path + "/")
                    || "/".equals(path) || files.containsKey(path) && path.endsWith("/");
            byte[] data = files.get(path);
            if (data == null && !isCollection(path)) {
                send(exchange, 404, "text/plain", new byte[0]);
                return;
            }
            String depth = exchange.getRequestHeaders().getFirst("Depth");
            StringBuilder xml = new StringBuilder();
            xml.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
            xml.append("<D:multistatus xmlns:D=\"DAV:\">\n");
            appendResponse(xml, path, isCollection(path));
            if (!"0".equals(depth)) {
                String prefix = "/".equals(path) ? "/" : path + "/";
                for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                    String child = entry.getKey();
                    if (child.equals(path) || !child.startsWith(prefix)) {
                        continue;
                    }
                    String rest = child.substring(prefix.length());
                    if (rest.isEmpty() || rest.contains("/")) {
                        continue;
                    }
                    appendResponse(xml, child, false);
                }
                for (String collection : collectionsUnder(path)) {
                    appendResponse(xml, collection, true);
                }
            }
            xml.append("</D:multistatus>");
            byte[] body = xml.toString().getBytes("UTF-8");
            send(exchange, 207, "application/xml; charset=utf-8", body);
        }

        private List<String> collectionsUnder(String path) {
            String prefix = "/".equals(path) ? "/" : path + "/";
            List<String> out = new ArrayList<>();
            for (String key : files.keySet()) {
                if (!key.endsWith("/") || key.equals(path)) {
                    continue;
                }
                if (!key.startsWith(prefix)) {
                    continue;
                }
                String rest = key.substring(prefix.length());
                if (rest.isEmpty()) {
                    continue;
                }
                String name = rest.endsWith("/") ? rest.substring(0, rest.length() - 1) : rest;
                if (name.contains("/")) {
                    continue;
                }
                out.add(prefix + name);
            }
            Collections.sort(out);
            return out;
        }

        private boolean isCollection(String path) {
            if ("/".equals(path)) {
                return true;
            }
            return files.containsKey(path.endsWith("/") ? path : path + "/");
        }

        private void appendResponse(StringBuilder xml, String path, boolean collection) {
            String href = PathUtil.encode("/dav/root" + path);
            if (collection && !href.endsWith("/")) {
                href = href + "/";
            }
            xml.append(" <D:response>\n  <D:href>").append(href).append("</D:href>\n");
            xml.append("  <D:propstat>\n   <D:prop>\n");
            if (collection) {
                xml.append("    <D:resourcetype><D:collection/></D:resourcetype>\n");
            } else {
                xml.append("    <D:resourcetype/>\n");
                byte[] data = files.get(path);
                long length = generated.containsKey(path) ? generatedLength(generated.get(path))
                        : (data == null ? 0 : data.length);
                xml.append("    <D:getcontentlength>").append(length)
                        .append("</D:getcontentlength>\n");
                xml.append("    <D:getcontenttype>").append(mimeOf(path)).append("</D:getcontenttype>\n");
                xml.append("    <D:getetag>\"").append(path.hashCode()).append("\"</D:getetag>\n");
            }
            Long stamp = modified.get(path);
            xml.append("    <D:getlastmodified>")
                    .append(httpDate(stamp == null ? System.currentTimeMillis() : stamp))
                    .append("</D:getlastmodified>\n");
            if ("/".equals(path)) {
                // The harness reports a quota on the root collection, like ownCloud does.
                xml.append("    <D:quota-available-bytes>1048576</D:quota-available-bytes>\n");
                xml.append("    <D:quota-used-bytes>4096</D:quota-used-bytes>\n");
            }
            xml.append("   </D:prop>\n   <D:status>HTTP/1.1 200 OK</D:status>\n  </D:propstat>\n </D:response>\n");
        }

        private String mimeOf(String path) {
            return MimeUtil.forName(JvmNames.name(path));
        }

        private String httpDate(long millis) {
            SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("GMT"));
            return format.format(new Date(millis));
        }

        /**
         * Resources this harness serves as a generated stream rather than as stored bytes.
         *
         * <p>Each value is {@code {size, seed}}, so a multi-megabyte payload exists in neither
         * side's heap - only a client that really streams can fetch one.</p>
         */
        private final Map<String, int[]> generated = new HashMap<>();

        /** Registers a path that is served as {@code size} generated bytes. */
        void generate(String path, int size, int seed) {
            files.put(path, new byte[0]);
            modified.put(path, System.currentTimeMillis());
            generated.put(path, new int[]{size, seed});
        }

        /** The declared length of a generated resource. */
        private long generatedLength(int[] spec) {
            int size = spec[0];
            return (long) lineHeader(size, 0).length * (size / 64) + size;
        }

        /** The fixed-width line header the streaming endpoint writes before each 64 byte block. */
        private byte[] lineHeader(int size, int offset) {
            StringBuilder header = new StringBuilder();
            header.append(size).append('\n').append(size).append('\n');
            header.append(String.format(Locale.US, "%010x", offset)).append('\n');
            try {
                return header.toString().getBytes("UTF-8");
            } catch (java.io.UnsupportedEncodingException e) {
                throw new IllegalStateException(e); // UTF-8 always exists
            }
        }

        private void get(HttpExchange exchange, String path, boolean headOnly) throws IOException {
            byte[] stored = files.get(path);
            int[] spec = generated.get(path);
            if (spec != null) {
                // Generated, so the whole body never exists in memory on this side either.
                // Content-Length is declared, so the client can frame the transfer and
                // confirm that it arrived whole.
                int size = spec[0];
                int seed = spec[1];
                byte[] prefix = lineHeader(size, 0);
                long total = (long) prefix.length * (size / 64) + size;
                exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, headOnly ? 0 : total);
                if (headOnly) {
                    return;
                }
                OutputStream out = new java.io.BufferedOutputStream(exchange.getResponseBody(), 64 * 1024);
                byte[] line = new byte[prefix.length + 64];
                int done = 0;
                while (done + 64 <= size) {
                    System.arraycopy(lineHeader(size, done), 0, line, 0, prefix.length);
                    for (int i = 0; i < 64; i++) {
                        line[prefix.length + i] = (byte) (((done + i) * seed + 11) & 0xFF);
                    }
                    out.write(line);
                    done += 64;
                }
                out.flush();
                return;
            }
            byte[] data = stored;
            if (data == null) {
                if (isCollection(path)) {
                    // A minimal HTML listing, like many servers return for a collection.
                    byte[] html = "<html><body>collection</body></html>".getBytes("UTF-8");
                    send(exchange, 200, "text/html", headOnly ? new byte[0] : html);
                    return;
                }
                send(exchange, 404, "text/plain", new byte[0]);
                return;
            }
            exchange.getResponseHeaders().add("ETag", "\"" + path.hashCode() + "\"");
            send(exchange, 200, mimeOf(path), headOnly ? new byte[0] : data);
        }

        private void put(HttpExchange exchange, String path) throws IOException {
            byte[] body = readAll(exchange.getRequestBody());
            files.put(path, body);
            modified.put(path, System.currentTimeMillis());
            send(exchange, 201, "text/plain", new byte[0]);
        }

        private void delete(HttpExchange exchange, String path) throws IOException {
            if (!files.containsKey(path) && !isCollection(path)) {
                send(exchange, 404, "text/plain", new byte[0]);
                return;
            }
            String prefix = "/".equals(path) ? "/" : path + "/";
            List<String> doomed = new ArrayList<>();
            for (String key : files.keySet()) {
                if (key.equals(path) || key.startsWith(prefix)) {
                    doomed.add(key);
                }
            }
            for (String key : doomed) {
                files.remove(key);
            }
            send(exchange, 204, "text/plain", new byte[0]);
        }

        private void mkcol(HttpExchange exchange, String path) throws IOException {
            if (isCollection(path)) {
                send(exchange, 405, "text/plain", new byte[0]);
                return;
            }
            String parent = JvmNames.parent(path);
            if (!isCollection(parent)) {
                send(exchange, 409, "text/plain", new byte[0]);
                return;
            }
            files.put(path.endsWith("/") ? path : path + "/", new byte[0]);
            modified.put(path, System.currentTimeMillis());
            send(exchange, 201, "text/plain", new byte[0]);
        }

        private void moveOrCopy(HttpExchange exchange, String from, boolean copy) throws IOException {
            String destination = exchange.getRequestHeaders().getFirst("Destination");
            if (destination == null) {
                send(exchange, 400, "text/plain", new byte[0]);
                return;
            }
            String target = destination;
            int scheme = target.indexOf("://");
            if (scheme >= 0) {
                int slash = target.indexOf('/', scheme + 3);
                target = slash < 0 ? "/" : target.substring(slash);
            }
            if (target.startsWith("/dav/root")) {
                target = target.substring("/dav/root".length());
            }
            target = URLDecoder.decode(target, "UTF-8");
            if ("F".equals(exchange.getRequestHeaders().getFirst("Overwrite"))
                    && (files.containsKey(target) || isCollection(target))) {
                send(exchange, 412, "text/plain", new byte[0]);
                return;
            }
            if (!files.containsKey(from)) {
                if (isCollection(from)) {
                    // Copy or move a whole collection: recreate the tree.
                    String prefix = from + "/";
                    for (Map.Entry<String, byte[]> entry : new LinkedHashMap<>(files).entrySet()) {
                        String key = entry.getKey();
                        if (key.startsWith(prefix)) {
                            files.put(target + "/" + key.substring(prefix.length()), entry.getValue());
                        }
                    }
                    if (!copy) {
                        delete(exchange, from);
                    }
                    send(exchange, 201, "text/plain", new byte[0]);
                    return;
                }
                send(exchange, 404, "text/plain", new byte[0]);
                return;
            }
            files.put(target, files.get(from));
            modified.put(target, System.currentTimeMillis());
            if (!copy) {
                files.remove(from);
            }
            send(exchange, 201, "text/plain", new byte[0]);
        }

        private byte[] readAll(InputStream in) throws IOException {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = in.read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
            }
            return buffer.toByteArray();
        }

        private void send(HttpExchange exchange, int status, String contentType, byte[] body)
                throws IOException {
            exchange.getResponseHeaders().add("Content-Type", contentType);
            if (body.length == 0) {
                exchange.sendResponseHeaders(status, -1);
                return;
            }
            exchange.sendResponseHeaders(status, body.length);
            OutputStream out = exchange.getResponseBody();
            out.write(body);
            out.flush();
        }
    }
}
