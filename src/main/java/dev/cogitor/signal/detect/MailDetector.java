package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.Detection;

import java.util.List;

/**
 * A pluggable classifier. Settings (order, on/off, target folder, params) come from the
 * {@code processor_config} table and are edited in the UI.
 */
public interface MailDetector {

    /**
     * Stable key used in {@code processor_config.processor_key}; never change it for existing detectors.
     */
    String key();

    /**
     * Code of the detector title shown on the processors page. The wording itself lives in
     * {@code messages.properties}; only the reference is carried here.
     */
    String nameCode();

    /**
     * Code of the one line explanation rendered under the title.
     */
    default String descriptionCode() {
        return "";
    }

    default String defaultParamsJson() {
        return "{}";
    }

    /**
     * Whether a match is filed into the {@code targetFolderId} of the detector settings. A detector that works
     * that way classifies nothing while no folder is chosen, which the processors page and the MCP tools report
     * instead of failing silently. Detectors carrying a folder of their own per match - the rules of the Rules
     * page - answer {@code false}.
     */
    default boolean usesTargetFolder() {
        return true;
    }

    List<Detection> detect(MailContext context, DetectorSettings settings);
}
