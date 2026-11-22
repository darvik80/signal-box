package dev.cogitor.signal;

import org.springframework.test.context.DynamicPropertyRegistry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

/**
 * Per-test-run isolation: a throwaway SQLite file, a throwaway storage root and a fixed master key, so
 * tests never touch {@code ./data} and never talk to a real mail server.
 */
final class TestEnvironment {

    /**
     * Deterministic 32-byte AES key; using one fixed key keeps encrypted fixtures readable across runs.
     */
    static final String MASTER_KEY = masterKey();

    private TestEnvironment() {
    }

    static Path workDir(String name) {
        try {
            return Files.createTempDirectory("signalbox-" + name + "-").toAbsolutePath();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to create the test work directory", e);
        }
    }

    static void configure(DynamicPropertyRegistry registry, Path work) {
        String database = work.resolve("signal-box.db").toString().replace('\\', '/');
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database
                + "?journal_mode=WAL&busy_timeout=5000&synchronous=NORMAL&foreign_keys=ON");
        registry.add("signalbox.storage-root", () -> work.resolve("storage").toString());
        registry.add("signalbox.security.master-key", () -> MASTER_KEY);
        registry.add("signalbox.security.admin-password", () -> "test-password");
        // keep the schedulers out of the way: every test drives polling and processing explicitly
        registry.add("signalbox.processing.trigger-interval", () -> "1h");
        registry.add("signalbox.mail.poll-default-interval", () -> "1h");
        registry.add("signalbox.storage-audit.enabled", () -> "false");
    }

    private static String masterKey() {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (0x40 + i);
        }
        return Base64.getEncoder().encodeToString(key);
    }
}
