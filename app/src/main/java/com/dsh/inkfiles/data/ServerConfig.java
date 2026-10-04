package com.dsh.inkfiles.data;

import com.dsh.inkfiles.dav.DavClient;
import com.dsh.inkfiles.fs.SmbFileSystem;

/**
 * A saved connection: a WebDAV collection or an SMB share.
 *
 * <p>The two protocols share a row in the location list and the same name, user and password;
 * everything below that differs, so the fields are grouped by which protocol reads them. The
 * {@link #url} of a WebDAV connection and the {@link #host}/{@link #share} of an SMB one are
 * what {@link #reference()} turns into a single string, which is how "the server I was last in"
 * survives a restart without the rest of the app needing to know which protocol it is.</p>
 */
public class ServerConfig {

    public static final String TYPE_WEBDAV = "webdav";
    public static final String TYPE_SMB = "smb";

    public long id;
    public String name = "";
    /** Which backend to build: {@link #TYPE_WEBDAV} or {@link #TYPE_SMB}. */
    public String type = TYPE_WEBDAV;

    /** Base URL of the collection, e.g. {@code https://cloud.example.com/remote.php/dav/files/bob}. */
    public String url = "";

    /** SMB server name or address. */
    public String host = "";
    /** SMB port, or 0 for the default 445. */
    public int port;
    /** SMB share to open. Empty lists the shares the server publishes. */
    public String share = "";
    /**
     * Windows domain or workgroup for SMB. Empty is not the same as absent: a server that
     * wants one and is given none answers with a logon failure rather than a hint, so the
     * connection screen says so.
     */
    public String domain = "";
    /** SMB dialect to offer, e.g. {@code SMB311}; empty uses the highest this client knows. */
    public String dialect = "";

    public String username = "";
    public String password = "";
    public boolean anonymous;
    public boolean allowSelfSigned;
    public boolean readOnly;
    /**
     * Offer TLS 1.0/1.1 and legacy ciphers. Needed by old NAS/router firmware, whose OpenSSL
     * answers a TLS 1.2 handshake with "unsupported protocol". Set automatically when the
     * client discovers it, and editable by hand in the connection screen.
     */
    public boolean legacyTls;

    public ServerConfig() {
    }

    public ServerConfig(String name, String url, String username, String password) {
        this.name = name;
        this.url = url;
        this.username = username;
        this.password = password;
    }

    /** A connection to an SMB share, which has no URL to speak of. */
    public static ServerConfig smb(String name, String host, String share, String username,
                                   String password) {
        ServerConfig config = new ServerConfig();
        config.type = TYPE_SMB;
        config.name = name;
        config.host = host;
        config.share = share;
        config.username = username;
        config.password = password;
        return config;
    }

    public boolean isSmb() {
        return TYPE_SMB.equalsIgnoreCase(type);
    }

    public boolean isWebDav() {
        return !isSmb();
    }

    /**
     * The address this connection has, as one string, for the browser to remember across a
     * restart and to hand to the viewer. Two connections are the same one exactly when their
     * references match.
     */
    public String reference() {
        return isSmb() ? smbUrl() : url;
    }

    /** The SMB URL this connection opens, e.g. {@code smb://nas:4450/books}. */
    public String smbUrl() {
        // The back end's own rule, so a saved connection and an open share always compare equal.
        return SmbFileSystem.referenceOf(host, port, share);
    }

    public String displayName() {
        if (name != null && !name.trim().isEmpty()) {
            return name.trim();
        }
        if (isSmb()) {
            String server = host == null ? "" : host.trim();
            String path = share == null ? "" : share.trim();
            return path.isEmpty() ? (server.isEmpty() ? "SMB" : server) : server + "/" + path;
        }
        String host = hostOf(url);
        return host == null ? "WebDAV" : host;
    }

    /** The server name, whichever protocol this is: the SMB host, or the URL's. */
    public String serverName() {
        return isSmb() ? (host == null ? "" : host.trim()) : hostOf(url);
    }

    public static String hostOf(String url) {
        if (url == null) {
            return null;
        }
        try {
            return new java.net.URL(DavClient.requireHttpUrl(url)).getHost();
        } catch (Exception e) {
            return null;
        }
    }

    /** True when there is enough here to open something. */
    public boolean isValid() {
        if (isSmb()) {
            return host != null && !host.trim().isEmpty();
        }
        return url != null && !url.trim().isEmpty();
    }

    public ServerConfig copy() {
        ServerConfig other = new ServerConfig();
        other.id = id;
        other.name = name;
        other.type = type;
        other.url = url;
        other.host = host;
        other.port = port;
        other.share = share;
        other.domain = domain;
        other.dialect = dialect;
        other.username = username;
        other.password = password;
        other.anonymous = anonymous;
        other.allowSelfSigned = allowSelfSigned;
        other.readOnly = readOnly;
        other.legacyTls = legacyTls;
        return other;
    }
}
