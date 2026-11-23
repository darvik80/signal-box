package dev.cogitor.signal.domain;

/**
 * A folder assignment produced by a detector or a rule.
 *
 * @param folderId   target virtual folder
 * @param label      origin of the match, e.g. {@code DETECTOR:attachment} or {@code RULE:12}
 * @param reason     human readable explanation shown in the UI
 * @param confidence soft score, {@code 1.0} for deterministic matches
 * @param reviewStatus the triage the match sets, {@code null} when the match only files the message
 */
public record Detection(long folderId, String label, String reason, double confidence,
                        MailMessage.ReviewStatus reviewStatus) {

    /**
     * A built-in detector sorts by one signal of the message and leaves the reading of it to a person; only a
     * rule, which its author writes, can decide that a message needs no look.
     */
    public Detection(long folderId, String label, String reason, double confidence) {
        this(folderId, label, reason, confidence, null);
    }

    public boolean fromRule() {
        return label.startsWith("RULE:");
    }
}
