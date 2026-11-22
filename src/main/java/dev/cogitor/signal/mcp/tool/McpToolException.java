package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * The failure a tool reports to its caller.
 *
 * <p>Like every other diagnostic in this application it carries a message <em>code</em>, never a sentence: the
 * registry resolves the text when the protocol result is built, so the wording stays in
 * {@code messages.properties}.
 */
public class McpToolException extends RuntimeException {

    private final MessageRef reference;

    public McpToolException(String code, Object... args) {
        this(MessageRef.of(code, args));
    }

    public McpToolException(MessageRef reference) {
        super(reference.toString());
        this.reference = reference;
    }

    public MessageRef reference() {
        return reference;
    }

    /**
     * Field level validation of the UI services flattened into one report: the same {@code MessageRef} map the
     * browser renders next to its inputs, here as a list of {@code field: problem} pairs.
     */
    public static McpToolException invalidFields(Map<String, MessageRef> errors, UiText text) {
        String report = errors.entrySet().stream()
                .map(entry -> entry.getKey() + ": " + entry.getValue().resolve(text))
                .collect(Collectors.joining("; "));
        return new McpToolException("error.form.invalid", report);
    }

    /**
     * Throws when a service refused the submitted values, so a tool can reuse the checks of the UI instead of
     * repeating them.
     */
    public static void reject(Map<String, MessageRef> errors, UiText text) {
        if (!errors.isEmpty()) {
            throw invalidFields(errors, text);
        }
    }
}
