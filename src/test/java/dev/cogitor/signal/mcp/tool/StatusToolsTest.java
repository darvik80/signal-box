package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.util.Json;
import dev.cogitor.signal.web.DashboardService;
import dev.cogitor.signal.web.SettingsService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The dashboard as a machine reads it. Its failing accounts are the very records the accounts page hides the
 * secret of, which is why they are projected rather than handed over.
 */
class StatusToolsTest {

    private static final String CIPHER = "v1:Zm9vYmFyOmJsb2JAZ2FuZW1lZGF0YTp2MV9lbmNyeXB0ZWQ=";

    private final DashboardService dashboard = mock(DashboardService.class);
    private final StatusTools tools = new StatusTools(dashboard, mock(SettingsService.class));

    @Test
    void theDashboardNeverCarriesAStoredSecret() throws Exception {
        when(dashboard.load()).thenReturn(new DashboardService.DashboardView(23, Map.of(), Map.of(), List.of(),
                List.of(failingAccount()), List.of()));

        JsonNode row = Json.parseObject(Json.write(tool("status_dashboard").handler()
                .apply(new McpArgs(null, Map.of()))));

        assertThat(Json.write(row)).doesNotContain(CIPHER).doesNotContain("secretCipher");
        JsonNode account = row.at("/failingAccounts").get(0);
        assertThat(account.path("name").asString()).isEqualTo("yandex");
        assertThat(account.path("lastError").asString()).contains("FolderClosedException");
        // what the projection is for: the mailbox list stays readable, only the cipher leaves
        assertThat(account.at("/mailboxes").toString()).contains("linkedin");
        assertThat(row.path("totalMessages").asInt()).isEqualTo(23);
    }

    @Test
    void aDashboardWithoutFailuresStaysAnEmptyList() throws Exception {
        when(dashboard.load()).thenReturn(new DashboardService.DashboardView(0, Map.of(), Map.of(), List.of(),
                List.of(), List.of()));

        JsonNode row = Json.parseObject(Json.write(tool("status_dashboard").handler()
                .apply(new McpArgs(null, Map.of()))));

        assertThat(row.at("/failingAccounts").isArray()).isTrue();
        assertThat(row.at("/failingAccounts").size()).isZero();
    }

    private static MailAccount failingAccount() {
        Instant now = Instant.now();
        return MailAccount.builder()
                .id(1L)
                .name("yandex")
                .protocol(MailAccount.Protocol.IMAP)
                .host("imap.yandex.com")
                .port(993)
                .username("operator@yandex.ru")
                .secretCipher(CIPHER)
                .security(MailAccount.SecurityMode.SSL)
                .mailboxList("linkedin")
                .extraProps("{}")
                .pollIntervalSec(300)
                .readBatchSize(50)
                .postAction(MailAccount.PostAction.KEEP)
                .enabled(true)
                .lastPollAt(now)
                .lastError("FolderClosedException nested: ConnectionException: * BYE problems with connection")
                .createdAt(now)
                .updatedAt(now)
                .version(3)
                .build();
    }

    private McpTool tool(String name) {
        return tools.tools().stream()
                .filter(candidate -> candidate.name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
