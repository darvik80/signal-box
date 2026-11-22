package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.VirtualFolder;
import lombok.Getter;
import lombok.Setter;

/**
 * Bound from {@code folders/form.html}. The {@code code} of an existing folder is immutable because
 * detectors and the fallback of the processing pipeline reference it.
 */
@Getter
@Setter
public class FolderForm {

    private Long id;
    private String code;
    private String name;
    private String description;
    private Integer sortOrder = 100;

    public static FolderForm empty() {
        return new FolderForm();
    }

    public static FolderForm of(VirtualFolder folder) {
        FolderForm form = new FolderForm();
        form.id = folder.id();
        form.code = folder.code();
        form.name = folder.name();
        form.description = folder.description();
        form.sortOrder = folder.sortOrder();
        return form;
    }
}
