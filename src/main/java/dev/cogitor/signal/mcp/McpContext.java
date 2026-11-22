package dev.cogitor.signal.mcp;

import dev.cogitor.signal.domain.TokenScope;
import io.modelcontextprotocol.common.McpTransportContext;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Map;
import java.util.Set;

/**
 * Hands the authenticated caller from the servlet filter to the protocol layer.
 *
 * <p>The filter runs on the request thread, a tool handler on a transport thread, so the principal cannot
 * travel through a {@code ThreadLocal}. It travels as request attribute first and as an entry of the MCP
 * transport context second, which the SDK hands to every handler.
 */
public final class McpContext {

    /** Request attribute the {@link AccessTokenFilter} sets after a successful token check. */
    public static final String REQUEST_ATTRIBUTE = "signalbox.mcp.principal";

    /** Key of the principal inside {@link McpTransportContext}. */
    public static final String PRINCIPAL = "signalbox.principal";

    /** Stands for an unauthenticated call, so a handler can deny instead of dereferencing null. */
    public static final McpPrincipal ANONYMOUS = new McpPrincipal(null, null, Set.of());

    private McpContext() {
    }

    public static McpTransportContext extract(HttpServletRequest request) {
        Object principal = request.getAttribute(REQUEST_ATTRIBUTE);
        if (principal == null) {
            return McpTransportContext.EMPTY;
        }
        return McpTransportContext.create(Map.of(PRINCIPAL, principal));
    }

    public static McpPrincipal principal(McpTransportContext context) {
        Object value = context == null ? null : context.get(PRINCIPAL);
        return value instanceof McpPrincipal caller ? caller : ANONYMOUS;
    }

    /**
     * Whether the caller of a request may run a tool that needs {@code scope}.
     */
    public static boolean grants(McpTransportContext context, TokenScope scope) {
        return principal(context).grants(scope);
    }
}
