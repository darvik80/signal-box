package dev.cogitor.signal.domain;

/**
 * A folder assignment produced by a detector or a rule.
 *
 * @param folderId   target virtual folder
 * @param label      origin of the match, e.g. {@code DETECTOR:attachment} or {@code RULE:12}
 * @param reason     human readable explanation shown in the UI
 * @param confidence soft score, {@code 1.0} for deterministic matches
 */
public record Detection(long folderId, String label, String reason, double confidence) {

    public boolean fromRule() {
        return label.startsWith("RULE:");
    }
}
