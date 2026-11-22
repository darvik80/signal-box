package dev.cogitor.signal.web;

import dev.cogitor.signal.batch.JobLaunchService;
import dev.cogitor.signal.detect.AttachmentInfo;
import dev.cogitor.signal.detect.MailContext;
import dev.cogitor.signal.detect.MailContextFactory;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.EmlStore;
import dev.cogitor.signal.repository.MessageFilter;
import dev.cogitor.signal.repository.MessageFolderRepository;
import dev.cogitor.signal.repository.MessageFolderRepository.FolderLink;
import dev.cogitor.signal.repository.MessageRepository;
import dev.cogitor.signal.repository.ProcessingEventRepository;
import dev.cogitor.signal.repository.ProcessingEventRepository.EventView;
import jakarta.mail.MessagingException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Read and triage side of the message browser: paged search, the message card and the bulk actions.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MessageQueryService {

    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 200;
    /** Ceiling of one "reprocess this filter" click: a batch that big belongs in a scheduled run. */
    public static final int MAX_BULK_REPROCESS = 5000;
    public static final int DEFAULT_BULK_REPROCESS = 500;

    private final MessageRepository messages;
    private final MessageFolderRepository messageFolders;
    private final ProcessingEventRepository events;
    private final JobLaunchService launchService;
    private final MailContextFactory contextFactory;
    private final EmlStore emlStore;
    private final MessageContentView contentView;
    private final MailHtmlView htmlView;
    private final UiText text;

    public MessagePage search(MessageFilter filter, int page, int size) {
        int pageSize = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        int currentPage = Math.max(page, 1);
        long total = messages.count(filter);
        int totalPages = (int) Math.max(1, (total + pageSize - 1) / pageSize);
        List<MailMessage> found = messages.findPage(filter, pageSize, (currentPage - 1) * pageSize);
        Map<Long, List<FolderLink>> folders = messageFolders.findForMessages(found.stream().map(MailMessage::id).toList());
        List<MessageRow> rows = found.stream()
                .map(message -> new MessageRow(message, folders.getOrDefault(message.id(), List.of())))
                .toList();
        return new MessagePage(rows, currentPage, pageSize, total, totalPages);
    }

    public MailMessage require(long id) {
        return messages.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.message.notFound", id)));
    }

    public MessageDetail detail(long id) {
        MailMessage message = require(id);
        boolean stored = emlStore.exists(message.emlPath());
        String preview = null;
        String rendered = "";
        boolean html = false;
        List<AttachmentInfo> attachments = List.of();
        if (stored) {
            byte[] raw = emlStore.read(message.emlPath());
            try {
                MailContext context = contextFactory.create(raw, message.receivedAt());
                preview = context.plainText() != null ? context.plainText() : context.searchableText();
                html = context.hasHtml();
                attachments = context.attachments();
                rendered = html ? render(id, raw) : "";
            } catch (RuntimeException e) {
                log.warn("Unable to parse stored EML of message {}: {}", id, e.toString());
                preview = text.of("error.message.parseFailed", e.getMessage());
            }
        }
        return new MessageDetail(message, messageFolders.findByMessage(id), events.findByMessage(id),
                preview, html, attachments, stored, rendered);
    }

    public void updateReviewStatus(Collection<Long> ids, MailMessage.ReviewStatus status) {
        messages.updateReviewStatus(ids, status);
    }

    public void assignFolder(Collection<Long> ids, long folderId) {
        String reason = text.of("reason.manualAssignment");
        for (Long id : ids) {
            messageFolders.assign(id, folderId, "MANUAL", 1.0, reason);
        }
    }

    public void removeFolder(long messageId, long folderId) {
        messageFolders.remove(messageId, folderId);
    }

    /**
     * Puts the message back into the {@code RECEIVED} queue and runs the classification job.
     */
    public JobLaunchService.LaunchOutcome reprocess(Collection<Long> ids) {
        messages.scheduleReprocess(ids);
        return launchService.launchPending("ui");
    }

    /**
     * Reprocesses everything the browser filter currently shows, newest first.
     *
     * @param limit how many messages to queue at most; clamped into {@code 1..}{@link #MAX_BULK_REPROCESS}
     */
    public BulkReprocess reprocessFilter(MessageFilter filter, int limit) {
        int cap = Math.min(Math.max(limit, 1), MAX_BULK_REPROCESS);
        long matched = messages.count(filter);
        if (matched == 0) {
            return new BulkReprocess(0, 0, null);
        }
        List<Long> ids = messages.findIdsMatching(filter, (int) Math.min(matched, cap));
        return new BulkReprocess(ids.size(), matched, reprocess(ids));
    }

    /**
     * @param queued  messages that were put back into the queue
     * @param matched total number of messages the filter selects
     * @param outcome the job launch, {@code null} when nothing was queued
     */
    public record BulkReprocess(int queued, long matched, JobLaunchService.LaunchOutcome outcome) {

        public boolean truncated() {
            return queued < matched;
        }
    }

    public byte[] rawEml(long id) {
        MailMessage message = require(id);
        if (!emlStore.exists(message.emlPath())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, text.of("error.eml.missing"));
        }
        return emlStore.read(message.emlPath());
    }

    /**
     * One body part of a message as stored, beyond the limit the preview of the card is cut at.
     *
     * @param html {@code true} for the HTML part, {@code false} for the plain text one
     */
    public String body(long id, boolean html) {
        try {
            return contentView.body(rawEml(id), html).content();
        } catch (MessagingException | IOException e) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
                    text.of("error.message.parseFailed", e.getMessage()));
        }
    }

    /**
     * An image the message carries inside itself, which is what a {@code cid:} reference in a body points at.
     */
    public MessageContentView.AttachmentPayload inlineImage(long id, String cid) {
        try {
            MessageContentView.AttachmentPayload payload = contentView.inlineImage(rawEml(id), cid);
            if (payload == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, text.of("error.attachment.notFound", cid));
            }
            return payload;
        } catch (MessagingException | IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    text.of("error.attachment.unreadable", e.getMessage()));
        }
    }

    /**
     * The HTML part as markup the page can carry. A body that cannot be read is no reason to fail the card: the
     * plain text preview is still there, and the original is one download away.
     */
    private String render(long id, byte[] raw) {
        try {
            MessageContentView.Body body = contentView.body(raw, true);
            return htmlView.render(id, body.content(), body.inlineCids());
        } catch (MessagingException | IOException | RuntimeException e) {
            log.warn("Unable to render the HTML body of message {}: {}", id, e.toString());
            return "";
        }
    }

    public MessageContentView.AttachmentPayload attachment(long id, int index) {
        MailMessage message = require(id);
        if (!emlStore.exists(message.emlPath())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, text.of("error.eml.missing"));
        }
        try {
            MessageContentView.AttachmentPayload payload = contentView.attachment(emlStore.read(message.emlPath()), index);
            if (payload == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.attachment.notFound", index));
            }
            return payload;
        } catch (MessagingException | IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    text.of("error.attachment.unreadable", e.getMessage()));
        }
    }

    public record MessageRow(MailMessage message, List<FolderLink> folders) {
    }

    public record MessagePage(List<MessageRow> items, int page, int size, long total, int totalPages) {

        public boolean hasPrevious() {
            return page > 1;
        }

        public boolean hasNext() {
            return page < totalPages;
        }
    }

    public record MessageDetail(MailMessage message, List<FolderLink> folders, List<EventView> events,
                                String previewText, boolean htmlBody, List<AttachmentInfo> attachments,
                                boolean emlStored, String htmlPreview) {

        public boolean noPreview() {
            return previewText == null || previewText.isBlank();
        }

        /** Whether the card has a body to render rather than only a body to read as text. */
        public boolean hasHtmlPreview() {
            return htmlPreview != null && !htmlPreview.isBlank();
        }
    }
}
