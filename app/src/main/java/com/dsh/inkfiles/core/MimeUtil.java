package com.dsh.inkfiles.core;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Extension based MIME lookup. Uses {@code android.webkit.MimeTypeMap} when it is on the
 * classpath and falls back to a built-in table otherwise (JVM tests, odd ROMs).
 */
public final class MimeUtil {

    private static final Map<String, String> TABLE = new HashMap<>();

    static {
        put("txt", "text/plain");
        put("log", "text/plain");
        put("ini", "text/plain");
        put("cfg", "text/plain");
        put("conf", "text/plain");
        put("md", "text/markdown");
        put("markdown", "text/markdown");
        put("csv", "text/csv");
        put("tsv", "text/tab-separated-values");
        put("json", "application/json");
        put("xml", "application/xml");
        put("html", "text/html");
        put("htm", "text/html");
        put("css", "text/css");
        put("js", "application/javascript");
        put("mjs", "application/javascript");
        put("yml", "text/yaml");
        put("yaml", "text/yaml");
        put("sh", "text/x-shellscript");
        put("sql", "application/sql");
        put("properties", "text/plain");
        put("java", "text/x-java-source");
        put("kt", "text/x-kotlin-source");
        put("c", "text/x-csrc");
        put("h", "text/x-chdr");
        put("cpp", "text/x-c++src");
        put("py", "text/x-python");
        put("rb", "text/x-ruby");
        put("go", "text/x-go");
        put("rs", "text/x-rust");
        put("ts", "text/typescript");
        put("png", "image/png");
        put("jpg", "image/jpeg");
        put("jpeg", "image/jpeg");
        put("gif", "image/gif");
        put("bmp", "image/bmp");
        put("webp", "image/webp");
        put("heic", "image/heic");
        put("svg", "image/svg+xml");
        put("ico", "image/x-icon");
        put("tif", "image/tiff");
        put("tiff", "image/tiff");
        put("mp3", "audio/mpeg");
        put("m4a", "audio/mp4");
        put("aac", "audio/aac");
        put("ogg", "audio/ogg");
        put("oga", "audio/ogg");
        put("opus", "audio/opus");
        put("wav", "audio/x-wav");
        put("flac", "audio/flac");
        put("mid", "audio/midi");
        put("wma", "audio/x-ms-wma");
        put("mp4", "video/mp4");
        put("m4v", "video/mp4");
        put("mkv", "video/x-matroska");
        put("webm", "video/webm");
        put("3gp", "video/3gpp");
        put("avi", "video/x-msvideo");
        put("mov", "video/quicktime");
        put("wmv", "video/x-ms-wmv");
        put("flv", "video/x-flv");
        put("mpeg", "video/mpeg");
        put("mpg", "video/mpeg");
        put("ts", "video/mp2t");
        put("pdf", "application/pdf");
        put("epub", "application/epub+zip");
        put("zip", "application/zip");
        put("jar", "application/java-archive");
        put("apk", "application/vnd.android.package-archive");
        put("gz", "application/gzip");
        put("tgz", "application/gzip");
        put("bz2", "application/x-bzip2");
        put("xz", "application/x-xz");
        put("7z", "application/x-7z-compressed");
        put("rar", "application/vnd.rar");
        put("tar", "application/x-tar");
        put("doc", "application/msword");
        put("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        put("xls", "application/vnd.ms-excel");
        put("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        put("ppt", "application/vnd.ms-powerpoint");
        put("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
        put("odt", "application/vnd.oasis.opendocument.text");
        put("ods", "application/vnd.oasis.opendocument.spreadsheet");
        put("rtf", "application/rtf");
        put("vcf", "text/vcard");
        put("ics", "text/calendar");
        put("srt", "application/x-subrip");
        put("torrent", "application/x-bittorrent");
        put("db", "application/x-sqlite3");
        put("sqlite", "application/x-sqlite3");
        put("bin", "application/octet-stream");
    }

    private MimeUtil() {
    }

    private static void put(String extension, String mime) {
        TABLE.put(extension, mime);
    }

    public static String forName(String fileName) {
        String extension = extensionOf(fileName);
        if (extension.isEmpty()) {
            return "application/octet-stream";
        }
        String fromAndroid = androidLookup(extension);
        if (fromAndroid != null) {
            return fromAndroid;
        }
        String known = TABLE.get(extension);
        return known == null ? "application/octet-stream" : known;
    }

    public static String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.US);
    }

    public static boolean isImage(String mime) {
        return mime != null && mime.startsWith("image/");
    }

    public static boolean isTextLike(String mime, String fileName) {
        if (mime != null) {
            if (mime.startsWith("text/")) {
                return true;
            }
            if (mime.startsWith("application/") && (mime.contains("json") || mime.contains("xml")
                    || mime.contains("javascript") || mime.contains("yaml") || mime.contains("sql")
                    || mime.contains("x-sh") || mime.contains("x-shellscript") || mime.contains("properties"))) {
                return true;
            }
        }
        String extension = extensionOf(fileName);
        return "txt".equals(extension) || "md".equals(extension) || "log".equals(extension)
                || "ini".equals(extension) || "cfg".equals(extension) || "csv".equals(extension)
                || "json".equals(extension) || "xml".equals(extension) || "html".equals(extension)
                || "yml".equals(extension) || "yaml".equals(extension) || "sh".equals(extension);
    }

    /** Android-only path; reflection keeps this class usable on a plain JVM. */
    private static String androidLookup(String extension) {
        try {
            Class<?> clazz = Class.forName("android.webkit.MimeTypeMap");
            Object map = clazz.getMethod("getSingleton").invoke(null);
            Object result = clazz.getMethod("getMimeTypeFromExtension", String.class)
                    .invoke(map, extension);
            return result instanceof String && !((String) result).isEmpty() ? (String) result : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
