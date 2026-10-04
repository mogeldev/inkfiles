package com.dsh.inkfiles.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The text file that carries saved connections in and out of the app.
 *
 * <p>One format for both directions on purpose: whatever {@link #write} produces is exactly what
 * {@link #read} accepts, so a file can be exported, edited by hand and imported again. It is line
 * oriented rather than JSON because a password is allowed to contain quotes, backslashes and
 * braces, and because a person filling this in by hand should not have to match braces to add one
 * server.</p>
 *
 * <p>This class is plain Java - no Android types - so the round trip is covered by the JVM test
 * harness instead of only by a person with a device.</p>
 */
public final class ConnectionFile {

    /** Starts one connection. The name is a heading, not a value. */
    public static final String BLOCK = "[connection]";

    private static final String[] HEADER = {
        "# Inkfiles - saved connections",
        "#",
        "# This is the same file for export and import: what the app writes is what it reads.",
        "# Blank lines and lines starting with # are ignored. A connection starts at",
        "# [connection] and carries one \"key = value\" per line. A field that is left out",
        "# keeps its default. Spaces around the = are ignored, and the value runs to the end",
        "# of the line, so a password may contain = and #.",
        "#",
        "#   name        display name in the location list          (default: the server)",
        "#   type        webdav or smb                              (default: webdav)",
        "#",
        "# A WebDAV connection:",
        "#   url         full address of the collection             (required for webdav)",
        "#",
        "# An SMB connection:",
        "#   host        server name or address                     (required for smb)",
        "#   share       share to open; empty lists the shares      (default: empty)",
        "#   port        TCP port; 445 is the default               (default: 445)",
        "#   domain      Windows domain or workgroup                (default: empty)",
        "#   dialect     SMB1, SMB202, SMB210, SMB300, SMB302 or    (default: SMB311;",
        "#               SMB311 - the highest one is offered        the server picks lower)",
        "#",
        "# Both:",
        "#   username    user name                                  (default: empty)",
        "#   password    password                                   (default: empty)",
        "#   anonymous   true / false  connect without a user name  (default: false)",
        "#   selfsigned  true / false  accept a self-signed cert    (default: false, webdav)",
        "#   readonly    true / false  hide everything that writes  (default: false)",
        "#   legacytls   true / false  allow TLS 1.0 and 1.1        (default: false, webdav)",
        "#",
        "# Passwords sit in this file in clear text, the same way the app stores them. Keep it",
        "# somewhere you would keep a password. Ids are assigned on import and are not written.",
    };

    private ConnectionFile() {
    }

    /** What {@link #read} made of a file. */
    public static final class Parsed {
        public final List<ServerConfig> servers = new ArrayList<>();
        /** Lines that could not be understood, each naming its line number. */
        public final List<String> problems = new ArrayList<>();
        /** Blocks that had no url, so nothing could be opened from them. */
        public int skipped;

        public boolean hasServers() {
            return !servers.isEmpty();
        }
    }

    /** The file text for a list of connections, header comment included. */
    public static String write(List<ServerConfig> servers) {
        StringBuilder sb = new StringBuilder();
        for (String line : HEADER) {
            sb.append(line).append('\n');
        }
        for (ServerConfig server : servers) {
            sb.append('\n').append(BLOCK).append('\n');
            sb.append(field("name", server.name));
            sb.append(field("type", server.isSmb() ? ServerConfig.TYPE_SMB : ServerConfig.TYPE_WEBDAV));
            if (server.isSmb()) {
                sb.append(field("host", server.host));
                sb.append(field("share", server.share));
                sb.append(field("port", String.valueOf(server.port)));
                sb.append(field("domain", server.domain));
                sb.append(field("dialect", server.dialect));
            } else {
                sb.append(field("url", server.url));
                sb.append(field("selfsigned", server.allowSelfSigned));
                sb.append(field("legacytls", server.legacyTls));
            }
            sb.append(field("username", server.username));
            sb.append(field("password", server.password));
            sb.append(field("anonymous", server.anonymous));
            sb.append(field("readonly", server.readOnly));
        }
        return sb.toString();
    }

    /**
     * Reads a file back. Nothing is thrown for a line that makes no sense: the problems are
     * collected so the caller can show them and still import what did parse.
     */
    public static Parsed read(String text) {
        Parsed out = new Parsed();
        if (text == null) {
            out.problems.add("the file is empty");
            return out;
        }
        ServerConfig current = null;
        int startLine = 0;
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String line = lines[i];
            if (i == 0) {
                line = stripBom(line);
            }
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.equalsIgnoreCase(BLOCK)) {
                finish(out, current, startLine);
                current = new ServerConfig();
                startLine = lineNo;
                continue;
            }
            int equals = line.indexOf('=');
            if (equals < 0) {
                out.problems.add("line " + lineNo + ": expected \"key = value\"");
                continue;
            }
            if (current == null) {
                // A field before any heading: treat the file as a bare list of fields. This is
                // what a person writes when there is only one server.
                current = new ServerConfig();
                startLine = lineNo;
            }
            String key = line.substring(0, equals).trim().toLowerCase(Locale.US);
            String value = line.substring(equals + 1).trim();
            apply(current, key, value, lineNo, out);
        }
        finish(out, current, startLine);
        return out;
    }

    /** Stores the block that just ended, if it can be opened at all. */
    private static void finish(Parsed out, ServerConfig server, int startLine) {
        if (server == null) {
            return;
        }
        if (server.isValid()) {
            out.servers.add(server);
        } else {
            out.skipped++;
            out.problems.add("line " + startLine + ": no "
                    + (server.isSmb() ? "host" : "url") + ", so this connection was skipped");
        }
    }

    private static void apply(ServerConfig server, String key, String value, int lineNo, Parsed out) {
        if ("name".equals(key)) {
            server.name = value;
        } else if ("type".equals(key)) {
            server.type = ServerConfig.TYPE_SMB.equalsIgnoreCase(value.trim())
                    ? ServerConfig.TYPE_SMB : ServerConfig.TYPE_WEBDAV;
        } else if ("url".equals(key) || "address".equals(key)) {
            server.url = value;
        } else if ("host".equals(key) || "server".equals(key)) {
            server.host = value;
        } else if ("share".equals(key)) {
            server.share = value;
        } else if ("port".equals(key)) {
            server.port = number(value, lineNo, key, out);
        } else if ("domain".equals(key) || "workgroup".equals(key)) {
            server.domain = value;
        } else if ("dialect".equals(key) || "version".equals(key)) {
            server.dialect = value;
        } else if ("username".equals(key) || "user".equals(key)) {
            server.username = value;
        } else if ("password".equals(key) || "pass".equals(key)) {
            server.password = value;
        } else if ("anonymous".equals(key)) {
            server.anonymous = flag(value, lineNo, key, out);
        } else if ("selfsigned".equals(key) || "self-signed".equals(key)) {
            server.allowSelfSigned = flag(value, lineNo, key, out);
        } else if ("readonly".equals(key) || "read-only".equals(key)) {
            server.readOnly = flag(value, lineNo, key, out);
        } else if ("legacytls".equals(key) || "legacy-tls".equals(key)) {
            server.legacyTls = flag(value, lineNo, key, out);
        } else {
            out.problems.add("line " + lineNo + ": unknown field \"" + key + "\"");
        }
    }

    /**
     * true, yes, 1 and on mean true; false, no, 0, off and an empty value mean false. Anything
     * else is reported, but still counts as false, so a typo in a hand-written file is visible
     * instead of silently turning a setting on.
     */
    private static boolean flag(String value, int lineNo, String key, Parsed out) {
        String v = value.toLowerCase(Locale.US);
        if (v.equals("true") || v.equals("yes") || v.equals("1") || v.equals("on")) {
            return true;
        }
        if (v.isEmpty() || v.equals("false") || v.equals("no") || v.equals("0") || v.equals("off")) {
            return false;
        }
        out.problems.add("line " + lineNo + ": " + key + " is not a yes/no value (\"" + value + "\")");
        return false;
    }

    /**
     * A port, or 0 when the value makes no sense. Like {@link #flag}, a typo is reported rather
     * than quietly turned into a connection to the wrong port.
     */
    private static int number(String value, int lineNo, String key, Parsed out) {
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed < 0 || parsed > 65535) {
                out.problems.add("line " + lineNo + ": " + key + " is out of range (\"" + value + "\")");
                return 0;
            }
            return parsed;
        } catch (NumberFormatException e) {
            out.problems.add("line " + lineNo + ": " + key + " is not a number (\"" + value + "\")");
            return 0;
        }
    }

    private static String field(String key, String value) {
        return key + " = " + (value == null ? "" : value) + "\n";
    }

    private static String field(String key, boolean value) {
        return key + " = " + (value ? "true" : "false") + "\n";
    }

    /** An editor that saves UTF-8 with a byte order mark would otherwise break the first key. */
    private static String stripBom(String line) {
        return line.startsWith("\ufeff") ? line.substring(1) : line;
    }
}
