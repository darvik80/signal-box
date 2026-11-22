package dev.cogitor.signal;

import dev.cogitor.signal.domain.TokenScope;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mcp.ApiTokenService;
import dev.cogitor.signal.util.Json;
import io.modelcontextprotocol.spec.ProtocolVersions;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The MCP endpoint over real HTTP: the bearer filter, the transport servlet, the session handshake, the
 * per-token tool list and the scope check in front of every call.
 *
 * <p>The JSON-RPC messages are written by hand instead of through the SDK client, so the test asserts what is
 * actually put on the wire: a header the transport demands, the status it answers with, the tools it hides.
 * {@code RANDOM_PORT} matters here, because the transport is a servlet of its own and MockMvc only ever talks
 * to the dispatcher servlet of the UI.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class McpEndpointIntegrationTest {

    private static final Path WORK = TestEnvironment.workDir("mcp-endpoint");
    private static final String SESSION_HEADER = "Mcp-Session-Id";
    private static final String ACCEPT = MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestEnvironment.configure(registry, WORK);
    }

    @Autowired
    private TestRestTemplate http;
    @Autowired
    private ApiTokenService tokens;
    @Autowired
    private UiText texts;

    private final AtomicInteger ids = new AtomicInteger();

    @Test
    @Order(1)
    void anUnauthenticatedCallIsRefusedWithJson() {
        ResponseEntity<String> response = send(null, null, initialize());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).contains("Bearer");
        assertThat(response.getBody()).contains(texts.of("error.token.required"));
    }

    @Test
    @Order(2)
    void anUnknownTokenIsRefusedTheSameWay() {
        ResponseEntity<String> response = send("sbx_a_secret_nobody_ever_issued", null, initialize());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).contains(texts.of("error.token.invalid"));
    }

    @Test
    @Order(3)
    void aRevokedTokenLosesItsOpenSession() {
        ApiTokenService.IssuedToken issued = tokens.create("mcp-revoked", Set.of(TokenScope.READ), null);
        String session = open(issued.secret());
        assertThat(listTools(session, issued.secret())).contains("folders_list");

        tokens.toggle(issued.token().id());

        ResponseEntity<String> response = send(issued.secret(), session, tool("folders_list", "{}"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @Order(4)
    void aTokenSeesOnlyTheToolsItsScopesAllow() {
        String readSecret = issue("mcp-read", Set.of(TokenScope.READ));
        List<String> readView = listTools(open(readSecret), readSecret);
        assertThat(readView).contains("accounts_list", "accounts_mailboxes", "folders_list", "rules_list",
                "messages_search", "messages_body", "processors_list", "jobs_list", "status_dashboard",
                "reports_list", "reports_get", "reports_rows");
        assertThat(readView).doesNotContain("folders_create", "accounts_poll", "jobs_run_audit",
                "reports_create", "reports_toggle");

        String allSecret = issue("mcp-all", TokenScope.all());
        List<String> fullView = listTools(open(allSecret), allSecret);
        assertThat(fullView).contains("folders_create", "accounts_poll", "jobs_run_audit", "messages_review",
                "reports_create", "reports_update", "reports_delete", "reports_toggle", "reports_reextract");
        assertThat(fullView).containsAll(readView);
    }

    @Test
    @Order(5)
    void aCallRunsTheServiceBehindTheUiPage() {
        String secret = issue("mcp-writer", EnumSet.of(TokenScope.READ, TokenScope.WRITE));
        String session = open(secret);

        JsonNode result = toolResult(send(secret, session,
                tool("folders_create", "{\"code\":\"from-mcp\",\"name\":\"Created over MCP\"}")));

        assertThat(result.path("isError").asBoolean()).isFalse();
        JsonNode folder = Json.parseObject(result.at("/structuredContent").toString());
        assertThat(folder.path("code").asString()).isEqualTo("from-mcp");
        assertThat(folder.path("message").asString())
                .isEqualTo(texts.of("flash.folder.created", "Created over MCP"));

        JsonNode listed = toolResult(send(secret, session, tool("folders_list", "{}")));
        assertThat(listed.at("/structuredContent/count").asInt()).isPositive();
        assertThat(listed.at("/structuredContent/folders").toString()).contains("from-mcp");
    }

    @Test
    @Order(6)
    void aMissingScopeIsRefusedForAToolThatWasNeverListed() {
        String secret = issue("mcp-denied", Set.of(TokenScope.READ));
        String session = open(secret);

        JsonNode denied = toolResult(send(secret, session,
                tool("folders_create", "{\"code\":\"denied\",\"name\":\"Denied\"}")));

        assertThat(denied.path("isError").asBoolean()).isTrue();
        assertThat(firstText(denied)).isEqualTo(texts.of("error.token.scopeRequired", TokenScope.WRITE.name()));
    }

    @Test
    @Order(7)
    void aServiceFailureBecomesAToolErrorAndNotABrokenSession() {
        String secret = issue("mcp-broken", TokenScope.all());
        String session = open(secret);

        JsonNode failure = toolResult(send(secret, session, tool("folders_get", "{\"id\":424242}")));
        assertThat(failure.path("isError").asBoolean()).isTrue();
        assertThat(firstText(failure)).isEqualTo(texts.of("error.folder.notFound", 424242L));

        JsonNode stillWorking = toolResult(send(secret, session, tool("status_dashboard", "{}")));
        assertThat(stillWorking.path("isError").asBoolean()).isFalse();
        assertThat(stillWorking.at("/structuredContent").isObject()).isTrue();
    }

    /**
     * The handshake and the {@code notifications/initialized} that closes it, returning the issued session id.
     */
    private String open(String secret) {
        ResponseEntity<String> response = send(secret, null, initialize());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        String session = response.getHeaders().getFirst(SESSION_HEADER);
        assertThat(session).as("the initialize response opens a session").isNotBlank();

        JsonNode result = answer(response).path("result");
        assertThat(result.path("serverInfo").path("name").asString()).isEqualTo("signal-box");
        assertThat(result.path("capabilities").has("tools")).isTrue();

        ResponseEntity<String> acknowledged = send(secret, session,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        assertThat(acknowledged.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        return session;
    }

    private String issue(String name, Set<TokenScope> scopes) {
        return tokens.create(name, scopes, null).secret();
    }

    private List<String> listTools(String session, String secret) {
        JsonNode result = toolResult(send(secret, session, request("tools/list", "{}")));
        List<String> names = new ArrayList<>();
        result.at("/tools").forEach(tool -> names.add(tool.path("name").asString()));
        return names;
    }

    private String initialize() {
        return request("initialize", "{\"protocolVersion\":\"" + ProtocolVersions.MCP_2025_06_18
                + "\",\"capabilities\":{},\"clientInfo\":{\"name\":\"signal-box-it\",\"version\":\"1\"}}");
    }

    private String tool(String name, String arguments) {
        return request("tools/call", "{\"name\":\"" + name + "\",\"arguments\":" + arguments + "}");
    }

    private String request(String method, String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + ids.incrementAndGet() + ",\"method\":\"" + method
                + "\",\"params\":" + params + "}";
    }

    private ResponseEntity<String> send(String secret, String session, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        headers.set(HttpHeaders.ACCEPT, ACCEPT);
        if (secret != null) {
            headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + secret);
        }
        if (session != null) {
            headers.set(SESSION_HEADER, session);
        }
        return http.exchange("/mcp", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }

    /**
     * A request is answered with an SSE frame around the JSON-RPC message; the handshake is plain JSON.
     */
    private static JsonNode answer(ResponseEntity<String> response) {
        assertThat(response.getStatusCode()).as("status of %s", response.getBody()).isEqualTo(HttpStatus.OK);
        String body = response.getBody();
        assertThat(body).as("a response body").isNotNull();
        int from = body.indexOf("data:");
        if (from < 0) {
            return Json.parseObject(body.trim());
        }
        int start = from + "data:".length();
        int end = body.indexOf('\n', start);
        return Json.parseObject(body.substring(start, end < 0 ? body.length() : end).trim());
    }

    /**
     * The {@code result} member of a tool call: its content parts, the error flag and the structured body.
     */
    private JsonNode toolResult(ResponseEntity<String> response) {
        return answer(response).path("result");
    }

    private static String firstText(JsonNode result) {
        return result.at("/content").get(0).path("text").asString();
    }
}
