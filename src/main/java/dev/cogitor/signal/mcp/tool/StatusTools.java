package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.web.DashboardService;
import dev.cogitor.signal.web.SettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Dashboard and the Settings page: how much is in the box, how much of it is work, and where it is stored.
 */
@Component
@RequiredArgsConstructor
public class StatusTools implements McpToolProvider {

    private final DashboardService dashboard;
    private final SettingsService settings;

    @Override
    public List<McpTool> tools() {
        return List.of(
                McpTool.read("status_dashboard", "tool.status.dashboard", args -> {
                    DashboardService.DashboardView view = dashboard.load();
                    Map<String, Object> row = new LinkedHashMap<>(McpRows.view(view));
                    // the dashboard card carries whole account records, encrypted passwords included
                    row.put("failingAccounts",
                            view.failingAccounts().stream().map(McpRows::account).toList());
                    return row;
                }),

                McpTool.read("status_storage", "tool.status.storage", args -> {
                    SettingsService.SettingsView view = settings.load();
                    Map<String, Object> row = new LinkedHashMap<>(McpRows.view(view));
                    // the byte counters are the payload, the formatted size is what a human reads
                    row.put("storageSize", view.storageSize());
                    return row;
                }));
    }
}
