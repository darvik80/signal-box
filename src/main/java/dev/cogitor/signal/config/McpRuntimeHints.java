package dev.cogitor.signal.config;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/**
 * Reachability of the MCP protocol messages for a native image.
 *
 * <p>A request arrives as JSON and is read into the record the protocol names for it, and a result is written
 * out of one; the SDK is compiled against neither, because it only ever handles the type a callback asks for.
 * So the message types are declared here by the package they live in: reading the components of a record and
 * building it are what the JSON mapping does, and a new message of the protocol is covered by this registrar
 * rather than by an entry that has to be remembered.
 */
public class McpRuntimeHints implements RuntimeHintsRegistrar {

    /**
     * A record is read component by component, which an image only answers for when its accessors, fields and
     * canonical constructor were declared at build time. The declared methods belong in here because a message
     * is built by the creator method its mapper calls, and that method is package-private by design.
     */
    private static final MemberCategory[] MEMBERS = {
            MemberCategory.INTROSPECT_PUBLIC_METHODS,
            MemberCategory.INVOKE_PUBLIC_METHODS,
            MemberCategory.INTROSPECT_DECLARED_METHODS,
            MemberCategory.INVOKE_DECLARED_METHODS,
            MemberCategory.INTROSPECT_DECLARED_CONSTRUCTORS,
            MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
            MemberCategory.ACCESS_DECLARED_FIELDS };

    private static final String[] PATTERNS = {
            "io/modelcontextprotocol/spec/*.class",
            "io/modelcontextprotocol/json/**/*.class" };

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        ClassLoader loader = classLoader != null ? classLoader : getClass().getClassLoader();
        for (String pattern : PATTERNS) {
            for (String type : ClasspathTypes.named(loader, pattern)) {
                hints.reflection().registerTypeIfPresent(loader, type, MEMBERS);
            }
        }
        // The wire also carries refusals, and a refusal is written reflectively like anything else: an
        // unanswerable call is answered with an error object that holds the exception, whose stackTrace is an
        // array of these. Unregistered, the transport dies inside its own report - the caller gets a bare
        // HTTP 500 and the sentence that named the failure is lost with it, so the image cannot explain itself.
        hints.reflection().registerType(StackTraceElement.class,
                MemberCategory.INTROSPECT_PUBLIC_METHODS, MemberCategory.INVOKE_PUBLIC_METHODS);
    }
}
