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
 * Snapshot of the folder table for the classification job: the display names of the summary line, the codes a
 * report template scopes itself to, and the identifier of the fallback folder. All three are read for every
 * message and change only from the folders page, which calls {@link #invalidate()}.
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
        Map<Long, String> codes = new LinkedHashMap<>();
        Long fallbackId = null;
        for (VirtualFolder folder : folders.findAll()) {
            names.put(folder.id(), folder.name());
            codes.put(folder.id(), folder.code());
            if (FALLBACK_CODE.equals(folder.code())) {
                fallbackId = folder.id();
            }
        }
        return new Snapshot(Map.copyOf(names), Map.copyOf(codes), fallbackId);
    }

    /**
     * @param names      folder id to display name, for the human readable summary of a processed message
     * @param codes      folder id to code, for the {@code FOLDER} predicate of a report template
     * @param fallbackId id of the {@code unclassified} folder, {@code null} when the seed data is missing
     */
    public record Snapshot(Map<Long, String> names, Map<Long, String> codes, Long fallbackId) {

        /**
         * Falls back to the bare id so a summary never loses an assignment to a deleted folder.
         */
        public String nameOf(long folderId) {
            return names.getOrDefault(folderId, "#" + folderId);
        }

        /**
         * {@code null} for a folder that no longer exists: an assignment to it is no code, rather than a code
         * a template could never name.
         */
        public String codeOf(long folderId) {
            return codes.get(folderId);
        }
    }
}
