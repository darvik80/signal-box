package dev.cogitor.signal.config;

import dev.cogitor.signal.SignalBoxApplication;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/**
 * Reachability of the rendered pages for a native image.
 *
 * <p>A page asks for what it shows by text: a SpEL expression reads a property, calls a method or resolves a
 * {@code T(...)} type of the object a controller put in the model, and nothing in the compiled code refers to
 * the members that answer with. None of that is visible to an image builder, so the types a page can address
 * are declared here by where they live rather than by the expressions that use them: every class of the
 * application, since any of them can be put in a model, and the objects of the template engine that
 * {@code #lists}, {@code #fields} and the status of a {@code th:each} are answered by. A new view record is
 * therefore covered by this registrar instead of by an entry that has to be remembered.
 *
 * <p>What a page reaches by text only reads through the type it was given, so the markup asks a map with
 * {@code ${values[key]}} rather than {@code values.get(key)}: indexing is answered by the expression language
 * itself, while a method call would need the private collection class behind the map in the image.
 */
public class TemplateRuntimeHints implements RuntimeHintsRegistrar {

    /**
     * Reading the accessors and calling them is what an expression does; the declared fields are the enum
     * constants a {@code T(...)} names, and the constructors belong to the same objects when a tool result is
     * serialized out of them.
     */
    private static final MemberCategory[] MEMBERS = {
            MemberCategory.INTROSPECT_PUBLIC_METHODS,
            MemberCategory.INVOKE_PUBLIC_METHODS,
            MemberCategory.INTROSPECT_DECLARED_CONSTRUCTORS,
            MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
            MemberCategory.ACCESS_DECLARED_FIELDS };

    /** Everything a model can hold, and the engine classes behind the expression objects the markup uses. */
    private static final String[] PATTERNS = {
            appRoot() + "/**/*.class",
            "org/thymeleaf/expression/*.class",
            "org/thymeleaf/spring6/expression/*.class",
            "org/thymeleaf/engine/IterationStatusVar*.class" };

    /**
     * The framework objects a page reads: a rejected form is rendered from the errors a {@code BindingResult}
     * hands out, and their text is asked for by name. Everything else an expression addresses belongs to the
     * application and is covered by the pattern above.
     */
    private static final String[] FRAMEWORK_TYPES = {
            "org.springframework.validation.ObjectError",
            "org.springframework.validation.FieldError" };

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        ClassLoader loader = classLoader != null ? classLoader : getClass().getClassLoader();
        for (String pattern : PATTERNS) {
            for (String type : ClasspathTypes.named(loader, pattern)) {
                hints.reflection().registerTypeIfPresent(loader, type, MEMBERS);
            }
        }
        for (String type : FRAMEWORK_TYPES) {
            hints.reflection().registerTypeIfPresent(loader, type, MEMBERS);
        }
    }

    private static String appRoot() {
        return SignalBoxApplication.class.getPackage().getName().replace('.', '/');
    }
}
