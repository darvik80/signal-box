package dev.cogitor.signal.web;

import dev.cogitor.signal.detect.DetectorRegistry;
import dev.cogitor.signal.i18n.UiText;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lists the code detectors and lets the administrator reorder, disable or reconfigure them.
 */
@Controller
@RequestMapping("/processors")
@RequiredArgsConstructor
public class ProcessorController {

    private final ProcessorService processors;
    private final FolderService folders;
    private final FormErrors formErrors;
    private final UiText text;

    @GetMapping
    public String list(Model model) {
        model.addAttribute("detectors", processors.views());
        model.addAttribute("forms", forms(null, null));
        model.addAttribute("folders", folders.all());
        return "processors/list";
    }

    @PostMapping("/{key}")
    public String update(@PathVariable String key, @ModelAttribute("form") ProcessorForm form,
                         BindingResult result, Model model, RedirectAttributes redirect) {
        formErrors.reject(processors.validate(form), result);
        if (result.hasErrors()) {
            model.addAttribute("detectors", processors.views());
            model.addAttribute("forms", forms(key, form));
            model.addAttribute("folders", folders.all());
            model.addAttribute("errors", result.getAllErrors());
            return "processors/list";
        }
        processors.update(key, form);
        redirect.addFlashAttribute("message", text.of("flash.processor.updated", key));
        return "redirect:/processors";
    }

    /**
     * One form object per detector, keyed by detector key. The key that just failed validation keeps
     * the submitted values so the page re-renders with the user's input intact.
     */
    private Map<String, ProcessorForm> forms(String overrideKey, ProcessorForm override) {
        Map<String, ProcessorForm> forms = new LinkedHashMap<>();
        for (DetectorRegistry.DetectorView view : processors.views()) {
            boolean overrideThis = override != null && view.key().equals(overrideKey);
            forms.put(view.key(), overrideThis ? override : ProcessorForm.of(view));
        }
        return forms;
    }
}
