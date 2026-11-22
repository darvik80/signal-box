package dev.cogitor.signal.util;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * SQLite has no native timestamp type, so every timestamp travels as an ISO-8601 UTC string.
 */
public final class Times {

    private Times() {
    }

    public static String write(Instant instant) {
        return instant == null ? null : instant.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    public static Instant read(String value) {
        return value == null || value.isBlank() ? null : Instant.parse(value);
    }

    public static String now() {
        return write(Instant.now());
    }
}
