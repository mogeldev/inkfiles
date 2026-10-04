package com.dsh.inkfiles.dav;

import java.io.UnsupportedEncodingException;

/**
 * Minimal Base64 because {@code android.util.Base64} is unavailable in the JVM test
 * harness and {@code java.util.Base64} needs API 26 on Android.
 */
public final class Base64 {

    private static final char[] ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private Base64() {
    }

    public static String encode(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        StringBuilder out = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        while (i + 2 < data.length) {
            int chunk = (data[i] & 0xFF) << 16 | (data[i + 1] & 0xFF) << 8 | (data[i + 2] & 0xFF);
            out.append(ALPHABET[(chunk >> 18) & 0x3F])
                    .append(ALPHABET[(chunk >> 12) & 0x3F])
                    .append(ALPHABET[(chunk >> 6) & 0x3F])
                    .append(ALPHABET[chunk & 0x3F]);
            i += 3;
        }
        int remaining = data.length - i;
        if (remaining == 1) {
            int chunk = (data[i] & 0xFF) << 16;
            out.append(ALPHABET[(chunk >> 18) & 0x3F]).append(ALPHABET[(chunk >> 12) & 0x3F]).append("==");
        } else if (remaining == 2) {
            int chunk = (data[i] & 0xFF) << 16 | (data[i + 1] & 0xFF) << 8;
            out.append(ALPHABET[(chunk >> 18) & 0x3F])
                    .append(ALPHABET[(chunk >> 12) & 0x3F])
                    .append(ALPHABET[(chunk >> 6) & 0x3F])
                    .append('=');
        }
        return out.toString();
    }

    public static String encodeUtf8(String text) {
        try {
            return encode(text.getBytes("UTF-8"));
        } catch (UnsupportedEncodingException e) {
            return encode(text.getBytes());
        }
    }
}
