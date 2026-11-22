package dev.cogitor.signal.mcp.tool;

import java.util.List;

/**
 * A group of tools around one area of the application: accounts, messages, folders, rules, processors, jobs.
 *
 * <p>Every provider is a thin adapter over the services the UI already uses. Nothing is re-implemented here,
 * which is what keeps the MCP surface and the browser surface from drifting apart.
 */
public interface McpToolProvider {

    List<McpTool> tools();
}
