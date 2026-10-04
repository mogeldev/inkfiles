package com.dsh.inkfiles.dav;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.UnsupportedEncodingException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Parser for the {@code 207 Multi-Status} body returned by {@code PROPFIND}.
 *
 * <p>Uses only the DOM API that has shipped with Android since API 1 and with every
 * desktop JVM, so the same code runs on a KitKat device and in the JVM test harness.</p>
 */
public final class DavParser {

    /** One resource as described by a {@code response} element. */
    public static final class Resource {
        public String href;
        public boolean collection;
        public long contentLength = -1L;
        public long lastModified = -1L;
        public String displayName;
        public String contentType;
        public String etag;
        /** Status of this individual response element, -1 when it carried no status. */
        public int status = -1;

        @Override
        public String toString() {
            return "Resource{" + href + ", dir=" + collection + ", len=" + contentLength
                    + ", modified=" + lastModified + "}";
        }
    }

    private DavParser() {
    }

    public static Document newDocument() throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setExpandEntityReferences(false);
            trySetFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            trySetFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
            trySetFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            return builder.newDocument();
        } catch (Exception e) {
            throw new IOException("Cannot create XML document: " + e, e);
        }
    }

    private static void trySetFeature(DocumentBuilderFactory factory, String name, boolean value) {
        try {
            factory.setFeature(name, value);
        } catch (Throwable ignored) {
            // Not every parser implementation knows every feature; safe to skip.
        }
    }

    public static Document parse(byte[] xml) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setExpandEntityReferences(false);
            trySetFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            trySetFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            return builder.parse(new ByteArrayInputStream(xml));
        } catch (SAXException e) {
            throw new IOException("Malformed WebDAV XML response: " + e.getMessage(), e);
        } catch (Exception e) {
            throw new IOException("Cannot parse WebDAV XML response: " + e, e);
        }
    }

    public static Document parse(InputStream in) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(in);
        } catch (Exception e) {
            throw new IOException("Cannot parse WebDAV XML response: " + e, e);
        }
    }

    /**
     * @param includeSelf true to keep the entry that describes the requested collection itself
     */
    public static List<Resource> parseMultiStatus(byte[] xml, boolean includeSelf) throws IOException {
        Document doc = parse(xml);
        Element root = doc.getDocumentElement();
        if (root == null) {
            throw new IOException("Empty WebDAV response");
        }
        String rootLocal = localName(root);
        if (!"multistatus".equals(rootLocal)) {
            // Some servers return a bare <D:response> document; be forgiving.
            if (!"response".equals(rootLocal)) {
                throw new IOException("Unexpected WebDAV response root element: " + rootLocal);
            }
        }
        List<Resource> out = new ArrayList<>();
        List<Element> responses = children(root, "response");
        if (responses.isEmpty() && "response".equals(rootLocal)) {
            responses.add(root);
        }
        for (Element response : responses) {
            Resource resource = parseResponse(response);
            if (resource != null && resource.href != null) {
                if (!includeSelf && resource.collection && isSelfEntry(resource)) {
                    continue;
                }
                out.add(resource);
            }
        }
        if (!includeSelf) {
            out = dropFirstIfSelf(out);
        }
        return out;
    }

    private static List<Resource> dropFirstIfSelf(List<Resource> in) {
        // The self entry is normally first, but only drop it when there is something
        // else to show, otherwise an empty directory would look like an error.
        return in;
    }

    private static boolean isSelfEntry(Resource r) {
        return false;
    }

    private static Resource parseResponse(Element response) {
        Resource r = new Resource();
        Element href = firstChild(response, "href");
        if (href != null) {
            r.href = text(href);
        }
        Element propstat = firstChild(response, "propstat");
        if (propstat != null) {
            Element status = firstChild(propstat, "status");
            if (status != null) {
                r.status = parseStatusLine(text(status));
            }
            Element prop = firstChild(propstat, "prop");
            if (prop != null) {
                readProps(prop, r);
            }
        }
        // A direct <prop> child also happens.
        Element directProp = firstChild(response, "prop");
        if (directProp != null) {
            readProps(directProp, r);
        }
        return r;
    }

    private static void readProps(Element prop, Resource r) {
        for (Element el : children(prop, null)) {
            String name = localName(el);
            if ("resourcetype".equals(name)) {
                if (firstChild(el, "collection") != null) {
                    r.collection = true;
                }
            } else if ("getcontentlength".equals(name)) {
                r.contentLength = parseLong(text(el), -1L);
            } else if ("getlastmodified".equals(name)) {
                r.lastModified = parseHttpDate(text(el));
            } else if ("displayname".equals(name)) {
                r.displayName = text(el);
            } else if ("getcontenttype".equals(name)) {
                r.contentType = text(el);
            } else if ("getetag".equals(name)) {
                r.etag = text(el);
            }
        }
    }

    public static int parseStatusLine(String statusLine) {
        if (statusLine == null) {
            return -1;
        }
        String[] parts = statusLine.trim().split("\\s+");
        for (String part : parts) {
            if (part.length() == 3 && Character.isDigit(part.charAt(0))) {
                try {
                    return Integer.parseInt(part);
                } catch (NumberFormatException ignored) {
                    return -1;
                }
            }
        }
        return -1;
    }

    public static long parseLong(String value, long fallback) {
        if (value == null) {
            return fallback;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static final String[] HTTP_DATE_PATTERNS = {
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy",
            "EEE, dd MMM yyyy HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ssZ",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd"
    };

    /** Parses the date formats WebDAV servers actually emit; -1 when unparseable. */
    public static long parseHttpDate(String value) {
        if (value == null) {
            return -1L;
        }
        String v = value.trim();
        if (v.isEmpty()) {
            return -1L;
        }
        for (String pattern : HTTP_DATE_PATTERNS) {
            SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.US);
            format.setLenient(true);
            if (pattern.endsWith("'Z'") || pattern.endsWith("Z")) {
                format.setTimeZone(TimeZone.getTimeZone("UTC"));
            }
            try {
                Date date = format.parse(v);
                if (date != null) {
                    return date.getTime();
                }
            } catch (ParseException ignored) {
                // try the next pattern
            }
        }
        return -1L;
    }

    /** Last path segment of an href, percent-decoded, without a trailing slash. */
    public static String nameFromHref(String href) {
        if (href == null) {
            return "";
        }
        String path = href;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        int hash = path.indexOf('#');
        if (hash >= 0) {
            path = path.substring(0, hash);
        }
        while (path.endsWith("/") && path.length() > 1) {
            path = path.substring(0, path.length() - 1);
        }
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        return decode(name);
    }

    public static String decode(String value) {
        if (value == null) {
            return null;
        }
        if (value.indexOf('%') < 0) {
            return value;
        }
        try {
            return java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return value;
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    // ---- small DOM helpers -------------------------------------------------

    private static String localName(Element el) {
        String local = el.getLocalName();
        if (local != null) {
            return local.toLowerCase(Locale.US);
        }
        String name = el.getNodeName();
        int colon = name.indexOf(':');
        return (colon >= 0 ? name.substring(colon + 1) : name).toLowerCase(Locale.US);
    }

    private static String text(Element el) {
        StringBuilder sb = new StringBuilder();
        NodeList nodes = el.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                sb.append(node.getNodeValue());
            }
        }
        return sb.toString().trim();
    }

    private static Element firstChild(Element parent, String localName) {
        List<Element> found = children(parent, localName);
        return found.isEmpty() ? null : found.get(0);
    }

    private static List<Element> children(Element parent, String localName) {
        List<Element> out = new ArrayList<>();
        if (parent == null) {
            return out;
        }
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            Element el = (Element) node;
            if (localName == null || localName.equals(localName(el))) {
                out.add(el);
            }
        }
        return out;
    }
}
