package dev.cogitor.signal.domain;

import lombok.Builder;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * A configured mail source. The password never leaves this object in plain text:
 * {@link #secretCipher()} holds the AES-GCM envelope produced by {@code PasswordCipher}.
 *
 * <p>{@code toBuilder} exists for copy-with-modification ({@link #toBuilder()} keeps a single field
 * change from turning into twenty-one positional arguments). Rows read from the database are still
 * built through the canonical constructor on purpose: it fails to compile when a component is added,
 * whereas a builder would silently default the new one.
 */
@Builder(toBuilder = true)
public record MailAccount(
        Long id,
        String name,
        Protocol protocol,
        String host,
        int port,
        String username,
        String secretCipher,
        SecurityMode security,
        String authType,
        String mailboxList,
        String extraProps,
        int pollIntervalSec,
        int readBatchSize,
        PostAction postAction,
        boolean enabled,
        Instant lastPollAt,
        Instant lastSuccessAt,
        String lastError,
        Instant createdAt,
        Instant updatedAt,
        long version) {

    public enum Protocol {IMAP, POP3}

    public enum SecurityMode {SSL, STARTTLS, NONE}

    public enum PostAction {KEEP, MARK_SEEN, DELETE}

    /**
     * IMAP accounts may watch several folders (comma separated); POP3 always exposes a single INBOX.
     */
    public List<String> mailboxes() {
        if (protocol == Protocol.POP3) {
            return List.of("INBOX");
        }
        if (mailboxList == null || mailboxList.isBlank()) {
            return List.of("INBOX");
        }
        return Arrays.stream(mailboxList.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toList();
    }

    public boolean isImap() {
        return protocol == Protocol.IMAP;
    }

    public static int defaultPort(Protocol protocol, SecurityMode security) {
        return switch (protocol) {
            case IMAP -> security == SecurityMode.SSL ? 993 : 143;
            case POP3 -> security == SecurityMode.SSL ? 995 : 110;
        };
    }
}
