package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.VirtualFolder;
import dev.cogitor.signal.repository.FolderRepository;
import dev.cogitor.signal.util.TtlCache;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Snapshot of the folder table for the classification job: the display names of the summary line and the
 * identifier of the fallback folder. Both are read for every message and change only from the folders page,
 * which calls {@link #invalidate()}.
 */
@Component
@RequiredArgsConstructor
public class FolderCache {

    /** The system folder every unmatched message ends up in. */
    public static final String FALLBACK_CODE = "unclassified";

    private static final Duration TTL = Duration.ofSeconds(30);

    private final FolderRepository folders;
    private final TtlCache<Snapshot> cache = new TtlCache<>(TTL, this::load);

    public Snapshot snapshot() {
        return cache.get();
    }

    public void invalidate() {
        cache.invalidate();
    }

    private Snapshot load() {
        Map<Long, String> names = new LinkedHashMap<>();
        Long fallbackId = null;
        for (VirtualFolder folder : folders.findAll()) {
            names.put(folder.id(), folder.name());
            if (FALLBACK_CODE.equals(folder.code())) {
                fallbackId = folder.id();
            }
        }
        return new Snapshot(Map.copyOf(names), fallbackId);
    }

    /**
     * @param names      folder id to display name, for the human readable summary of a processed message
     * @param fallbackId id of the {@code unclassified} folder, {@code null} when the seed data is missing
     */
    public record Snapshot(Map<Long, String> names, Long fallbackId) {

        /**
         * Falls back to the bare id so a summary never loses an assignment to a deleted folder.
         */
        public String nameOf(long folderId) {
            return names.getOrDefault(folderId, "#" + folderId);
        }
    }
}
