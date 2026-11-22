package dev.cogitor.signal.mail;

import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.MessageRepository;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Reconciles the EML files on disk with the {@code eml_path} values in the database.
 *
 * <p>Two drift directions are possible:
 * <ul>
 *   <li><b>orphaned file</b> on disk without a row — the ingest wrote the file but the insert failed or the
 *       row was deleted later. Safe to delete after a grace period.</li>
 *   <li><b>missing file</b> referenced by a row — never deleted automatically, only reported: the message
 *       metadata is still useful and an operator decides what to do.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageAuditService {

    /**
     * Files younger than this are never treated as orphans: an ingest may be writing them right now.
     */
    public static final Duration DEFAULT_GRACE = Duration.ofHours(1);

    private final EmlStore store;
    private final MessageRepository messages;
    private final MeterRegistry meterRegistry;
    private final UiText text;

    public AuditReport run() {
        return run(true, DEFAULT_GRACE);
    }

    /**
     * @param deleteOrphans when {@code false} the report still lists orphans but nothing is removed
     * @param grace         minimum age of an orphan before it may be deleted
     */
    public AuditReport run(boolean deleteOrphans, Duration grace) {
        List<String> onDisk = store.listStoredPaths();
        Set<String> inDatabase = new LinkedHashSet<>();
        for (String path : messages.allEmlPaths()) {
            if (path != null && !path.isBlank()) {
                inDatabase.add(path.replace('\\', '/'));
            }
        }

        Set<String> diskSet = new HashSet<>(onDisk);
        Instant threshold = Instant.now().minus(grace);

        List<String> orphans = new ArrayList<>();
        for (String path : onDisk) {
            if (inDatabase.contains(path)) {
                continue;
            }
            Instant modified = store.lastModified(path);
            if (modified != null && modified.isBefore(threshold)) {
                orphans.add(path);
            }
        }
        List<String> missing = inDatabase.stream().filter(path -> !diskSet.contains(path)).toList();

        int deleted = 0;
        if (deleteOrphans) {
            for (String orphan : orphans) {
                store.delete(orphan);
                deleted++;
            }
            meterRegistry.counter("signalbox.storage.orphans.deleted").increment(deleted);
        }
        if (!missing.isEmpty()) {
            meterRegistry.counter("signalbox.storage.missing").increment(missing.size());
        }
        int tempRemoved = store.purgeTempFiles(grace);

        AuditReport report = new AuditReport(onDisk.size(), inDatabase.size(), orphans.size(), deleted,
                missing.size(), tempRemoved);
        String summary = describe(report);
        if (report.clean()) {
            log.debug("Storage audit: {}", summary);
        } else {
            log.warn("Storage audit: {}{}", summary,
                    missing.isEmpty() ? "" : "; missing files: " + preview(missing));
        }
        return report;
    }

    /**
     * Renders the one line summary of a run.
     *
     * <p>The text is resolved at audit time because it is stored in the job execution and later shown on the
     * job detail page: the entry has to keep the wording the run was reported with.
     */
    public String describe(AuditReport report) {
        return text.of("audit.summary", String.valueOf(report.diskFiles()), String.valueOf(report.databaseFiles()),
                String.valueOf(report.orphans()), String.valueOf(report.orphansDeleted()),
                String.valueOf(report.missingFiles()), String.valueOf(report.tempFilesRemoved()));
    }

    private static String preview(List<String> paths) {
        if (paths.size() <= 5) {
            return String.join(", ", paths);
        }
        return String.join(", ", paths.subList(0, 5)) + " …";
    }

    public record AuditReport(int diskFiles, int databaseFiles, int orphans, int orphansDeleted,
                              int missingFiles, int tempFilesRemoved) {

        public boolean clean() {
            return orphans == 0 && missingFiles == 0 && tempFilesRemoved == 0;
        }
    }
}
