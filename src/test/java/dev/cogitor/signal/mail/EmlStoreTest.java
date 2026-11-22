package dev.cogitor.signal.mail;

import dev.cogitor.signal.config.AppProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code {root}/mail/acc-{id}/{yyyy}-{MM}/{sha256}.eml}, written through a staging file and a rename.
 *
 * <p>The storage root lives under {@code build} and is cleaned up best effort: on Windows the platform
 * rejects a directory delete for a moment after the last handle is closed, and a locked temporary folder
 * must never decide the outcome of a build.
 */
class EmlStoreTest {

    private static final Path TEST_ROOT = Path.of("build", "eml-store-test");

    Path tempDir;

    @BeforeEach
    void createStorageRoot() throws IOException {
        Files.createDirectories(TEST_ROOT);
        tempDir = Files.createTempDirectory(TEST_ROOT, "run-");
    }

    @AfterEach
    void removeStorageRoot() {
        deleteBestEffort(tempDir);
    }

    /**
     * Deletes the tree but never fails a test that already passed.
     */
    private static void deleteBestEffort(Path root) {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // a locked file is left behind for the next "gradlew clean"
                }
            }
        } catch (IOException ignored) {
            // the root itself is still held open
        }
    }

    @Test
    void storesTheMessageUnderAccountAndMonth() {
        EmlStore store = store();
        byte[] raw = "Subject: hi\r\n\r\nbody".getBytes(StandardCharsets.UTF_8);

        String relative = store.store(7, Instant.parse("2026-03-04T10:00:00Z"), raw, "abc123");

        assertThat(relative).isEqualTo("mail/acc-7/2026-03/abc123.eml");
        assertThat(store.exists(relative)).isTrue();
        assertThat(store.read(relative)).isEqualTo(raw);
        assertThat(tempDir.resolve(relative)).exists();
    }

    @Test
    void leavesNoStagingFileAfterAWrite() throws IOException {
        EmlStore store = store();

        store.store(1, Instant.parse("2026-03-04T10:00:00Z"), new byte[]{1, 2, 3}, "abc123");

        try (var files = Files.walk(tempDir)) {
            assertThat(files.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".tmp")))
                    .isEmpty();
        }
    }

    @Test
    void overwritesTheFileWhenTheSameHashIsStoredTwice() {
        EmlStore store = store();
        Instant received = Instant.parse("2026-03-04T10:00:00Z");

        String first = store.store(1, received, "one".getBytes(StandardCharsets.UTF_8), "same");
        String second = store.store(1, received, "two".getBytes(StandardCharsets.UTF_8), "same");

        assertThat(second).isEqualTo(first);
        assertThat(new String(store.read(second), StandardCharsets.UTF_8)).isEqualTo("two");
        assertThat(store.listStoredPaths()).hasSize(1);
    }

    @Test
    void usesTheUtcMonthOfTheReceipt() {
        EmlStore store = store();

        String relative = store.store(1, Instant.parse("2026-01-01T00:30:00Z"), new byte[0], "h");

        assertThat(relative).isEqualTo("mail/acc-1/2026-01/h.eml");
    }

    @Test
    void listsStoredPathsRelativeToTheRoot() {
        EmlStore store = store();
        store.store(1, Instant.parse("2026-03-04T10:00:00Z"), new byte[]{1}, "a");
        store.store(2, Instant.parse("2026-04-04T10:00:00Z"), new byte[]{2}, "b");

        assertThat(store.listStoredPaths())
                .containsExactlyInAnyOrder("mail/acc-1/2026-03/a.eml", "mail/acc-2/2026-04/b.eml");
    }

    @Test
    void rejectsPathsThatEscapeTheRoot() {
        EmlStore store = store();

        assertThatThrownBy(() -> store.resolve("../outside.eml"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("escapes storage root");
        assertThatThrownBy(() -> store.read("mail/../../outside.eml"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reportsExistenceAndModificationTime() {
        EmlStore store = store();
        String relative = store.store(1, Instant.parse("2026-03-04T10:00:00Z"), new byte[]{1}, "a");

        assertThat(store.exists("mail/acc-1/2026-03/missing.eml")).isFalse();
        assertThat(store.exists(null)).isFalse();
        assertThat(store.lastModified(relative)).isNotNull();
        assertThat(store.lastModified("mail/acc-1/2026-03/missing.eml")).isNull();
    }

    @Test
    void deletesOnlyTheRequestedFile() {
        EmlStore store = store();
        String relative = store.store(1, Instant.parse("2026-03-04T10:00:00Z"), new byte[]{1}, "a");

        store.delete(relative);
        store.delete(relative);

        assertThat(store.exists(relative)).isFalse();
        assertThat(store.listStoredPaths()).isEmpty();
    }

    @Test
    void failsLoudlyWhenTheFileIsGone() {
        EmlStore store = store();

        assertThatThrownBy(() -> store.read("mail/acc-1/2026-03/missing.eml"))
                .isInstanceOf(UncheckedIOException.class);
    }

    @Test
    void purgesOnlyStagingFilesOlderThanTheGracePeriod() throws IOException {
        EmlStore store = store();
        String relative = store.store(1, Instant.parse("2026-03-04T10:00:00Z"), new byte[]{1}, "a");
        Path directory = tempDir.resolve(relative).getParent();
        Path stale = Files.createFile(directory.resolve("ingest-stale.tmp"));
        Path fresh = Files.createFile(directory.resolve("ingest-fresh.tmp"));
        Files.setLastModifiedTime(stale, FileTime.from(Instant.now().minus(Duration.ofHours(3))));

        int removed = store.purgeTempFiles(Duration.ofHours(1));

        assertThat(removed).isEqualTo(1);
        assertThat(stale).doesNotExist();
        assertThat(fresh).exists();
        assertThat(store.listStoredPaths()).containsExactly(relative);
    }

    @Test
    void keepsEveryStagingFileWhenNothingIsOldEnough() throws IOException {
        EmlStore store = store();
        Path directory = Files.createDirectories(tempDir.resolve("mail/acc-1/2026-03"));
        Path fresh = Files.createFile(directory.resolve("ingest-fresh.tmp"));

        assertThat(store.purgeTempFiles(Duration.ofHours(1))).isZero();
        assertThat(fresh).exists();
    }

    private EmlStore store() {
        return new EmlStore(new AppProperties(tempDir.toString(), null, null, null, null, null));
    }
}
