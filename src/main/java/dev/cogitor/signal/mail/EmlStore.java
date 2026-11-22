package dev.cogitor.signal.mail;

import dev.cogitor.signal.config.AppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;

/**
 * Stores raw messages as {@code .eml} files:
 * {@code {root}/mail/acc-{accountId}/{yyyy}-{MM}/{sha256}.eml}.
 */
@Slf4j
@Component
public class EmlStore {

    private static final String MAIL_DIR = "mail";

    private final Path root;

    public EmlStore(AppProperties properties) {
        this.root = Path.of(properties.storageRoot()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.root.resolve(MAIL_DIR));
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to create storage root " + this.root, e);
        }
    }

    public Path root() {
        return root;
    }

    /**
     * Writes the message atomically and returns its path relative to the storage root.
     */
    public String store(long accountId, Instant receivedAt, byte[] raw, String sha256Hex) {
        LocalDate date = receivedAt.atZone(ZoneOffset.UTC).toLocalDate();
        String relative = "%s/acc-%d/%04d-%02d/%s.eml"
                .formatted(MAIL_DIR, accountId, date.getYear(), date.getMonthValue(), sha256Hex);
        Path target = root.resolve(relative);
        try {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), "ingest-", ".tmp");
            Files.write(temp, raw);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return relative;
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to store message at " + relative, e);
        }
    }

    public byte[] read(String relativePath) {
        Path path = resolve(relativePath);
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read message at " + relativePath, e);
        }
    }

    public boolean exists(String relativePath) {
        return relativePath != null && !relativePath.isBlank() && Files.isRegularFile(resolve(relativePath));
    }

    public void delete(String relativePath) {
        try {
            Files.deleteIfExists(resolve(relativePath));
        } catch (IOException e) {
            log.warn("Unable to delete message file {}", relativePath, e);
        }
    }

    /**
     * Guards against path traversal: the resolved path must stay inside the storage root.
     */
    public Path resolve(String relativePath) {
        Path path = root.resolve(relativePath).normalize();
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("Path escapes storage root: " + relativePath);
        }
        return path;
    }

    /**
     * All {@code .eml} files as paths relative to the storage root.
     */
    public List<String> listStoredPaths() {
        Path mailRoot = root.resolve(MAIL_DIR);
        try (Stream<Path> files = Files.walk(mailRoot)) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".eml"))
                    .map(path -> root.relativize(path).toString().replace('\\', '/'))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to scan " + mailRoot, e);
        }
    }

    /**
     * Timestamp of the last modification, or {@code null} when the file is gone.
     */
    public Instant lastModified(String relativePath) {
        try {
            return Files.getLastModifiedTime(resolve(relativePath)).toInstant();
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Removes {@code *.tmp} staging files left behind by an interrupted ingest. Files younger than
     * {@code minAge} are kept so an in-flight write is never deleted.
     *
     * @return the number of removed files
     */
    public int purgeTempFiles(Duration minAge) {
        Path mailRoot = root.resolve(MAIL_DIR);
        Instant threshold = Instant.now().minus(minAge);
        int removed = 0;
        try (Stream<Path> files = Files.walk(mailRoot)) {
            List<Path> tempFiles = files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".tmp"))
                    .toList();
            for (Path temp : tempFiles) {
                try {
                    if (Files.getLastModifiedTime(temp).toInstant().isBefore(threshold)) {
                        Files.deleteIfExists(temp);
                        removed++;
                    }
                } catch (IOException e) {
                    log.warn("Unable to delete staging file {}", temp, e);
                }
            }
            return removed;
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to scan " + mailRoot, e);
        }
    }
}
