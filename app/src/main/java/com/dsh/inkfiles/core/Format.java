package com.dsh.inkfiles.core;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Human readable sizes and timestamps. */
public final class Format {

    private Format() {
    }

    public static String bytes(long size) {
        if (size < 0) {
            return "";
        }
        if (size < 1024) {
            return size + " B";
        }
        double value = size;
        String[] units = {"KB", "MB", "GB", "TB"};
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        if (value >= 100) {
            return String.format(Locale.US, "%.0f %s", value, units[unit]);
        }
        return String.format(Locale.US, "%.1f %s", value, units[unit]);
    }

    /** e.g. "12 Mar 2015 14:03", or an empty string when the time is unknown. */
    public static String dateTime(long millis) {
        if (millis <= 0) {
            return "";
        }
        return new SimpleDateFormat("dd MMM yyyy HH:mm", Locale.US).format(new Date(millis));
    }

    public static String date(long millis) {
        if (millis <= 0) {
            return "";
        }
        return new SimpleDateFormat("dd MMM yyyy", Locale.US).format(new Date(millis));
    }

    public static String time(long millis) {
        if (millis <= 0) {
            return "";
        }
        return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(millis));
    }

    /** e.g. "3 items" / "1 item". */
    public static String count(int count, String singular) {
        return count + " " + singular + (count == 1 ? "" : "s");
    }

    /** Elapsed time for a transfer, e.g. "2.3 s". */
    public static String duration(long millis) {
        if (millis < 1000) {
            return millis + " ms";
        }
        double seconds = millis / 1000.0;
        if (seconds < 60) {
            return String.format(Locale.US, "%.1f s", seconds);
        }
        long minutes = (long) (seconds / 60);
        return minutes + " min " + Math.round(seconds - minutes * 60) + " s";
    }
}
