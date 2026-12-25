package com.dsh.inkfiles.core;

/**
 * Path helpers that behave identically on Android and on the JVM so the protocol layer
 * can be unit tested off-device.
 */
public final class JvmNames {

    private JvmNames() {
    }

    /** Collapses separators, strips a trailing slash, guarantees a leading slash. */
    public static String normalize(String path) {
        if (path == null) {
            return "/";
        }
        // Spaces are part of a name: trimming them would aim delete or rename at another file.
        String p = path.replace('\\', '/');
        if (p.isEmpty()) {
            return "/";
        }
        while (p.contains("//")) {
            p = p.replace("//", "/");
        }
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        while (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    public static String join(String parent, String child) {
        String base = normalize(parent);
        String name = child == null ? "" : child;
        if (name.startsWith("/")) {
            return normalize(name);
        }
        return "/".equals(base) ? "/" + name : base + "/" + name;
    }

    public static String parent(String path) {
        String p = normalize(path);
        if ("/".equals(p)) {
            return "/";
        }
        int slash = p.lastIndexOf('/');
        return slash <= 0 ? "/" : p.substring(0, slash);
    }

    public static String name(String path) {
        String p = normalize(path);
        if ("/".equals(p)) {
            return "/";
        }
        int slash = p.lastIndexOf('/');
        return slash < 0 ? p : p.substring(slash + 1);
    }

    /** Splits a name into "base" and ".ext" (extension includes the dot, may be empty). */
    public static String[] splitExtension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            return new String[]{name, ""};
        }
        return new String[]{name.substring(0, dot), name.substring(dot)};
    }

    /** Returns {@code name}, or {@code name (2)} / {@code name (3)} ... if taken. */
    public static String uniqueName(String name, Exists exists) {
        if (!exists.exists(name)) {
            return name;
        }
        String[] parts = splitExtension(name);
        for (int i = 2; i < 10000; i++) {
            String candidate = parts[0] + " (" + i + ")" + parts[1];
            if (!exists.exists(candidate)) {
                return candidate;
            }
        }
        return parts[0] + " (" + System.currentTimeMillis() + ")" + parts[1];
    }

    public interface Exists {
        boolean exists(String name);
    }

    /** False for a name that would lead a copy out of its target folder. */
    public static boolean isSafeName(String name) {
        return name != null && !name.isEmpty() && !".".equals(name) && !"..".equals(name)
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0;
    }

    public static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
