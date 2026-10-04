/**
 * Starts the WebDAV test server on a fixed port and keeps it running, so the compatibility
 * probe (tools/probe-webdav.mjs) and other external clients can be pointed at it.
 *
 * usage: java -cp <test-classes> ServeDav [port]
 */
public final class ServeDav {

    public static void main(String[] args) throws Exception {
        final MiniDavTest.DavServer server = new MiniDavTest.DavServer();
        server.start(args.length > 0 ? Integer.parseInt(args[0]) : 0);
        System.out.println("serving WebDAV at http://127.0.0.1:" + server.port() + "/dav/root");
        System.out.println("credentials: user / pass");
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                server.stop();
            }
        }));
        Thread.sleep(Long.MAX_VALUE);
    }
}
