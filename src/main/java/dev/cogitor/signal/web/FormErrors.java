package dev.cogitor.signal.web;

import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.validation.BindingResult;

import java.util.Map;

/**
 * Small helper that turns service level field errors into {@code BindingResult} entries so the
 * templates can render them next to the inputs.
 *
 * <p>Services return message <em>references</em>; the text is resolved here, which keeps the wording out of
 * Java and still gives the template a ready-to-render default message.
 */
@Component
@RequiredArgsConstructor
public class FormErrors {

    private final UiText text;

    public void reject(Map<String, MessageRef> refs, BindingResult result) {
        refs.forEach((field, ref) -> result.rejectValue(field, ref.code(), ref.resolve(text)));
    }
}
