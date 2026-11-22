package dev.cogitor.signal.mcp.tool;

import java.util.Map;

/**
 * The body of a tool: run the operation, return the object the caller should see.
 *
 * <p>Throwing is the normal way to report a problem. A {@link McpToolException} carries a message code, any
 * other exception is reported as an internal failure by {@link McpToolRegistry}, which is what keeps a broken
 * tool from turning into a protocol error the client cannot read.
 */
@FunctionalInterface
public interface McpToolHandler {

    Map<String, Object> apply(McpArgs args) throws Exception;
}
