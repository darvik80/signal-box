package dev.cogitor.signal.web;

import dev.cogitor.signal.detect.FolderCache;
import dev.cogitor.signal.domain.VirtualFolder;
import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.FolderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Virtual folder management. System folders ({@code unclassified}, {@code archive}) are protected:
 * they can be renamed but never deleted.
 *
 * <p>Every write refreshes the {@link FolderCache} the classification job reads its names from.
 */
@Service
@RequiredArgsConstructor
public class FolderService {

    private static final Pattern CODE_PATTERN = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}");

    private final FolderRepository folders;
    private final FolderCache folderCache;
    private final UiText text;

    public List<FolderView> findAll() {
        Map<Long, Long> counts = new LinkedHashMap<>();
        for (FolderRepository.FolderCount count : folders.countMessages()) {
            counts.put(count.folderId(), count.total());
        }
        return folders.findAll().stream()
                .map(folder -> new FolderView(folder, counts.getOrDefault(folder.id(), 0L)))
                .toList();
    }

    public List<VirtualFolder> all() {
        return folders.findAll();
    }

    public VirtualFolder require(long id) {
        return folders.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.folder.notFound", id)));
    }

    public FolderForm formFor(long id) {
        return FolderForm.of(require(id));
    }

    public Map<String, MessageRef> validate(FolderForm form, boolean creating) {
        Map<String, MessageRef> errors = new LinkedHashMap<>();
        if (creating) {
            if (form.getCode() == null || form.getCode().isBlank()) {
                errors.put("code", MessageRef.of("field.folder.codeRequired"));
            } else if (!CODE_PATTERN.matcher(form.getCode().trim()).matches()) {
                errors.put("code", MessageRef.of("field.folder.codePattern"));
            } else if (folders.codeTaken(form.getCode().trim(), null)) {
                errors.put("code", MessageRef.of("field.folder.codeDuplicate"));
            }
        }
        if (form.getName() == null || form.getName().isBlank()) {
            errors.put("name", MessageRef.of("field.folder.nameRequired"));
        }
        if (form.getSortOrder() != null && form.getSortOrder() < 0) {
            errors.put("sortOrder", MessageRef.of("field.folder.sortOrderNegative"));
        }
        return errors;
    }

    public long create(FolderForm form) {
        long id = folders.insert(new VirtualFolder(null, form.getCode().trim(), form.getName().trim(),
                blankToNull(form.getDescription()), false, sortOrder(form), Instant.now()));
        folderCache.invalidate();
        return id;
    }

    public void update(long id, FolderForm form) {
        VirtualFolder existing = require(id);
        folders.update(existing.id(), form.getName().trim(), blankToNull(form.getDescription()), sortOrder(form));
        folderCache.invalidate();
    }

    public void delete(long id) {
        VirtualFolder existing = require(id);
        if (existing.system()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    text.of("error.folder.systemProtected", existing.code()));
        }
        if (!folders.delete(id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, text.of("error.folder.notDeleted"));
        }
        folderCache.invalidate();
    }

    private static int sortOrder(FolderForm form) {
        return form.getSortOrder() == null ? 100 : form.getSortOrder();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * A folder plus the number of messages currently linked to it.
     */
    public record FolderView(VirtualFolder folder, long messageCount) {

        public Long id() {
            return folder.id();
        }

        public String code() {
            return folder.code();
        }

        public String name() {
            return folder.name();
        }

        public String description() {
            return folder.description();
        }

        public boolean system() {
            return folder.system();
        }

        public int sortOrder() {
            return folder.sortOrder();
        }
    }
}
