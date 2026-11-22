package dev.cogitor.signal.detect;

/**
 * Attachment metadata extracted from the MIME structure.
 */
public record AttachmentInfo(String fileName, String contentType, long size) {
}
