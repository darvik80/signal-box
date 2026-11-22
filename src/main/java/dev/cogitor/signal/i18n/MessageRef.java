package dev.cogitor.signal.i18n;

import java.util.Arrays;

/**
 * A message <em>code</em> together with the arguments its text expects.
 *
 * <p>Services report validation problems and failures as references, never as finished sentences: the
 * wording is resolved only where it is rendered. That keeps {@code messages.properties} the single source
 * of text and still allows arguments such as a condition position or a duplicated name.
 */
public record MessageRef(String code, Object[] args) {

    public static MessageRef of(String code, Object... args) {
        return new MessageRef(code, args);
    }

    /**
     * Resolves the referenced text; {@code text} is passed in so this record stays a plain value object.
     */
    public String resolve(UiText text) {
        return text.of(code, args);
    }

    @Override
    public String toString() {
        return args == null || args.length == 0 ? code : code + Arrays.toString(args);
    }
}
