package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.VirtualFolder;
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

/**
 * Virtual folder CRUD with message counters.
 */
@Controller
@RequestMapping("/folders")
@RequiredArgsConstructor
public class FolderController {

    private final FolderService folders;
    private final FormErrors formErrors;
    private final UiText text;

    @GetMapping
    public String list(Model model) {
        model.addAttribute("folders", folders.findAll());
        return "folders/list";
    }

    @GetMapping("/new")
    public String createForm(Model model) {
        model.addAttribute("form", FolderForm.empty());
        model.addAttribute("edit", false);
        return "folders/form";
    }

    @PostMapping
    public String create(@ModelAttribute("form") FolderForm form, BindingResult result, Model model,
                         RedirectAttributes redirect) {
        formErrors.reject(folders.validate(form, true), result);
        if (result.hasErrors()) {
            model.addAttribute("edit", false);
            return "folders/form";
        }
        folders.create(form);
        redirect.addFlashAttribute("message", text.of("flash.folder.created", form.getName()));
        return "redirect:/folders";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable long id, Model model) {
        model.addAttribute("form", folders.formFor(id));
        model.addAttribute("edit", true);
        return "folders/form";
    }

    @PostMapping("/{id}")
    public String update(@PathVariable long id, @ModelAttribute("form") FolderForm form, BindingResult result,
                         Model model, RedirectAttributes redirect) {
        form.setId(id);
        VirtualFolder existing = folders.require(id);
        form.setCode(existing.code());
        formErrors.reject(folders.validate(form, false), result);
        if (result.hasErrors()) {
            model.addAttribute("edit", true);
            return "folders/form";
        }
        folders.update(id, form);
        redirect.addFlashAttribute("message", text.of("flash.folder.updated", form.getName()));
        return "redirect:/folders";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable long id, RedirectAttributes redirect) {
        VirtualFolder folder = folders.require(id);
        folders.delete(id);
        redirect.addFlashAttribute("message", text.of("flash.folder.deleted", folder.name()));
        return "redirect:/folders";
    }
}
