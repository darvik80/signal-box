package dev.cogitor.signal.mcp;

import dev.cogitor.signal.domain.TokenScope;

import java.util.Set;

/**
 * The caller of an authenticated MCP request: which token was presented and what it may do.
 *
 * <p>Carried from the servlet filter into the protocol layer through the transport context, because tool
 * handlers run on a transport thread where the servlet request is no longer reachable.
 */
public record McpPrincipal(Long tokenId, String tokenName, Set<TokenScope> scopes) {

    public boolean grants(TokenScope scope) {
        return tokenId != null && scopes.contains(scope);
    }
}
