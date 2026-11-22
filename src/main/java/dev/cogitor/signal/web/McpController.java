package dev.cogitor.signal.web;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.domain.ApiToken;
import dev.cogitor.signal.domain.TokenScope;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mcp.ApiTokenService;
import dev.cogitor.signal.mcp.tool.McpToolRegistry;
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

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The MCP settings page: where a token is issued, limited and revoked, and where an operator reads which tools
 * the endpoint publishes and what each of them demands.
 *
 * <p>Two kinds of form share one template: the panel that issues a token and one edit form per token row. Only
 * one of them is ever submitted, so the plain field names cannot collide; a failed save puts the submitted
 * values back, the way the processors page does it for its per-detector forms.
 *
 * <p>A secret reaches exactly one response: the one that created its token. Nothing here can read one back,
 * because only its digest is stored.
 */
@Controller
@RequestMapping("/settings/mcp")
@RequiredArgsConstructor
public class McpController {

    private final ApiTokenService tokens;
    private final McpToolRegistry tools;
    private final AppProperties properties;
    private final FormErrors formErrors;
    private final UiText text;

    @GetMapping
    public String list(Model model) {
        return show(model, TokenForm.empty(), null, null, null);
    }

    @PostMapping
    public String create(@ModelAttribute("form") TokenForm form, BindingResult result, Model model) {
        formErrors.reject(tokens.validate(form.getName(), form.granted(), form.getExpiresInDays(), true), result);
        if (result.hasErrors()) {
            return show(model, form, null, result, null);
        }
        ApiTokenService.IssuedToken issued = tokens.create(form.getName(), form.granted(), form.getExpiresInDays());
        // no redirect here: the secret may appear in one rendered response only, and a flash attribute would
        // keep a readable copy of it in the session until the next request
        model.addAttribute("message", text.of("flash.token.created", issued.token().name()));
        return show(model, TokenForm.empty(), issued.secret(), null, null);
    }

    @PostMapping("/{id}/update")
    public String update(@PathVariable long id, @ModelAttribute("form") TokenForm form, BindingResult result,
                         Model model, RedirectAttributes redirect) {
        tokens.require(id);
        formErrors.reject(tokens.validate(form.getName(), form.granted(), form.getExpiresInDays(), false), result);
        if (result.hasErrors()) {
            return show(model, TokenForm.empty(), null, result, id);
        }
        tokens.update(id, form.getName(), form.granted(), form.isEnabled(), form.getExpiresInDays());
        redirect.addFlashAttribute("message", text.of("flash.token.updated", form.getName().trim()));
        return "redirect:/settings/mcp";
    }

    @PostMapping("/{id}/toggle")
    public String toggle(@PathVariable long id, RedirectAttributes redirect) {
        ApiToken existing = tokens.require(id);
        boolean enabled = tokens.toggle(id);
        redirect.addFlashAttribute("message",
                text.of(enabled ? "flash.token.enabled" : "flash.token.disabled", existing.name()));
        return "redirect:/settings/mcp";
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable long id, RedirectAttributes redirect) {
        ApiToken existing = tokens.require(id);
        tokens.delete(id);
        redirect.addFlashAttribute("message", text.of("flash.token.deleted", existing.name()));
        return "redirect:/settings/mcp";
    }

    /**
     * @param secret     the plain secret of a freshly issued token, shown once
     * @param result     the binding of the form that failed validation, if any
     * @param overrideId the row whose edit form has to keep the submitted values
     */
    private String show(Model model, TokenForm form, String secret, BindingResult result, Long overrideId) {
        List<ApiToken> all = tokens.findAll();
        model.addAttribute("tokens", all);
        model.addAttribute("now", Instant.now());
        model.addAttribute("form", form);
        model.addAttribute("forms", forms(all, overrideId, result == null ? null : form));
        model.addAttribute("scopes", TokenScope.all());
        model.addAttribute("catalogue", catalogue());
        model.addAttribute("endpoint", properties.mcp().path());
        model.addAttribute("serverEnabled", properties.mcp().enabled());
        model.addAttribute("outputLimit", properties.mcp().outputLimit());
        if (secret != null) {
            model.addAttribute("secret", secret);
        }
        if (result != null && result.hasErrors()) {
            model.addAttribute("errors", result.getAllErrors());
        }
        return "settings/mcp";
    }

    /**
     * One edit form per token, keyed by id. The row that just failed validation keeps what the operator typed.
     */
    private static Map<Long, TokenForm> forms(List<ApiToken> tokens, Long overrideId, TokenForm override) {
        Map<Long, TokenForm> forms = new LinkedHashMap<>();
        for (ApiToken token : tokens) {
            boolean keepInput = override != null && token.id().equals(overrideId);
            forms.put(token.id(), keepInput ? override : TokenForm.of(token));
        }
        return forms;
    }

    /**
     * The published tools in the wording a client reads, so the page and the protocol cannot drift apart.
     */
    private List<ToolView> catalogue() {
        return tools.catalogue().stream()
                .map(tool -> new ToolView(tool.name(), tool.scope(), text.of(tool.descriptionCode()),
                        tool.destructive()))
                .toList();
    }

    /**
     * A row of the tool legend: what the operation is called, which scope it demands, and what it does.
     */
    public record ToolView(String name, TokenScope scope, String description, boolean destructive) {
    }
}
