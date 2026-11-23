package dev.cogitor.signal.config;

import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mcp.AccessTokenFilter;
import dev.cogitor.signal.mcp.ApiTokenService;
import dev.cogitor.signal.mcp.McpContext;
import dev.cogitor.signal.mcp.tool.McpToolRegistry;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.core.env.Environment;

/**
 * Wires the MCP endpoint: a bearer-token filter, the SDK's servlet transport and the server that publishes the
 * tool catalogue.
 *
 * <p>The transport provider is a plain {@code jakarta.servlet.http.HttpServlet}, so it is registered as its own
 * servlet instead of going through the MVC dispatcher. {@code asyncSupported} is not optional: a streaming
 * response holds the request open with {@code startAsync}, and a servlet that forbids that fails every GET.
 *
 * <p>{@code signalbox.mcp.enabled=false} drops the servlet, the server and the filter, leaving the UI as the
 * only way to work with the mailbox; the token table and its settings page stay available so that existing
 * tokens can still be inspected and revoked.
 */
@Configuration(proxyBeanMethods = false)
@ImportRuntimeHints(McpRuntimeHints.class)
@ConditionalOnProperty(prefix = "signalbox.mcp", name = "enabled", havingValue = "true", matchIfMissing = true)
public class McpConfig {

    @Bean
    public AccessTokenFilter accessTokenFilter(ApiTokenService tokens, UiText text, AppProperties properties) {
        return new AccessTokenFilter(tokens, text, properties.mcp().path());
    }

    @Bean
    public HttpServletStreamableServerTransportProvider mcpTransport(AppProperties properties) {
        return HttpServletStreamableServerTransportProvider.builder()
                .mcpEndpoint(properties.mcp().path())
                // the caller is resolved on the request thread and has to travel with the call, because a tool
                // handler runs later, on a transport thread, where the request is long gone
                .contextExtractor(McpContext::extract)
                .build();
    }

    @Bean
    public ServletRegistrationBean<HttpServletStreamableServerTransportProvider> mcpServletRegistration(
            HttpServletStreamableServerTransportProvider transport, AppProperties properties) {
        ServletRegistrationBean<HttpServletStreamableServerTransportProvider> registration =
                new ServletRegistrationBean<>(transport, properties.mcp().path());
        registration.setName("mcpTransport");
        registration.setAsyncSupported(true);
        registration.setLoadOnStartup(1);
        return registration;
    }

    @Bean
    public McpSyncServer mcpServer(HttpServletStreamableServerTransportProvider transport,
                                   McpToolRegistry registry, AppProperties properties, UiText text,
                                   Environment environment, ObjectProvider<BuildProperties> build) {
        return McpServer.sync(transport)
                .serverInfo(environment.getProperty("spring.application.name", "signal-box"), version(build))
                .instructions(text.of("tool.server.instructions"))
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .addToolFilter(registry.visibility())
                .tools(registry.specifications())
                .build();
    }

    /**
     * The catalogue version a client sees. It is the application version when the build recorded one, and
     * {@code dev} when it did not, which is the case for a plain {@code bootRun} of a source tree.
     */
    private static String version(ObjectProvider<BuildProperties> build) {
        BuildProperties properties = build.getIfAvailable();
        return properties == null ? "dev" : properties.getVersion();
    }
}
