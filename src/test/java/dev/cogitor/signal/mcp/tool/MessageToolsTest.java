package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.util.Json;
import dev.cogitor.signal.web.MessageQueryService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The body of a message as a machine reads it.
 *
 * <p>The card of the browser shows a cleaned, shortened preview, which is the right thing for a person and the
 * wrong thing for a caller that has to quote or classify the text: only the stored part itself carries everything
 * the sender wrote, and it is the part a model has to receive without markup pretending to be content.
 */
class MessageToolsTest {

    private final MessageQueryService messages = mock(MessageQueryService.class);
    private final MessageTools tools = new MessageTools(messages,
            new AppProperties(null, null, null, null, null, new AppProperties.Mcp(true, "/mcp", 20)),
            mock(UiText.class));

    @Test
    void thePlainTextPartIsHandedOverAsWritten() throws Exception {
        when(messages.body(7, false)).thenReturn("Digest 1");

        JsonNode row = call(Map.of("id", 7));

        assertThat(row.path("part").asString()).isEqualTo("text");
        assertThat(row.path("body").asString()).isEqualTo("Digest 1");
        assertThat(row.path("length").asInt()).isEqualTo(8);
        assertThat(row.path("truncated").asBoolean()).isFalse();
        verify(messages).body(7, false);
        // the part is chosen by the caller, so nothing is read that was not asked for
        verify(messages, never()).body(7, true);
    }

    @Test
    void theHtmlPartIsRequestedOnlyWhenTheCallerAsksForIt() throws Exception {
        when(messages.body(7, true)).thenReturn("<p>Digest <b>1</b></p>");

        JsonNode row = call(Map.of("id", 7, "part", "HTML"));

        assertThat(row.path("part").asString()).isEqualTo("html");
        assertThat(row.path("body").asString()).contains("<b>1</b>");
        verify(messages).body(7, true);
    }

    /**
     * A long part is cut, but never silently: the caller has to be able to tell the whole answer from the
     * beginning of one, which is what the two reported numbers are for.
     */
    @Test
    void aBodyBeyondTheOutputLimitIsReportedAsIncomplete() throws Exception {
        when(messages.body(7, false)).thenReturn("x".repeat(60));

        JsonNode row = call(Map.of("id", 7));

        assertThat(row.path("length").asInt()).isEqualTo(60);
        assertThat(row.path("truncated").asBoolean()).isTrue();
        assertThat(row.path("body").asString()).hasSize(23).endsWith("...");
    }

    @Test
    void aMessageWithoutTheAskedPartHasAnEmptyBody() throws Exception {
        when(messages.body(7, true)).thenReturn(null);

        JsonNode row = call(Map.of("id", 7, "part", "html"));

        assertThat(row.path("length").asInt()).isZero();
        assertThat(row.path("body").isNull()).isTrue();
    }

    @Test
    void theIdentifierOfTheMessageIsNotOptional() {
        assertThatThrownBy(() -> call(Map.of()))
                .isInstanceOf(McpToolException.class)
                .hasMessageContaining("error.tool.argumentMissing");
    }

    private JsonNode call(Map<String, Object> arguments) throws Exception {
        return Json.parseObject(Json.write(tool("messages_body").handler().apply(new McpArgs(null, arguments))));
    }

    private McpTool tool(String name) {
        return tools.tools().stream()
                .filter(candidate -> candidate.name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
