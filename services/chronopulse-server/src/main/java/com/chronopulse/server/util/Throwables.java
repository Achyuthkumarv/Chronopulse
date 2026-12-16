package com.chronopulse.server.util;

import java.io.PrintWriter;
import java.io.StringWriter;

/** Exception helpers. */
public final class Throwables {

    private Throwables() {
    }

    public static String stackTrace(Throwable t) {
        StringWriter out = new StringWriter();
        t.printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    /**
     * The first non-empty message in the cause chain. Network exceptions from the JDK HTTP client
     * often carry {@code null} on the outer exception and the useful text ("Connection refused") on a cause.
     */
    public static String message(Throwable t) {
        for (Throwable current = t; current != null; current = current.getCause()) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                return current.getMessage();
            }
        }
        return t.getClass().getSimpleName();
    }
}
