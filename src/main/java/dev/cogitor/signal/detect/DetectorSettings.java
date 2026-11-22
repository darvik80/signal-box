package dev.cogitor.signal.detect;

import java.util.Map;

/**
 * Effective detector configuration resolved from {@code processor_config}.
 */
public record DetectorSettings(
        String key,
        boolean enabled,
        int priority,
        Long targetFolderId,
        boolean stopOnMatch,
        Map<String, String> params
) {
}
