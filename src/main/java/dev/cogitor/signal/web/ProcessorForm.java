package dev.cogitor.signal.web;

import dev.cogitor.signal.detect.DetectorRegistry;
import lombok.Getter;
import lombok.Setter;

/**
 * Bound from {@code processors/list.html}: one form per detector row.
 */
@Getter
@Setter
public class ProcessorForm {

    private boolean enabled;
    private Integer priority;
    private Long targetFolderId;
    private boolean stopOnMatch;
    private String paramsJson = "{}";

    public static ProcessorForm of(DetectorRegistry.DetectorView view) {
        ProcessorForm form = new ProcessorForm();
        form.enabled = view.settings().enabled();
        form.priority = view.settings().priority();
        form.targetFolderId = view.settings().targetFolderId();
        form.stopOnMatch = view.settings().stopOnMatch();
        form.paramsJson = view.paramsJson() == null ? "{}" : view.paramsJson();
        return form;
    }
}
