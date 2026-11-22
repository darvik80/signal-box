package dev.cogitor.signal.domain;

import java.time.Instant;

/**
 * A virtual (logical) folder messages are sorted into. System folders cannot be deleted.
 */
public record VirtualFolder(
        Long id,
        String code,
        String name,
        String description,
        boolean system,
        int sortOrder,
        Instant createdAt
) {
}
