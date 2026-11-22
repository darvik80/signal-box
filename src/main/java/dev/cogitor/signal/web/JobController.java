package dev.cogitor.signal.web;

import dev.cogitor.signal.batch.JobLaunchService;
import dev.cogitor.signal.batch.StorageAuditLauncher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Batch history: recent executions and the detail of a single execution with its steps.
 */
@Controller
@RequestMapping("/jobs")
@RequiredArgsConstructor
public class JobController {

    private final JobsFacade jobs;
    private final JobLaunchService launchService;
    private final StorageAuditLauncher auditLauncher;

    @GetMapping
    public String list(@RequestParam(defaultValue = "25") int limit, Model model) {
        model.addAttribute("executions", jobs.recent(limit));
        model.addAttribute("limit", limit);
        return "jobs/list";
    }

    @GetMapping("/{id}")
    public String detail(@PathVariable long id, Model model) {
        model.addAttribute("detail", jobs.detail(id));
        return "jobs/detail";
    }

    @PostMapping("/run")
    public String run(RedirectAttributes redirect) {
        DashboardController.flash(redirect, launchService.launchPending("ui"));
        return "redirect:/jobs";
    }

    @PostMapping("/audit")
    public String audit(RedirectAttributes redirect) {
        StorageAuditLauncher.LaunchOutcome outcome = auditLauncher.launch("ui");
        redirect.addFlashAttribute(outcome.started() ? "message" : "error", outcome.message());
        return outcome.executionId() == null ? "redirect:/jobs" : "redirect:/jobs/" + outcome.executionId();
    }
}
