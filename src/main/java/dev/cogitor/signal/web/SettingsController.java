package dev.cogitor.signal.web;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * Read-only diagnostics page: storage location and size, database URL and a few runtime settings.
 */
@Controller
@RequestMapping("/settings")
@RequiredArgsConstructor
public class SettingsController {

    private final SettingsService settings;

    @GetMapping
    public String show(Model model) {
        model.addAttribute("view", settings.load());
        return "settings/index";
    }
}
