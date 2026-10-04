package com.dsh.inkfiles.dav;

/**
 * Turns the {@code href} values of a PROPFIND response into the server-relative paths this
 * app uses as file system paths.
 */
public final class PathUtil {

    private PathUtil() {
    }

    public static String pathOfUrl(String url) {
        if (url == null) {
            return null;
        }
        int scheme = url.indexOf("://");
        int start = 0;
        if (scheme >= 0) {
            start = scheme + 3;
        }
        int slash = url.indexOf('/', start);
        if (slash < 0) {
            return "/";
        }
        return url.substring(slash);
    }

    public static String encode(String path) {
        if (path == null || path.isEmpty()) {
            return "/";
        }
        StringBuilder out = new StringBuilder(path.length() + 8);
        boolean leadingSlash = path.charAt(0) == '/';
        if (leadingSlash) {
            out.append('/');
        }
        String[] segments = path.split("/");
        boolean first = true;
        for (String segment : segments) {
            if (segment.isEmpty()) {
                continue;
            }
            if (!first) {
                out.append('/');
            }
            first = false;
            out.append(DavClient.encodePathSegment(segment));
        }
        return out.length() == 0 ? "/" : out.toString();
    }

    /**
     * Strips the server base path and the query part, percent-decodes, and normalises.
     *
     * @param href raw href from the multistatus document
     * @param basePath path part of the client base URL, e.g. {@code /remote.php/dav/files/bob}
     */
    public static String relative(String href, String basePath) {
        if (href == null) {
            return null;
        }
        String value = href.trim();
        int hash = value.indexOf('#');
        if (hash >= 0) {
            value = value.substring(0, hash);
        }
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        String path = pathOfUrl(value);
        if (path == null) {
            return null;
        }
        path = DavParser.decode(path);
        String base = basePath == null ? "" : basePath;
        while (base.endsWith("/") && base.length() > 1) {
            base = base.substring(0, base.length() - 1);
        }
        if (!base.isEmpty() && !"/".equals(base)) {
            String decodedBase = DavParser.decode(base);
            if (path.equals(decodedBase)) {
                return "/";
            }
            if (path.startsWith(decodedBase + "/")) {
                path = path.substring(decodedBase.length());
            }
        }
        path = DavClient.normalizePath(path);
        return path;
    }

    /** Name plus directory flag derived from an href; a trailing slash means collection. */
    public static boolean isCollectionHref(String href) {
        if (href == null) {
            return false;
        }
        String value = href.trim();
        int query = value.indexOf('?');
        if (query >= 0) {
            value = value.substring(0, query);
        }
        return value.endsWith("/");
    }
}
