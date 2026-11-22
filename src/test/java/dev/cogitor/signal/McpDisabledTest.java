package dev.cogitor.signal;

import dev.cogitor.signal.domain.TokenScope;
import dev.cogitor.signal.mcp.ApiTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;
import java.util.Set;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What {@code signalbox.mcp.enabled=false} really takes away: the servlet, the server and the bearer filter,
 * while the token table and its settings page stay reachable. An operator who switched the endpoint off in a
 * hurry still has to be able to read which tokens exist and revoke them.
 */
@SpringBootTest(properties = "signalbox.mcp.enabled=false")
@AutoConfigureMockMvc
class McpDisabledTest {

    private static final Path WORK = TestEnvironment.workDir("mcp-disabled");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestEnvironment.configure(registry, WORK);
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ApiTokenService tokens;

    @Test
    void theSettingsPageSurvivesAndNoProtocolCallIsServed() throws Exception {
        tokens.create("kept for later", Set.of(TokenScope.READ), null);

        mockMvc.perform(get("/settings/mcp").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("signalbox.mcp.enabled=false")))
                .andExpect(content().string(containsString("kept for later")));

        // nothing is mapped on the endpoint any more, so a client is not answered at all
        mockMvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
    }
}
