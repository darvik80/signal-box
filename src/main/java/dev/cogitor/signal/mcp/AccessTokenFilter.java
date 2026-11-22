package dev.cogitor.signal.mcp;

import dev.cogitor.signal.domain.TokenScope;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.util.Json;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Bearer authentication of the MCP endpoint.
 *
 * <p>A token carries the scopes recorded on its row and nothing more: the authorities placed in the security
 * context are {@code SCOPE_<name>}, so the UI and {@code /actuator} keep requiring the signed-in
 * administrator. A request without a usable token is answered here with {@code 401} and JSON; it never
 * reaches the protocol servlet and is never redirected to the sign-in page of the browser flow.
 */
@Slf4j
@RequiredArgsConstructor
public class AccessTokenFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";
    private static final String TOKEN_HEADER = "X-API-Key";

    private final ApiTokenService tokens;
    private final UiText text;
    private final String endpoint;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !isEndpoint(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String presented = secretOf(request);
        Optional<McpPrincipal> caller = tokens.authenticate(presented);
        if (caller.isEmpty()) {
            reject(request, response, presented != null);
            return;
        }
        McpPrincipal principal = caller.get();
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext scoped = SecurityContextHolder.createEmptyContext();
        scoped.setAuthentication(authentication(principal));
        SecurityContextHolder.setContext(scoped);
        try {
            request.setAttribute(McpContext.REQUEST_ATTRIBUTE, principal);
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    /**
     * The endpoint answers JSON, so an unauthenticated call must not be turned into the sign-in page.
     */
    private void reject(HttpServletRequest request, HttpServletResponse response, boolean presented)
            throws IOException {
        log.debug("Rejected MCP request to {} from {}: {}", request.getRequestURI(), request.getRemoteAddr(),
                presented ? "unknown, disabled or expired token" : "no token presented");
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, BEARER.strip());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(Json.write(Map.of("error",
                text.of(presented ? "error.token.invalid" : "error.token.required"))));
    }

    /**
     * Accepts the standard {@code Authorization} header and, for clients that cannot set headers,
     * {@code X-API-Key}.
     */
    private static String secretOf(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            String secret = header.substring(BEARER.length()).trim();
            if (!secret.isEmpty()) {
                return secret;
            }
        }
        String key = request.getHeader(TOKEN_HEADER);
        return key == null || key.isBlank() ? null : key.trim();
    }

    /**
     * The mapping of the transport servlet is exact, so the check has to be exact too. A suffix comparison
     * would also claim the settings page {@code /settings/mcp}, which the signed-in operator has to reach.
     */
    private boolean isEndpoint(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path == null) {
            return false;
        }
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && path.startsWith(context)) {
            path = path.substring(context.length());
        }
        if (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path.equals(endpoint);
    }

    private static Authentication authentication(McpPrincipal caller) {
        List<SimpleGrantedAuthority> authorities = new ArrayList<>();
        authorities.add(new SimpleGrantedAuthority("ROLE_MCP"));
        for (TokenScope scope : caller.scopes()) {
            authorities.add(new SimpleGrantedAuthority("SCOPE_" + scope.name()));
        }
        return new UsernamePasswordAuthenticationToken(caller, caller.tokenId(), authorities);
    }
}
