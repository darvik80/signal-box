package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.MessageFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Message browser: filters, bulk triage actions and the message card.
 */
@Controller
@RequestMapping("/messages")
@RequiredArgsConstructor
public class MessageController {

    private final MessageQueryService messages;
    private final FolderService folders;
    private final AccountService accounts;
    private final UiText text;

    /** The policy that takes an origin away; this Spring version has no constant for the header name. */
    private static final String SANDBOX_HEADER = "Content-Security-Policy";
    private static final String SANDBOX_VALUE = "sandbox";

    /**
     * Where the last filter of this session lives, so arriving at the list without one does not silently widen
     * it back to every message the operator has.
     */
    private static final String FILTER_MEMORY = "messages.filterQuery";
    /** A request carrying any of these came from the filter form, a page link or a link that means a filter. */
    private static final List<String> FILTER_PARAMS =
            List.of("folderId", "accountId", "state", "reviewStatus", "sender", "subject", "since", "until", "page");

    @GetMapping
    public String list(@RequestParam(required = false) Long folderId,
                       @RequestParam(required = false) Long accountId,
                       @RequestParam(required = false) String state,
                       @RequestParam(required = false) String reviewStatus,
                       @RequestParam(required = false) String sender,
                       @RequestParam(required = false) String subject,
                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate since,
                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate until,
                       @RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "false") boolean reset,
                       HttpServletRequest request,
                       HttpSession session,
                       Model model) {
        if (reset) {
            session.removeAttribute(FILTER_MEMORY);
        } else if (!carriesFilter(request)) {
            // An address that names no filter is an arrival, not a request: bulk triage lands here, as does the
            // navigation and the "back to list" of a card. Sending the browser to the remembered address keeps
            // the filter out of every redirect that would otherwise have to carry it.
            String remembered = (String) session.getAttribute(FILTER_MEMORY);
            if (remembered != null && !remembered.isEmpty()) {
                return "redirect:/messages?" + remembered;
            }
        }
        MessageFilter filter = filterOf(folderId, accountId, state, reviewStatus, sender, subject, since, until);
        session.setAttribute(FILTER_MEMORY, params(filter, since, until, page));
        model.addAttribute("page", messages.search(filter, page, MessageQueryService.DEFAULT_PAGE_SIZE));
        model.addAttribute("filter", filter);
        model.addAttribute("folders", folders.findAll());
        model.addAttribute("accounts", accounts.findAll());
        model.addAttribute("states", MailMessage.State.values());
        model.addAttribute("reviewStatuses", MailMessage.ReviewStatus.values());
        model.addAttribute("since", since);
        model.addAttribute("until", until);
        model.addAttribute("maxBulkReprocess", MessageQueryService.MAX_BULK_REPROCESS);
        model.addAttribute("query", query(filter, since, until));
        return "messages/list";
    }

    @GetMapping("/{id}")
    public String detail(@PathVariable long id, Model model) {
        model.addAttribute("detail", messages.detail(id));
        model.addAttribute("folders", folders.findAll());
        model.addAttribute("reviewStatuses", MailMessage.ReviewStatus.values());
        return "messages/detail";
    }

    @PostMapping("/{id}/review")
    public String review(@PathVariable long id, @RequestParam MailMessage.ReviewStatus status,
                         RedirectAttributes redirect) {
        messages.updateReviewStatus(List.of(id), status);
        redirect.addFlashAttribute("message", text.of("flash.message.reviewStatus", status));
        return "redirect:/messages/" + id;
    }

    @PostMapping("/{id}/folders")
    public String assignFolder(@PathVariable long id, @RequestParam long folderId, RedirectAttributes redirect) {
        messages.assignFolder(List.of(id), folderId);
        redirect.addFlashAttribute("message", text.of("flash.message.folderAssigned"));
        return "redirect:/messages/" + id;
    }

    @PostMapping("/{id}/folders/{folderId}/delete")
    public String removeFolder(@PathVariable long id, @PathVariable long folderId, RedirectAttributes redirect) {
        messages.removeFolder(id, folderId);
        redirect.addFlashAttribute("message", text.of("flash.message.folderRemoved"));
        return "redirect:/messages/" + id;
    }

    @PostMapping("/{id}/reprocess")
    public String reprocess(@PathVariable long id, RedirectAttributes redirect) {
        DashboardController.flash(redirect, messages.reprocess(List.of(id)));
        return "redirect:/messages/" + id;
    }

    @GetMapping("/{id}/eml")
    public ResponseEntity<ByteArrayResource> downloadEml(@PathVariable long id) {
        byte[] raw = messages.rawEml(id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, attachment("message-" + id + ".eml"))
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(new ByteArrayResource(raw));
    }

    @GetMapping("/{id}/attachments/{index}")
    public ResponseEntity<ByteArrayResource> downloadAttachment(@PathVariable long id, @PathVariable int index) {
        MessageContentView.AttachmentPayload payload = messages.attachment(id, index);
        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(payload.contentType());
        } catch (RuntimeException e) {
            mediaType = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, attachment(payload.fileNameOrFallback(index)))
                .contentType(mediaType)
                .body(new ByteArrayResource(payload.bytes()));
    }

    /**
     * An image the message carries inside itself, which is what a {@code cid:} reference of a rendered body asks
     * for. Only images are served, and only to a reader who is already looking at that message.
     *
     * <p>The response is sandboxed because a picture is not always a picture: an SVG opened as a document of its
     * own can run script, and that script would belong to this application. Sandboxing takes the origin away.
     */
    @GetMapping("/{id}/inline")
    public ResponseEntity<ByteArrayResource> inlineImage(@PathVariable long id, @RequestParam String cid) {
        MessageContentView.AttachmentPayload payload = messages.inlineImage(id, cid);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().build().toString())
                .header(SANDBOX_HEADER, SANDBOX_VALUE)
                .contentType(MediaType.parseMediaType(payload.contentType()))
                .body(new ByteArrayResource(payload.bytes()));
    }

    @PostMapping("/reprocess-filter")
    public String reprocessFilter(@RequestParam(required = false) Long folderId,
                                  @RequestParam(required = false) Long accountId,
                                  @RequestParam(required = false) String state,
                                  @RequestParam(required = false) String reviewStatus,
                                  @RequestParam(required = false) String sender,
                                  @RequestParam(required = false) String subject,
                                  @RequestParam(required = false)
                                  @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate since,
                                  @RequestParam(required = false)
                                  @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate until,
                                  @RequestParam(defaultValue = "" + MessageQueryService.DEFAULT_BULK_REPROCESS)
                                  int limit,
                                  RedirectAttributes redirect) {
        MessageFilter filter = filterOf(folderId, accountId, state, reviewStatus, sender, subject, since, until);
        String back = "redirect:/messages" + query(filter, since, until);
        MessageQueryService.BulkReprocess result = messages.reprocessFilter(filter, limit);
        if (result.queued() == 0) {
            redirect.addFlashAttribute("error", text.of("flash.message.reprocessNone"));
            return back;
        }
        DashboardController.flash(redirect, result.outcome());
        if (result.truncated()) {
            redirect.addFlashAttribute("message",
                    text.of("flash.message.reprocessCapped", result.queued(), result.matched()));
        }
        return back;
    }

    @PostMapping("/bulk")
    public String bulk(@RequestParam(name = "ids", required = false) List<Long> ids,
                       @RequestParam String action,
                       @RequestParam(required = false) Long folderId,
                       @RequestParam(required = false) MailMessage.ReviewStatus status,
                       RedirectAttributes redirect) {
        if (ids == null || ids.isEmpty()) {
            redirect.addFlashAttribute("error", text.of("flash.message.noSelection"));
            return "redirect:/messages";
        }
        switch (action) {
            case "REVIEW_STATUS" -> {
                MailMessage.ReviewStatus target = status == null ? MailMessage.ReviewStatus.IN_REVIEW : status;
                messages.updateReviewStatus(ids, target);
                redirect.addFlashAttribute("message",
                        text.of("flash.message.reviewStatusCount", ids.size(), target));
            }
            case "ASSIGN_FOLDER" -> {
                if (folderId == null) {
                    redirect.addFlashAttribute("error", text.of("flash.message.noFolder"));
                } else {
                    messages.assignFolder(ids, folderId);
                    redirect.addFlashAttribute("message", text.of("flash.message.folderLinked", ids.size()));
                }
            }
            case "REPROCESS" -> DashboardController.flash(redirect, messages.reprocess(ids));
            default -> redirect.addFlashAttribute("error", text.of("flash.message.unknownAction", action));
        }
        return "redirect:/messages";
    }

    private static String attachment(String fileName) {
        return ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build().toString();
    }

    /**
     * The browser filter, shared by the list page and the bulk actions that have to keep it.
     * Unknown enum values degrade to "no filter" instead of failing the request.
     */
    private static MessageFilter filterOf(Long folderId, Long accountId, String state, String reviewStatus,
                                          String sender, String subject, LocalDate since, LocalDate until) {
        return MessageFilter.builder()
                .accountId(accountId)
                .folderId(folderId)
                .state(enumOf(state, MailMessage.State.class))
                .reviewStatus(enumOf(reviewStatus, MailMessage.ReviewStatus.class))
                .sender(sender)
                .subject(subject)
                .since(startOfDay(since))
                .until(endOfDay(until))
                .build();
    }

    private static Instant startOfDay(LocalDate date) {
        return date == null ? null : date.atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private static Instant endOfDay(LocalDate date) {
        return date == null ? null : date.atTime(23, 59, 59).toInstant(ZoneOffset.UTC);
    }

    private static <E extends Enum<E>> E enumOf(String value, Class<E> type) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Rebuilds the filter as a query string so pagination keeps the current selection.
     */
    private static String query(MessageFilter filter, LocalDate since, LocalDate until) {
        String params = params(filter, since, until, 1);
        return params.isEmpty() ? "" : "?" + params;
    }

    /**
     * The filter as request parameters, without the leading {@code ?}, and with the page the operator is on
     * whenever that page is not the first - enough to ask for the same list again.
     */
    private static String params(MessageFilter filter, LocalDate since, LocalDate until, int page) {
        StringBuilder query = new StringBuilder();
        append(query, "folderId", filter.folderId());
        append(query, "accountId", filter.accountId());
        append(query, "state", filter.state());
        append(query, "reviewStatus", filter.reviewStatus());
        append(query, "sender", filter.sender());
        append(query, "subject", filter.subject());
        append(query, "since", since);
        append(query, "until", until);
        if (page > 1) {
            append(query, "page", page);
        }
        return query.toString();
    }

    /**
     * Whether this request names a filter at all. The form submits every field, blank ones too, so presence of
     * the name - not its value - is what says "the operator chose this", including the choice of no filter.
     */
    private static boolean carriesFilter(HttpServletRequest request) {
        return FILTER_PARAMS.stream().anyMatch(name -> request.getParameterMap().containsKey(name));
    }

    private static void append(StringBuilder query, String name, Object value) {
        if (value == null || (value instanceof String text && text.isBlank())) {
            return;
        }
        if (!query.isEmpty()) {
            query.append('&');
        }
        query.append(name).append('=').append(URLEncoder.encode(String.valueOf(value), StandardCharsets.UTF_8));
    }
}
