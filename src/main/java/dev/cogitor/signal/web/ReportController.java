package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.i18n.UiText;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Reports: the templates that extract columns out of messages, the table of what they extracted, and the CSV of
 * the same rows.
 *
 * <p>The table is a query over stored values, so every action here either edits a template or reads answers;
 * none of them opens an EML file except {@code /test}, which is the editor looking at one message.
 */
@Controller
@RequestMapping("/reports")
@RequiredArgsConstructor
public class ReportController {

    private final ReportService reports;
    private final ReportQueryService table;
    private final FormErrors formErrors;
    private final UiText text;

    @GetMapping
    public String list(Model model) {
        model.addAttribute("cards", table.cards());
        return "reports/list";
    }

    @GetMapping("/{key}")
    public String detail(@PathVariable String key,
                         @RequestParam(required = false) String q,
                         @RequestParam(required = false)
                         @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate since,
                         @RequestParam(required = false)
                         @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate until,
                         @RequestParam(defaultValue = "false") boolean onlyIncomplete,
                         @RequestParam(defaultValue = "false") boolean showClosed,
                         @RequestParam(required = false) String sort,
                         @RequestParam(defaultValue = "true") boolean desc,
                         @RequestParam(defaultValue = "1") int page,
                         @RequestParam(defaultValue = "" + ReportQueryService.DEFAULT_PAGE_SIZE) int size,
                         Model model) {
        long id = resolve(key);
        ReportQueryService.Filters filters = new ReportQueryService.Filters(q, since, until, onlyIncomplete,
                showClosed, sort, desc);
        model.addAttribute("table", table.table(id, filters, page, size));
        model.addAttribute("filters", filters);
        model.addAttribute("maxBulkReprocess", MessageQueryService.DEFAULT_BULK_REPROCESS);
        return "reports/detail";
    }

