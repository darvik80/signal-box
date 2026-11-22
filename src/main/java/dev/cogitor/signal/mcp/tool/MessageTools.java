package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.batch.JobLaunchService;
import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.MessageFilter;
import dev.cogitor.signal.web.MessageQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The message browser: search, the message card, triage, folder assignment, reprocessing and the stored
 * attachments.
 */
@Component
@RequiredArgsConstructor
public class MessageTools implements McpToolProvider {

    private final MessageQueryService messages;
    private final AppProperties properties;
    private final UiText text;

    @Override
    public List<McpTool> tools() {
        return List.of(
                McpTool.read("messages_search", "tool.messages.search", args ->
                        McpRows.view(messages.search(filter(args), args.integer("page", 1),
                                args.integer("size", MessageQueryService.DEFAULT_PAGE_SIZE))),
                        FILTER_FIELDS),

                McpTool.read("messages_get", "tool.messages.get", args -> detail(args.requiredId("id")),
                        McpParam.integer("id", true, "tool.param.id")),

                McpTool.read("messages_body", "tool.messages.body", args -> {
                    long id = args.requiredId("id");
                    String part = args.text("part", "text").toLowerCase(Locale.ROOT);
                    String body = messages.body(id, part.equals("html"));
                    int limit = properties.mcp().outputLimit();
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", id);
                    row.put("part", part);
                    row.put("length", body == null ? 0 : body.length());
                    row.put("truncated", body != null && body.length() > limit);
                    row.put("body", McpRows.truncate(body, limit));
                    return row;
                },
                        McpParam.integer("id", true, "tool.param.id"),
                        McpParam.choice("part", false, "tool.param.part", "text", "html")),

                McpTool.write("messages_review", "tool.messages.review", args -> {
                    List<Long> ids = args.ids("ids");
                    MailMessage.ReviewStatus status = args.choice("status", MailMessage.ReviewStatus.class);
                    if (status == null) {
                        throw new McpToolException("error.tool.argumentMissing", "status");
                    }
                    messages.updateReviewStatus(ids, status);
                    return Map.of("message", text.of("flash.message.reviewStatusCount", ids.size(), status.name()),
                            "ids", ids, "reviewStatus", status.name());
                },
                        McpParam.integers("ids", true, "tool.param.ids"),
                        McpParam.choice("status", true, "tool.param.reviewStatus",
                                MailMessage.ReviewStatus.class)),

                McpTool.write("messages_assign", "tool.messages.assign", args -> {
                    List<Long> ids = args.ids("ids");
                    long folderId = args.requiredId("folderId");
                    messages.assignFolder(ids, folderId);
                    return Map.of("message", text.of("flash.message.folderLinked", ids.size()),
                            "ids", ids, "folderId", folderId);
                },
                        McpParam.integers("ids", true, "tool.param.ids"),
                        McpParam.integer("folderId", true, "tool.param.folderId")),

                McpTool.write("messages_unassign", "tool.messages.unassign", args -> {
                    long id = args.requiredId("id");
                    long folderId = args.requiredId("folderId");
                    messages.removeFolder(id, folderId);
                    return Map.of("message", text.of("flash.message.folderRemoved"), "id", id,
                            "folderId", folderId);
                },
                        McpParam.integer("id", true, "tool.param.id"),
                        McpParam.integer("folderId", true, "tool.param.folderId")),

                McpTool.run("messages_reprocess", "tool.messages.reprocess", args ->
                        outcome(messages.reprocess(args.ids("ids"))),
                        McpParam.integers("ids", true, "tool.param.ids")),

                McpTool.run("messages_reprocess_filter", "tool.messages.reprocessFilter", args -> {
                    var bulk = messages.reprocessFilter(filter(args),
                            args.integer("limit", MessageQueryService.DEFAULT_BULK_REPROCESS));
                    Map<String, Object> row = outcome(bulk.outcome());
                    row.put("queued", bulk.queued());
                    row.put("matched", bulk.matched());
                    row.put("truncated", bulk.truncated());
                    if (bulk.truncated()) {
                        row.put("warning", text.of("flash.message.reprocessCapped", bulk.queued(), bulk.matched()));
                    }
                    return row;
                }, FILTER_FIELDS),

                McpTool.read("messages_eml", "tool.messages.eml", args ->
                        payload(messages.rawEml(args.requiredId("id")), "eml"),
                        McpParam.integer("id", true, "tool.param.id")),

                McpTool.read("messages_attachment", "tool.messages.attachment", args -> {
                    var attachment = messages.attachment(args.requiredId("id"), args.integer("index", 0));
                    Map<String, Object> row = payload(attachment.bytes(), "attachment");
                    row.put("fileName", attachment.fileNameOrFallback(args.integer("index", 0)));
                    row.put("contentType", attachment.contentType());
                    row.put("index", args.integer("index", 0));
                    return row;
                },
                        McpParam.integer("id", true, "tool.param.id"),
                        McpParam.integer("index", false, "tool.param.index")));
    }

    /**
     * The criteria of the message browser, shared by the search and by the bulk reprocess that follows them.
     */
    private static final List<McpParam> FILTER_FIELDS = List.of(
            McpParam.integer("accountId", false, "tool.param.accountId"),
            McpParam.integer("folderId", false, "tool.param.folderId"),
            McpParam.choice("state", false, "tool.param.state", MailMessage.State.class),
            McpParam.choice("reviewStatus", false, "tool.param.reviewStatus", MailMessage.ReviewStatus.class),
            McpParam.string("sender", false, "tool.param.sender"),
            McpParam.string("subject", false, "tool.param.subject"),
            McpParam.string("since", false, "tool.param.since"),
            McpParam.string("until", false, "tool.param.until"),
            McpParam.integer("page", false, "tool.param.page"),
            McpParam.integer("size", false, "tool.param.size"));

    private MessageFilter filter(McpArgs args) {
        return MessageFilter.builder()
                .accountId(args.id("accountId"))
                .folderId(args.id("folderId"))
                .state(args.choice("state", MailMessage.State.class))
                .reviewStatus(args.choice("reviewStatus", MailMessage.ReviewStatus.class))
                .sender(args.string("sender"))
                .subject(args.string("subject"))
                .since(args.instant("since"))
                .until(args.instant("until"))
                .build();
    }

    private Map<String, Object> detail(long id) {
        MessageQueryService.MessageDetail card = messages.detail(id);
        int limit = properties.mcp().outputLimit();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("message", McpRows.view(card.message()));
        row.put("folders", card.folders());
        row.put("events", card.events());
        row.put("attachments", card.attachments());
        row.put("preview", McpRows.truncate(card.previewText(), limit));
        row.put("htmlBody", card.htmlBody());
        row.put("emlStored", card.emlStored());
        return row;
    }

    private static Map<String, Object> outcome(JobLaunchService.LaunchOutcome launch) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("message", launch == null ? null : launch.message());
        row.put("started", launch != null && launch.started());
        row.put("executionId", launch == null ? null : launch.executionId());
        return row;
    }

    /**
     * Binary content travels as base64. The ceiling is the output limit of the endpoint, because a payload that
     * big belongs on disk and not in a model context.
     */
    private Map<String, Object> payload(byte[] bytes, String kind) {
        String encoded = Base64.getEncoder().encodeToString(bytes);
        int limit = properties.mcp().outputLimit();
        if (encoded.length() > limit) {
            throw new McpToolException("error.tool.payloadTooLarge", kind, bytes.length, limit);
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("encoding", "base64");
        row.put("bytes", bytes.length);
        row.put("content", encoded);
        return row;
    }
}
