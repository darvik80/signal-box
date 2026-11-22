package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.domain.TokenScope;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mcp.McpContext;
import dev.cogitor.signal.mcp.McpPrincipal;
import dev.cogitor.signal.util.Json;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncListFilter;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns the declared tools into protocol specifications and guards every call.
 *
 * <p>Two rules are enforced here rather than in the handlers, because a tool that forgets them must not become
 * a security hole: the scope of the presented token is checked before the handler runs, and a result larger
 * than {@code signalbox.mcp.max-output-chars} is refused instead of overflowing the client context.
 *
 * <p>A hidden tool is only hidden from {@code tools/list}; the scope check on the call is what actually denies
 * it, so a client that guesses a name cannot do more than its token allows.
 */
@Slf4j
@Component
public class McpToolRegistry {

    /** Every result is a JSON object; the members are described by the tool itself, not by a schema. */
    private static final Map<String, Object> OUTPUT_SCHEMA = Map.of("type", "object", "additionalProperties", true);

    private final UiText text;
    private final int outputLimit;
    private final Map<String, McpTool> tools = new LinkedHashMap<>();
    private final List<McpServerFeatures.SyncToolSpecification> specifications;

    public McpToolRegistry(List<McpToolProvider> providers, UiText text, AppProperties properties) {
        this.text = text;
        this.outputLimit = properties.mcp().outputLimit();
        providers.stream().flatMap(provider -> provider.tools().stream()).forEach(this::register);
        this.specifications = tools.values().stream().map(this::specification).toList();
        log.info("Published {} MCP tools (output limit {} characters)", tools.size(), outputLimit);
    }

    /**
     * The catalogue in declaration order, which is what the settings page renders as a scope legend.
     */
    public List<McpTool> catalogue() {
        return List.copyOf(tools.values());
    }

    public List<McpServerFeatures.SyncToolSpecification> specifications() {
        return specifications;
    }

    /**
     * Hides the tools the caller's token cannot use from {@code tools/list}.
     */
    public McpSyncListFilter<McpSchema.Tool> visibility() {
        return (context, described) -> {
            McpTool declared = tools.get(described.name());
            return declared == null || McpContext.grants(context, declared.scope());
        };
    }

    private void register(McpTool tool) {
        McpTool previous = tools.putIfAbsent(tool.name(), tool);
        if (previous != null) {
            throw new IllegalStateException("Duplicate MCP tool name: " + tool.name());
        }
    }

    private McpServerFeatures.SyncToolSpecification specification(McpTool tool) {
        McpSchema.Tool described = McpSchema.Tool.builder(tool.name(), inputSchema(tool))
                .description(text.of(tool.descriptionCode()))
                .outputSchema(OUTPUT_SCHEMA)
                .annotations(annotations(tool))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(described)
                .callHandler((exchange, request) -> call(tool, exchange.transportContext(), request))
                .build();
    }

    private Map<String, Object> inputSchema(McpTool tool) {
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (McpParam param : tool.params()) {
            properties.put(param.name(), param.schema(text));
            if (param.required()) {
                required.add(param.name());
            }
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        return schema;
    }

    private static McpSchema.ToolAnnotations annotations(McpTool tool) {
        return McpSchema.ToolAnnotations.builder()
                .readOnlyHint(tool.readOnly())
                .destructiveHint(tool.destructive())
                // running a job or polling a mailbox reaches out of the application
                .openWorldHint(tool.scope() == TokenScope.RUN)
                .build();
    }

    private McpSchema.CallToolResult call(McpTool tool, McpTransportContext context,
                                          McpSchema.CallToolRequest request) {
        McpPrincipal caller = McpContext.principal(context);
        if (!caller.grants(tool.scope())) {
            log.debug("Token '{}' called {} without the {} scope", caller.tokenName(), tool.name(), tool.scope());
            return failure(text.of("error.token.scopeRequired", tool.scope().name()));
        }
        try {
            return success(tool.handler().apply(new McpArgs(caller, request.arguments())));
        } catch (McpToolException e) {
            return failure(e.reference().resolve(text));
        } catch (ResponseStatusException e) {
            // the services already report failures as user texts; a protocol caller gets the same one
            return failure(e.getReason() == null ? text.of("error.tool.failed", tool.name()) : e.getReason());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure(text.of("error.tool.interrupted"));
        } catch (Exception e) {
            log.warn("MCP tool {} failed", tool.name(), e);
            return failure(text.of("error.tool.failed", tool.name()));
        }
    }

    private McpSchema.CallToolResult success(Map<String, Object> result) {
        Map<String, Object> body = result == null ? new LinkedHashMap<>() : result;
        String json = Json.write(body);
        if (json.length() > outputLimit) {
            return failure(text.of("error.tool.tooLarge", outputLimit));
        }
        return McpSchema.CallToolResult.builder()
                .addTextContent(json)
                .structuredContent(body)
                .isError(false)
                .build();
    }

    private static McpSchema.CallToolResult failure(String reason) {
        return McpSchema.CallToolResult.builder().addTextContent(reason).isError(true).build();
    }
}
