package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.domain.ApiToken;
import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.util.Json;
import dev.cogitor.signal.util.Times;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The shapes a tool hands back to its caller.
 *
 * <p>Most views are the domain record itself, converted to a JSON object, so adding a field to the domain adds
 * it to the API without a second list of names. Only the two records that hold credentials are written out
 * field by field: an account stores an encrypted password and a token stores the fingerprint of its secret,
 * and neither of them belongs in a protocol response.
 */
public final class McpRows {

    private McpRows() {
    }

    /**
     * A safe projection of an account: connection settings and the state of the last poll, never the secret.
     */
    public static Map<String, Object> account(MailAccount account) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", account.id());
        row.put("name", account.name());
        row.put("protocol", account.protocol());
        row.put("host", account.host());
        row.put("port", account.port());
        row.put("username", account.username());
        row.put("security", account.security());
        row.put("authType", account.authType());
        row.put("mailboxes", account.mailboxes());
        row.put("extraProps", Json.parseObject(account.extraProps()));
        row.put("pollIntervalSec", account.pollIntervalSec());
        row.put("readBatchSize", account.readBatchSize());
        row.put("postAction", account.postAction());
        row.put("enabled", account.enabled());
        row.put("lastPollAt", Times.write(account.lastPollAt()));
        row.put("lastSuccessAt", Times.write(account.lastSuccessAt()));
        row.put("lastError", account.lastError());
        row.put("version", account.version());
        return row;
    }

    /**
     * A token as the settings page and the API show it: the prefix is enough to recognise it, the hash is not
     * a credential the caller may read.
     */
    public static Map<String, Object> token(ApiToken token) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", token.id());
        row.put("name", token.name());
        row.put("prefix", token.tokenPrefix());
        row.put("scopes", token.granted().stream().map(Enum::name).sorted().toList());
        row.put("enabled", token.enabled());
        row.put("expiresAt", Times.write(token.expiresAt()));
        row.put("lastUsedAt", Times.write(token.lastUsedAt()));
        row.put("createdAt", Times.write(token.createdAt()));
        row.put("usable", token.usable(Instant.now()));
        return row;
    }

    /**
     * Any other record or value, rendered as the JSON object the caller would get from {@code Json.write}.
     */
    public static Map<String, Object> view(Object value) {
        return Json.toMap(value);
    }

    /**
     * A result that carries one collection, always together with its size so a client can tell an empty list
     * from a truncated answer without counting.
     */
    public static Map<String, Object> list(String key, List<?> rows) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put(key, rows);
        result.put("count", rows.size());
        return result;
    }

    /**
     * The banner the UI would have shown after the same action, so a machine caller reads one consistent text.
     */
    public static Map<String, Object> message(UiText text, String code, Object... args) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", text.of(code, args));
        return result;
    }

    public static Map<String, Object> merge(Map<String, Object> result, String key, Object value) {
        result.put(key, value);
        return result;
    }

    /**
     * Long bodies are preview text, not a document store: the caller who needs the full message reads the EML.
     */
    public static String truncate(String value, int limit) {
        if (value == null || value.length() <= limit) {
            return value;
        }
        return value.substring(0, limit) + "...";
    }
}
