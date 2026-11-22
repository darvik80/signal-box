package dev.cogitor.signal.i18n;

import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

/**
 * The single entry point for user-visible texts. Java code carries message <em>codes</em> only; the
 * wording itself lives in {@code messages.properties}, which is what makes the texts translatable and
 * keeps them out of the source files.
 *
 * <p>An unknown code resolves to the code itself instead of an exception: a missing text must never turn
 * into a failed request. {@code SourceHygieneTest} checks that every code used in the code base exists.
 */
@Component
@RequiredArgsConstructor
public class UiText {

    private final MessageSource source;

    public String of(String code, Object... args) {
        return source.getMessage(code, args, code, LocaleContextHolder.getLocale());
    }
}
