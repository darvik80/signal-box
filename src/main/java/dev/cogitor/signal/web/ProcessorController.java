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
import java.util.List;
import java.util.Map;

/**
 * Lists the detector pipeline and lets the administrator reorder, disable or reconfigure its stages.
 *
 * <p>The stages reach the page split in two: the ones configured here, and the ones whose configuration lives
 * on another page and that can only be switched and ordered. Showing a folder picker for a stage that never
 * reads it is how this page stopped being believable.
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
        return render(model, null, null);
    }

    @PostMapping("/{key}")
    public String update(@PathVariable String key, @ModelAttribute("form") ProcessorForm form,
                         BindingResult result, Model model, RedirectAttributes redirect) {
        formErrors.reject(processors.validate(form), result);
        if (result.hasErrors()) {
            model.addAttribute("errors", result.getAllErrors());
            return render(model, key, form);
        }
        processors.update(key, form);
        redirect.addFlashAttribute("message", text.of("flash.processor.updated", key));
        return "redirect:/processors";
    }

    private String render(Model model, String overrideKey, ProcessorForm override) {
        List<DetectorRegistry.DetectorView> views = processors.views();
        model.addAttribute("detectors", views.stream().filter(DetectorRegistry.DetectorView::configuredHere).toList());
        model.addAttribute("engines", views.stream().filter(view -> !view.configuredHere()).toList());
        model.addAttribute("forms", forms(views, overrideKey, override));
        model.addAttribute("folders", folders.all());
        model.addAttribute("evidence", processors.evidence());
        model.addAttribute("evidenceWindow", processors.evidenceWindow());
        model.addAttribute("positions", processors.positions());
        return "processors/list";
    }

    /**
     * One form object per detector, keyed by detector key. The key that just failed validation keeps
     * the submitted values so the page re-renders with the user's input intact.
     */
    private Map<String, ProcessorForm> forms(List<DetectorRegistry.DetectorView> views,
                                             String overrideKey, ProcessorForm override) {
        Map<String, ProcessorForm> forms = new LinkedHashMap<>();
        for (DetectorRegistry.DetectorView view : views) {
            boolean overrideThis = override != null && view.key().equals(overrideKey);
            forms.put(view.key(), overrideThis ? override : ProcessorForm.of(view));
        }
        return forms;
    }
}
