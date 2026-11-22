package dev.cogitor.signal.mail;

import dev.cogitor.signal.util.Json;

import java.util.Properties;

/**
 * Parses the {@code extra_props} JSON object ({@code {"mail.imap.peek": "true"}}) into JavaMail properties.
 */
final class ExtraProperties {

    private ExtraProperties() {
    }

    static Properties parse(String json) {
        Properties properties = new Properties();
        Json.stringMap(json).forEach(properties::setProperty);
        return properties;
    }
}
