package dev.cogitor.signal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Application settings bound from the {@code signalbox.*} configuration tree.
 */
@ConfigurationProperties("signalbox")
public record AppProperties(
        String storageRoot,
        Security security,
        Mail mail,
        Processing processing,
        StorageAudit storageAudit,
        Mcp mcp) {

    /**
     * A configuration that leaves the MCP block out still describes an endpoint: the defaults below are what
     * every reader of {@link #mcp()} relies on, so no caller has to test the tree for presence.
     */
    public AppProperties {
        mcp = mcp == null ? new Mcp(true, null, 0) : mcp;
    }

    public record Security(String masterKey, String adminUser, String adminPassword) {
    }

    public record Mail(Duration pollDefaultInterval, int fetchMaxMessages, int initialLookbackDays,
                       long maxMessageBytes) {
    }

    public record Processing(Duration triggerInterval, int chunkSize, int maxBodyChars, int skipLimit) {
    }

    public record StorageAudit(boolean enabled, String cron) {
    }

    /**
     * The MCP endpoint that exposes the same operations as the UI.
     *
     * @param endpoint      path the protocol servlet is mapped to; it is matched exactly, so the UI can keep
     *                      pages whose last segment is the same
     * @param maxOutputChars ceiling of one tool result, so a search cannot overflow a client context
     */
    public record Mcp(boolean enabled, String endpoint, int maxOutputChars) {

        private static final String DEFAULT_ENDPOINT = "/mcp";
        private static final int DEFAULT_OUTPUT_CHARS = 40_000;

        /**
         * The servlet mapping, the transport's own endpoint check and the bearer filter all compare this value
         * to a request path, so a relative or trailing-slash value in the configuration is repaired here
         * instead of failing startup.
         */
        public String path() {
            if (endpoint == null || endpoint.isBlank()) {
                return DEFAULT_ENDPOINT;
            }
            String trimmed = endpoint.trim();
            if (!trimmed.startsWith("/")) {
                trimmed = "/" + trimmed;
            }
            while (trimmed.length() > 1 && trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            return trimmed;
        }

        public int outputLimit() {
            return maxOutputChars < 1 ? DEFAULT_OUTPUT_CHARS : maxOutputChars;
        }
    }
}
