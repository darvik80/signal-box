package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.RuleCondition;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Rule editor with dynamic condition rows and the "test against a message" action.
 */
@Controller
@RequestMapping("/rules")
@RequiredArgsConstructor
public class RuleController {

    private final RuleService rules;
    private final FolderService folders;
    private final FormErrors formErrors;
    private final UiText text;

    @GetMapping
    public String list(Model model) {
        model.addAttribute("rules", rules.findAll());
        model.addAttribute("folderNames", folderNames());
        return "rules/list";
    }

    @GetMapping("/new")
    public String createForm(Model model) {
        model.addAttribute("form", RuleForm.empty());
        model.addAttribute("edit", false);
        options(model);
        return "rules/form";
    }

    @PostMapping
    public String create(@ModelAttribute("form") RuleForm form, BindingResult result, Model model,
                         RedirectAttributes redirect) {
        formErrors.reject(rules.validate(form), result);
        if (result.hasErrors()) {
            model.addAttribute("edit", false);
            options(model);
            return "rules/form";
        }
        rules.create(form);
        redirect.addFlashAttribute("message", text.of("flash.rule.created", form.getName()));
        return "redirect:/rules";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable long id, Model model) {
        model.addAttribute("form", rules.formFor(id));
        model.addAttribute("edit", true);
        options(model);
        history(model, id);
        return "rules/form";
    }

    @PostMapping("/{id}")
    public String update(@PathVariable long id, @ModelAttribute("form") RuleForm form, BindingResult result,
                         Model model, RedirectAttributes redirect) {
        form.setId(id);
        formErrors.reject(rules.validate(form), result);
        if (result.hasErrors()) {
            model.addAttribute("edit", true);
            options(model);
            history(model, id);
            return "rules/form";
        }
        rules.update(id, form);
        redirect.addFlashAttribute("message", text.of("flash.rule.updated", form.getName()));
        return "redirect:/rules";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable long id, RedirectAttributes redirect) {
        MailRule rule = rules.require(id);
        rules.delete(id);
        redirect.addFlashAttribute("message", text.of("flash.rule.deleted", rule.name()));
        return "redirect:/rules";
    }

    @PostMapping("/{id}/toggle")
    public String toggle(@PathVariable long id, RedirectAttributes redirect) {
        boolean enabled = rules.toggle(id);
        redirect.addFlashAttribute("message",
                text.of(enabled ? "flash.rule.enabled" : "flash.rule.disabled"));
        return "redirect:/rules";
    }

    @PostMapping("/{id}/test")
    public String test(@PathVariable long id, @RequestParam long messageId, Model model) {
        model.addAttribute("form", rules.formFor(id));
        model.addAttribute("edit", true);
        model.addAttribute("testResult", rules.test(id, messageId));
        model.addAttribute("testedMessageId", messageId);
        options(model);
        history(model, id);
        return "rules/form";
    }

    private void options(Model model) {
        List<VirtualFolder> all = folders.all();
        model.addAttribute("folders", all);
        model.addAttribute("folderNames", namesOf(all));
        // FOLDER reads the assignment a rule is about to make, so it is offered to report templates only
        model.addAttribute("fields", Arrays.stream(RuleCondition.Field.values())
                .filter(field -> field != RuleCondition.Field.FOLDER).toList());
        model.addAttribute("operators", RuleCondition.Operator.values());
        model.addAttribute("matchModes", MailRule.MatchMode.values());
        model.addAttribute("reviewStatuses", MailMessage.ReviewStatus.values());
    }

    /**
     * The edit history of the rule being edited, so an assignment made months ago can still be explained.
     */
    private void history(Model model, long ruleId) {
        model.addAttribute("revisions", rules.history(ruleId));
    }

    private Map<Long, String> folderNames() {
        return namesOf(folders.all());
    }

    private static Map<Long, String> namesOf(List<VirtualFolder> folders) {
        Map<Long, String> names = new HashMap<>();
        folders.forEach(folder -> names.put(folder.id(), folder.name()));
        return names;
    }
}
