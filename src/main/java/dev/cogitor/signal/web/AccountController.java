package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.MailPollService;
import dev.cogitor.signal.mail.MailReceiverFactory;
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
 * Mail account CRUD, the connection test and the manual "poll now" action.
 */
@Controller
@RequestMapping("/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final AccountService accounts;
    private final FormErrors formErrors;
    private final UiText text;

    @GetMapping
    public String list(Model model) {
        model.addAttribute("accounts", accounts.findAll());
        return "accounts/list";
    }

    @GetMapping("/new")
    public String createForm(Model model) {
        model.addAttribute("form", AccountForm.empty());
        model.addAttribute("edit", false);
        options(model);
        return "accounts/form";
    }

    @PostMapping
    public String create(@ModelAttribute("form") AccountForm form, BindingResult result, Model model,
                         RedirectAttributes redirect) {
        formErrors.reject(accounts.validate(form, true), result);
        if (result.hasErrors()) {
            model.addAttribute("edit", false);
            options(model);
            return "accounts/form";
        }
        accounts.create(form);
        redirect.addFlashAttribute("message", text.of("flash.account.created", form.getName()));
        return "redirect:/accounts";
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable long id, Model model) {
        model.addAttribute("form", accounts.formFor(id));
        model.addAttribute("edit", true);
        options(model);
        return "accounts/form";
    }

    @PostMapping("/{id}")
    public String update(@PathVariable long id, @ModelAttribute("form") AccountForm form, BindingResult result,
                         Model model, RedirectAttributes redirect) {
        form.setId(id);
        formErrors.reject(accounts.validate(form, false), result);
        if (result.hasErrors()) {
            model.addAttribute("edit", true);
            options(model);
            return "accounts/form";
        }
        accounts.update(id, form);
        redirect.addFlashAttribute("message", text.of("flash.account.updated", form.getName()));
        return "redirect:/accounts";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable long id, RedirectAttributes redirect) {
        MailAccount account = accounts.require(id);
        accounts.delete(id);
        redirect.addFlashAttribute("message", text.of("flash.account.deleted", account.name()));
        return "redirect:/accounts";
    }

    @PostMapping("/{id}/toggle")
    public String toggle(@PathVariable long id, RedirectAttributes redirect) {
        boolean enabled = accounts.toggle(id);
        redirect.addFlashAttribute("message",
                text.of(enabled ? "flash.account.pollingEnabled" : "flash.account.pollingDisabled"));
        return "redirect:/accounts";
    }

    @PostMapping("/{id}/poll")
    public String poll(@PathVariable long id, RedirectAttributes redirect) {
        MailPollService.PollResult result = accounts.pollNow(id);
        String summary = text.of("flash.account.pollSummary", result.ingested(), result.skipped());
        if (result.errors().isEmpty()) {
            redirect.addFlashAttribute("message", text.of("flash.account.pollFinished", summary));
        } else {
            redirect.addFlashAttribute("error", text.of("flash.account.pollFinishedWithErrors", summary,
                    String.join("; ", result.errors())));
        }
        return "redirect:/accounts";
    }

    @PostMapping("/{id}/test")
    public String test(@PathVariable long id, RedirectAttributes redirect) {
        MailReceiverFactory.ConnectionTest result = accounts.testConnection(id);
        redirect.addFlashAttribute(result.success() ? "message" : "error", text.of(
                result.success() ? "flash.account.testOk" : "flash.account.testFailed", result.message()));
        return "redirect:/accounts";
    }

    private static void options(Model model) {
        model.addAttribute("protocols", MailAccount.Protocol.values());
        model.addAttribute("securityModes", MailAccount.SecurityMode.values());
        model.addAttribute("postActions", MailAccount.PostAction.values());
    }
}
