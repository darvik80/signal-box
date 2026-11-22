package dev.cogitor.signal.domain;

import java.time.Instant;
import java.util.Set;

/**
 * A bearer token that grants machine access to the MCP endpoint.
 *
 * <p>Only the SHA-256 fingerprint of the secret is stored ({@link #tokenHash()}); {@link #tokenPrefix()}
 * keeps just enough of it to recognise a token on the settings page. The plain secret exists for a single
 * moment: right after {@code ApiTokenService.create} hands it to the caller.
 *
 * @param scopes comma separated {@link TokenScope} names as stored in {@code api_token.scopes}
 */
public record ApiToken(
        Long id,
        String name,
        String tokenHash,
        String tokenPrefix,
        String scopes,
        boolean enabled,
        Instant expiresAt,
        Instant lastUsedAt,
        Instant createdAt) {

    public Set<TokenScope> granted() {
        return TokenScope.parse(scopes);
    }

    /**
     * A token without an expiry date never expires; the reference time is passed in so the caller decides
     * what "now" means (and a test can pin it).
     */
    public boolean usable(Instant now) {
        return enabled && (expiresAt == null || expiresAt.isAfter(now));
    }

    public boolean grants(TokenScope scope) {
        return granted().contains(scope);
    }

    /**
     * Copy with the fields the settings page may change; the hash and the prefix stay untouched because the
     * secret itself is never edited.
     */
    public ApiToken modify(String name, Set<TokenScope> scopes, boolean enabled, Instant expiresAt) {
        return new ApiToken(id, name, tokenHash, tokenPrefix, TokenScope.format(scopes), enabled,
                expiresAt, lastUsedAt, createdAt);
    }
}
