package dev.cogitor.signal.web;

import dev.cogitor.signal.batch.JobLaunchService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Landing page: counters per folder and status, the processing queue and the last job runs.
 */
@Controller
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboard;
    private final JobLaunchService launchService;

    @GetMapping("/")
    public String index(Model model) {
        model.addAttribute("dashboard", dashboard.load());
        return "dashboard/index";
    }

    @PostMapping("/process-now")
    public String processNow(RedirectAttributes redirect) {
        JobLaunchService.LaunchOutcome outcome = launchService.launchPending("ui");
        flash(redirect, outcome);
        return "redirect:/";
    }

    static void flash(RedirectAttributes redirect, JobLaunchService.LaunchOutcome outcome) {
        redirect.addFlashAttribute(outcome.started() ? "message" : "error", outcome.message());
    }
}
