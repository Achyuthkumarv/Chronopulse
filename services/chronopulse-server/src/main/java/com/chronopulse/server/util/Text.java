package com.chronopulse.server.util;

/** String helpers. */
public final class Text {

    private Text() {
    }

    /** Cuts {@code value} to at most {@code max} characters, marking the cut. */
    public static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        String marker = "... [truncated]";
        return value.substring(0, Math.max(0, max - marker.length())) + marker;
    }
}
