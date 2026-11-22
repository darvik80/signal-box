package dev.cogitor.signal.mcp;

import dev.cogitor.signal.domain.ApiToken;
import dev.cogitor.signal.domain.TokenScope;
import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.repository.ApiTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The token lifecycle on its own, without the transport: what is stored, what a caller may present and how
 * often the last use is written.
 *
 * <p>The repository is an in-memory stand-in, because the statements of {@code ApiTokenRepository.xml} are
 * covered by the round trip tests; here the point is the digest, the expiry arithmetic and the stamping rule.
 */
class ApiTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-22T09:00:00Z");

    private InMemoryTokens repository;
    private ApiTokenService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryTokens();
        // an unresolved code is returned as its own text, which makes the assertions below read as codes
        service = new ApiTokenService(repository, new UiText(new StaticMessageSource()));
    }

    @Test
    void theSecretIsHandedOutOnceAndNeverStored() {
        ApiTokenService.IssuedToken issued = service.create("read only", Set.of(TokenScope.READ), null);

        assertThat(issued.secret()).startsWith("sbx_").hasSize("sbx_".length() + 43);
        assertThat(issued.token().tokenHash()).isEqualTo(ApiTokenService.hash(issued.secret()));
        assertThat(issued.token().tokenHash()).hasSize(64);
        assertThat(issued.token().tokenPrefix()).isEqualTo(issued.secret().substring(0, 16));
        assertThat(issued.token().createdAt()).isNotNull();
        assertThat(issued.token().expiresAt()).isNull();
        // the plain secret appears nowhere in the stored row
        assertThat(issued.token().toString()).doesNotContain(issued.secret().substring(16));
    }

    @Test
    void theDigestIsStableAndTheSameSecretIsFoundAgain() {
        String secret = service.create("robin", Set.of(TokenScope.READ), null).secret();

        Optional<McpPrincipal> caller = service.authenticate(secret);

        assertThat(caller).isPresent();
        assertThat(caller.orElseThrow().tokenName()).isEqualTo("robin");
        assertThat(caller.orElseThrow().grants(TokenScope.READ)).isTrue();
        assertThat(service.authenticate(secret + "x")).isEmpty();
        assertThat(service.authenticate(null)).isEmpty();
        assertThat(service.authenticate("  ")).isEmpty();
    }

    @Test
    void theScopesRoundTripThroughTheStoredText() {
        // EnumSet and the stored text both follow the declaration order of the enum
        ApiTokenService.IssuedToken issued = service.create("worker", EnumSet.of(TokenScope.WRITE, TokenScope.RUN),
                null);

        assertThat(issued.token().scopes()).isEqualTo("WRITE,RUN");
        McpPrincipal caller = service.authenticate(issued.secret()).orElseThrow();
        assertThat(caller.scopes()).containsExactlyInAnyOrder(TokenScope.WRITE, TokenScope.RUN);
        // scopes are cumulative, not hierarchical: RUN does not grant WRITE
        assertThat(caller.grants(TokenScope.READ)).isFalse();
    }

    @Test
    void anUnknownScopeInTheStoredTextDoesNotLockTheTokenOut() {
        repository.store(new ApiToken(900L, "legacy", ApiTokenService.hash("sbx_legacy"), "sbx_legacy",
                "READ,TRANSMOGRIFY", true, null, null, NOW));

        McpPrincipal caller = service.authenticate("sbx_legacy").orElseThrow();

        assertThat(caller.scopes()).containsExactly(TokenScope.READ);
    }

    @Test
    void aDisabledOrExpiredTokenIsNotAccepted() {
        String secret = service.create("temp", Set.of(TokenScope.READ), null).secret();
        long id = repository.byName("temp").id();

        service.toggle(id);
        assertThat(service.authenticate(secret)).isEmpty();

        service.toggle(id);
        assertThat(service.authenticate(secret)).isPresent();

        repository.store(repository.byId(id).modify("temp", Set.of(TokenScope.READ), true,
                NOW.minus(1, ChronoUnit.DAYS)));
        assertThat(service.authenticate(secret)).as("past its expiry date").isEmpty();
    }

    @Test
    void anIssuedLifetimeBecomesAnExpiryDate() {
        ApiTokenService.IssuedToken issued = service.create("month", Set.of(TokenScope.READ), 30L);

        assertThat(issued.token().expiresAt()).isNotNull();
        assertThat(service.authenticate(issued.secret())).isPresent();
        assertThat(repository.byId(issued.token().id()).usable(NOW.plus(365, ChronoUnit.DAYS))).isFalse();

        // zero and negative lifetimes mean "never expires", which validation reports separately
        assertThat(service.create("forever", Set.of(TokenScope.READ), 0L).token().expiresAt()).isNull();
    }

    @Test
    void theLastUseIsStampedAtMostOncePerMinute() {
        String secret = service.create("busy", Set.of(TokenScope.READ), null).secret();

        service.authenticate(secret);
        service.authenticate(secret);
        service.authenticate(secret);

        assertThat(repository.stamps()).hasSize(1);
        assertThat(repository.byId(1L).lastUsedAt()).isNotNull();
    }

    @Test
    void updateKeepsTheSecretAndChangesEverythingElse() {
        ApiTokenService.IssuedToken issued = service.create("before", Set.of(TokenScope.READ), null);
        String secret = issued.secret();
        long id = issued.token().id();

        service.update(id, "after", Set.of(TokenScope.WRITE), true, 7L);

        McpPrincipal caller = service.authenticate(secret).orElseThrow();
        // the digest stays the same, so an already issued secret keeps working under its new label
        assertThat(caller.tokenName()).isEqualTo("after");
        assertThat(caller.grants(TokenScope.WRITE)).isTrue();
        assertThat(caller.grants(TokenScope.READ)).isFalse();
        assertThat(repository.byId(id).expiresAt()).isNotNull();

        service.update(id, "after", Set.of(TokenScope.WRITE), false, 7L);
        assertThat(service.authenticate(secret)).as("disabled by the same update").isEmpty();
    }

    @Test
    void deletionRemovesTheRowAndTheStampingCache() {
        ApiTokenService.IssuedToken issued = service.create("gone", Set.of(TokenScope.READ), null);
        String secret = issued.secret();
        service.authenticate(secret);

        service.delete(issued.token().id());

        assertThat(service.authenticate(secret)).isEmpty();
        assertThat(repository.count()).isZero();
    }

    @Test
    void requireReportsAMissingTokenAsNotFound() {
        assertThatThrownBy(() -> service.require(1234L)).hasMessageContaining("error.token.notFound");
    }

    @Test
    void validateReportsTheFieldThatRefusedTheForm() {
        service.create("taken", Set.of(TokenScope.READ), null);

        assertThat(service.validate(null, Set.of(TokenScope.READ), null, true).keySet()).containsExactly("name");
        assertThat(service.validate("x", Set.of(TokenScope.READ), null, true).keySet()).containsExactly("name");
        assertThat(service.validate("t!l", Set.of(TokenScope.READ), null, true).get("name"))
                .extracting(MessageRef::code).isEqualTo("field.token.namePattern");
        assertThat(service.validate("taken", Set.of(TokenScope.READ), null, true).get("name"))
                .extracting(MessageRef::code).isEqualTo("field.token.nameDuplicate");
        // a rename may keep the label it already has
        assertThat(service.validate("taken", Set.of(TokenScope.READ), null, false)).isEmpty();
        assertThat(service.validate("worker", Set.of(), null, true).keySet()).containsExactly("scopes");
        assertThat(service.validate("worker", Set.of(TokenScope.READ), -1L, true).get("expiresInDays"))
                .extracting(MessageRef::code).isEqualTo("field.token.negativeLifetime");
        assertThat(service.validate("worker", Set.of(TokenScope.READ), 3651L, true).get("expiresInDays"))
                .extracting(MessageRef::code).isEqualTo("field.token.tooLongLived");
        assertThat(service.validate("worker", Set.of(TokenScope.READ), 30L, true)).isEmpty();
    }

    /**
     * The mapper's contract, minus SQL: one row per id, looked up by name and by digest.
     */
    private static final class InMemoryTokens implements ApiTokenRepository {

        private final Map<Long, ApiToken> rows = new LinkedHashMap<>();
        private final AtomicLong sequence = new AtomicLong();
        private final List<Instant> used = new ArrayList<>();

        void store(ApiToken token) {
            rows.put(token.id(), token);
        }

        ApiToken byId(long id) {
            return rows.get(id);
        }

        ApiToken byName(String name) {
            return rows.values().stream().filter(token -> token.name().equals(name)).findFirst().orElseThrow();
        }

        int count() {
            return rows.size();
        }

        List<Instant> stamps() {
            return used;
        }

        @Override
        public List<ApiToken> findAll() {
            return List.copyOf(rows.values());
        }

        @Override
        public Optional<ApiToken> findById(long id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public Optional<ApiToken> findByName(String name) {
            return rows.values().stream().filter(token -> token.name().equals(name)).findFirst();
        }

        @Override
        public Optional<ApiToken> findByHash(String tokenHash) {
            return rows.values().stream().filter(token -> token.tokenHash().equals(tokenHash)).findFirst();
        }

        @Override
        public long insert(ApiToken token) {
            long id = token.id() == null ? sequence.incrementAndGet() : token.id();
            rows.put(id, new ApiToken(id, token.name(), token.tokenHash(), token.tokenPrefix(), token.scopes(),
                    token.enabled(), token.expiresAt(), token.lastUsedAt(), token.createdAt()));
            return id;
        }

        @Override
        public void update(ApiToken token) {
            rows.put(token.id(), token);
        }

        @Override
        public void delete(long id) {
            rows.remove(id);
        }

        @Override
        public void markUsed(long id, Instant usedAt) {
            used.add(usedAt);
            ApiToken token = rows.get(id);
            rows.put(id, new ApiToken(token.id(), token.name(), token.tokenHash(), token.tokenPrefix(),
                    token.scopes(), token.enabled(), token.expiresAt(), usedAt, token.createdAt()));
        }
    }
}
