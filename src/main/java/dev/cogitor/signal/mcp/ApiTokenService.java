package dev.cogitor.signal.mcp;

import dev.cogitor.signal.domain.ApiToken;
import dev.cogitor.signal.domain.TokenScope;
import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.ApiTokenRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Issues and checks the bearer tokens of the MCP endpoint.
 *
 * <p>A secret is {@code sbx_} plus 32 random Base64url bytes. Only its SHA-256 digest is stored, so the
 * database (and every backup of it) stays useless to an attacker who reads it; the secret is shown once,
 * by {@link #create}, and never retrievable afterwards.
 *
 * <p>{@code last_used_at} is written at most once per minute per token: polling it on every call would add
 * a database write to each MCP request without telling the operator anything more precise.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApiTokenService {

    private static final String SECRET_PREFIX = "sbx_";
    private static final int SECRET_BYTES = 32;
    private static final int DISPLAY_PREFIX_CHARS = 12;
    private static final String NAME_PATTERN = "[A-Za-z0-9][A-Za-z0-9 ._-]{1,62}";
    private static final ChronoUnit EXPIRY_UNIT = ChronoUnit.DAYS;
    private static final long MAX_LIFETIME_DAYS = 3650;
    private static final long USED_STAMP_INTERVAL_SECONDS = 60;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ApiTokenRepository tokens;
    private final UiText text;
    private final Map<Long, Instant> lastStamped = new ConcurrentHashMap<>();

    public List<ApiToken> findAll() {
        return tokens.findAll();
    }

    public ApiToken require(long id) {
        return tokens.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.token.notFound", id)));
    }

    /**
     * Field level checks of the settings form, keyed by property so the controller can forward them to a
     * {@code BindingResult}.
     */
    public Map<String, MessageRef> validate(String name, Set<TokenScope> scopes, Long expiresInDays,
                                            boolean creating) {
        Map<String, MessageRef> errors = new LinkedHashMap<>();
        String trimmed = name == null ? null : name.trim();
        if (trimmed == null || trimmed.isEmpty()) {
            errors.put("name", MessageRef.of("field.token.nameRequired"));
        } else if (!trimmed.matches(NAME_PATTERN)) {
            errors.put("name", MessageRef.of("field.token.namePattern"));
        } else {
            tokens.findByName(trimmed).ifPresent(existing -> {
                if (creating) {
                    errors.put("name", MessageRef.of("field.token.nameDuplicate"));
                }
            });
        }
        if (scopes == null || scopes.isEmpty()) {
            errors.put("scopes", MessageRef.of("field.token.scopesRequired"));
        }
        if (expiresInDays != null && expiresInDays < 0) {
            errors.put("expiresInDays", MessageRef.of("field.token.negativeLifetime"));
        } else if (expiresInDays != null && expiresInDays > MAX_LIFETIME_DAYS) {
            errors.put("expiresInDays", MessageRef.of("field.token.tooLongLived", MAX_LIFETIME_DAYS));
        }
        return errors;
    }

    /**
     * @param expiresInDays lifetime from now; {@code null} or zero means the token never expires
     */
    public IssuedToken create(String name, Set<TokenScope> scopes, Long expiresInDays) {
        Instant now = Instant.now();
        String secret = newSecret();
        ApiToken token = new ApiToken(null, name.trim(), hash(secret), displayPrefix(secret),
                TokenScope.format(scopes), true, expiryOf(now, expiresInDays), null, now);
        long id = tokens.insert(token);
        log.info("Issued API token '{}' (id {}, scopes {})", token.name(), id, token.scopes());
        return new IssuedToken(tokens.findById(id).orElseThrow(), secret);
    }

    public void update(long id, String name, Set<TokenScope> scopes, boolean enabled, Long expiresInDays) {
        ApiToken existing = require(id);
        Instant now = Instant.now();
        tokens.update(existing.modify(name == null ? existing.name() : name.trim(), scopes, enabled,
                expiryOf(now, expiresInDays)));
        lastStamped.remove(id);
    }

    public boolean toggle(long id) {
        ApiToken existing = require(id);
        boolean enabled = !existing.enabled();
        tokens.update(existing.modify(existing.name(), existing.granted(), enabled, existing.expiresAt()));
        return enabled;
    }

    public void delete(long id) {
        require(id);
        tokens.delete(id);
        lastStamped.remove(id);
        log.info("Removed API token {}", id);
    }

    /**
     * Resolves a presented secret into the caller it belongs to.
     *
     * @return empty when the secret is unknown, disabled or past its expiry date
     */
    public Optional<McpPrincipal> authenticate(String secret) {
        if (secret == null || secret.isBlank()) {
            return Optional.empty();
        }
        Optional<ApiToken> found = tokens.findByHash(hash(secret.trim()));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ApiToken token = found.get();
        Instant now = Instant.now();
        if (!token.usable(now)) {
            log.debug("Token '{}' is not usable any more", token.name());
            return Optional.empty();
        }
        stampUsed(token, now);
        return Optional.of(new McpPrincipal(token.id(), token.name(), token.granted()));
    }

    /**
     * SHA-256 of the secret, lowercase hex. A digest is enough here: the secret has 256 random bits, so
     * nobody can brute force a match against a leaked table.
     */
    public static String hash(String secret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JDK", e);
        }
    }

    private static String newSecret() {
        byte[] random = new byte[SECRET_BYTES];
        RANDOM.nextBytes(random);
        return SECRET_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    private static String displayPrefix(String secret) {
        int end = Math.min(secret.length(), SECRET_PREFIX.length() + DISPLAY_PREFIX_CHARS);
        return secret.substring(0, end);
    }

    private static Instant expiryOf(Instant now, Long expiresInDays) {
        if (expiresInDays == null || expiresInDays <= 0) {
            return null;
        }
        return now.plus(expiresInDays, EXPIRY_UNIT);
    }

    private void stampUsed(ApiToken token, Instant now) {
        Instant previous = token.lastUsedAt();
        Instant lastLocal = lastStamped.get(token.id());
        boolean stale = lastLocal == null || lastLocal.isBefore(now.minusSeconds(USED_STAMP_INTERVAL_SECONDS));
        boolean neverOrOld = previous == null || previous.isBefore(now.minusSeconds(USED_STAMP_INTERVAL_SECONDS));
        if (stale && neverOrOld) {
            lastStamped.put(token.id(), now);
            tokens.markUsed(token.id(), now);
        }
    }

    /**
     * A freshly issued token together with the only moment its secret exists in plain text.
     */
    public record IssuedToken(ApiToken token, String secret) {
    }
}
