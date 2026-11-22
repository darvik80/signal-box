package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.domain.TokenScope;

import java.util.Arrays;
import java.util.List;

/**
 * One operation the MCP endpoint offers, described independently of the protocol objects it is finally
 * turned into.
 *
 * <p>Nothing here knows about the SDK: {@link McpToolRegistry} is the only class that maps these records onto
 * tool specifications, which keeps the declarations below readable as a catalogue of the API.
 *
 * @param descriptionCode key of the text a client reads before calling the tool
 * @param destructive     whether the operation removes data the caller cannot get back; reported to the
 *                        client as an annotation, because it may want to ask before proceeding
 */
public record McpTool(
        String name,
        TokenScope scope,
        String descriptionCode,
        List<McpParam> params,
        McpToolHandler handler,
        boolean destructive) {

    public McpTool {
        params = params == null ? List.of() : List.copyOf(params);
    }

    public static McpTool read(String name, String descriptionCode, McpToolHandler handler, McpParam... params) {
        return new McpTool(name, TokenScope.READ, descriptionCode, Arrays.asList(params), handler, false);
    }

    public static McpTool read(String name, String descriptionCode, McpToolHandler handler, List<McpParam> params) {
        return new McpTool(name, TokenScope.READ, descriptionCode, params, handler, false);
    }

    public static McpTool write(String name, String descriptionCode, McpToolHandler handler, McpParam... params) {
        return new McpTool(name, TokenScope.WRITE, descriptionCode, Arrays.asList(params), handler, false);
    }

    /**
     * The same factory for a tool whose parameters are shared with another tool and therefore built as a list.
     */
    public static McpTool write(String name, String descriptionCode, McpToolHandler handler, List<McpParam> params) {
        return new McpTool(name, TokenScope.WRITE, descriptionCode, params, handler, false);
    }

    /**
     * A mutating tool that destroys data; the scope stays {@link TokenScope#WRITE}, there is no separate
     * scope for deletion because a token that may write may also be trusted to delete.
     */
    public static McpTool remove(String name, String descriptionCode, McpToolHandler handler, McpParam... params) {
        return new McpTool(name, TokenScope.WRITE, descriptionCode, Arrays.asList(params), handler, true);
    }

    public static McpTool remove(String name, String descriptionCode, McpToolHandler handler, List<McpParam> params) {
        return new McpTool(name, TokenScope.WRITE, descriptionCode, params, handler, true);
    }

    public static McpTool run(String name, String descriptionCode, McpToolHandler handler, McpParam... params) {
        return new McpTool(name, TokenScope.RUN, descriptionCode, Arrays.asList(params), handler, false);
    }

    public static McpTool run(String name, String descriptionCode, McpToolHandler handler, List<McpParam> params) {
        return new McpTool(name, TokenScope.RUN, descriptionCode, params, handler, false);
    }

    public boolean readOnly() {
        return scope == TokenScope.READ;
    }
}