    /**
     * The rows of the current selection as a file. The byte order mark is what makes Excel open a UTF-8 CSV as
     * UTF-8 rather than as the local code page.
     */
    @GetMapping("/{key}/csv")
    public ResponseEntity<ByteArrayResource> csv(@PathVariable String key,
                                                 @RequestParam(required = false) String q,
                                                 @RequestParam(required = false)
                                                 @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate since,
                                                 @RequestParam(required = false)
                                                 @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate until,
                                                 @RequestParam(defaultValue = "false") boolean onlyIncomplete,
                                                 @RequestParam(defaultValue = "false") boolean showClosed,
                                                 @RequestParam(required = false) String sort,
                                                 @RequestParam(defaultValue = "true") boolean desc) {
        long id = resolve(key);
        ReportQueryService.Filters filters = new ReportQueryService.Filters(q, since, until, onlyIncomplete,
                showClosed, sort, desc);
        byte[] body = ("\uFEFF" + table.csv(id, filters)).getBytes(StandardCharsets.UTF_8);
        String name = "report-" + table.require(id).code() + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(name, StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(new ByteArrayResource(body));
    }

    /**
     * A report is addressed by its numeric id in the UI and by its code in a bookmark or a machine call: the
     * code is the name an operator gave the template, the id is what the pages hand around.
     */
    private long resolve(String key) {
        try {
            return Long.parseLong(key);
        } catch (NumberFormatException e) {
            return reports.requireCode(key.toLowerCase(Locale.ROOT)).id();
        }
    }

    @GetMapping("/new")
    public String createForm(Model model) {
        model.addAttribute("form", ReportForm.empty());
        model.addAttribute("edit", false);
        options(model);
        return "reports/form";
    }

    @PostMapping
    public String create(@ModelAttribute("form") ReportForm form, BindingResult result, Model model,
                         RedirectAttributes redirect) {
        formErrors.reject(reports.validate(form), result);
        if (result.hasErrors()) {
            model.addAttribute("edit", false);
            options(model);
            return "reports/form";
        }
        long id = reports.create(form);
        redirect.addFlashAttribute("message", text.of("flash.report.created", form.getName()));
        return "redirect:/reports/" + id;
    }

    @GetMapping("/{id}/edit")
    public String editForm(@PathVariable long id, Model model) {
        model.addAttribute("form", reports.formFor(id));
        model.addAttribute("edit", true);
        options(model);
        return "reports/form";
    }

    @PostMapping("/{id}")
    public String update(@PathVariable long id, @ModelAttribute("form") ReportForm form, BindingResult result,
                         Model model, RedirectAttributes redirect) {
        form.setId(id);
        formErrors.reject(reports.validate(form), result);
        if (result.hasErrors()) {
            model.addAttribute("edit", true);
            options(model);
            return "reports/form";
        }
        reports.update(id, form);
        redirect.addFlashAttribute("message", text.of("flash.report.updated", form.getName()));
        return "redirect:/reports/" + id;
    }

    @PostMapping("/{id}/delete")
    public String delete(@PathVariable long id, RedirectAttributes redirect) {
        String name = reports.require(id).name();
        reports.delete(id);
        redirect.addFlashAttribute("message", text.of("flash.report.deleted", name));
        return "redirect:/reports";
    }

    @PostMapping("/{id}/toggle")
    public String toggle(@PathVariable long id, RedirectAttributes redirect) {
        boolean enabled = reports.toggle(id);
        redirect.addFlashAttribute("message",
                text.of(enabled ? "flash.report.enabled" : "flash.report.disabled"));
        return "redirect:/reports/" + id;
    }

    /**
     * Requeues the messages this template can answer - its stored rows and the newest messages its conditions
     * could still claim - so the batch run replays the saved template over them. Capped like every bulk action
     * of the message browser.
     */
    @PostMapping("/{id}/reextract")
    public String reExtract(@PathVariable long id,
                            @RequestParam(defaultValue = "" + MessageQueryService.DEFAULT_BULK_REPROCESS) int limit,
                            RedirectAttributes redirect) {
        MessageQueryService.BulkReprocess result = reports.reExtract(id, limit);
        if (result.queued() == 0) {
            redirect.addFlashAttribute("error", text.of("flash.report.noRows"));
            return "redirect:/reports/" + id;
        }
        DashboardController.flash(redirect, result.outcome());
        if (result.truncated()) {
            redirect.addFlashAttribute("message",
                    text.of("flash.report.reextractCapped", result.queued(), result.matched()));
        }
        return "redirect:/reports/" + id;
    }

    /**
     * Run the saved template over one message and show every column it produced, on the detail page, so the
     * operator can go back to the rows the test was meant to explain.
     */
    @GetMapping("/{id}/test")
    public String test(@PathVariable long id, @RequestParam long messageId, Model model) {
        ReportQueryService.Filters filters = new ReportQueryService.Filters(null, null, null, false, false, null, true);
        model.addAttribute("table", table.table(id, filters, 1, ReportQueryService.DEFAULT_PAGE_SIZE));
        model.addAttribute("filters", filters);
        model.addAttribute("testResult", reports.test(id, messageId));
        model.addAttribute("testedMessageId", messageId);
        return "reports/detail";
    }

    private void options(Model model) {
        // "fields" is the list of columns in the form object, so the condition fields get their own name here
        model.addAttribute("conditionFields", RuleCondition.Field.values());
        model.addAttribute("operators", RuleCondition.Operator.values());
        model.addAttribute("matchModes", MailRule.MatchMode.values());
        model.addAttribute("sources", ReportField.Source.values());
        model.addAttribute("sourceLabels", sourceLabels());
        model.addAttribute("picks", ReportField.Pick.values());
    }

    /**
     * The parts of a message a column can read, worded the way the rest of the UI words them.
     */
    private Map<String, String> sourceLabels() {
        Map<String, String> labels = new LinkedHashMap<>();
        for (ReportField.Source source : ReportField.Source.values()) {
            labels.put(source.name(), text.of(source.labelCode()));
        }
        return labels;
    }
}
