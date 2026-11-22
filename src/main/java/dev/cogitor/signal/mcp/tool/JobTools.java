package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.batch.JobLaunchService;
import dev.cogitor.signal.batch.StorageAuditLauncher;
import dev.cogitor.signal.web.JobsFacade;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Jobs page: batch history and the two buttons that start work now.
 *
 * <p>Every launch records {@code mcp} as its trigger, so the history tells a manual click, a scheduled run and
 * a machine call apart.
 */
@Component
@RequiredArgsConstructor
public class JobTools implements McpToolProvider {

    private static final String TRIGGER = "mcp";

    private final JobsFacade jobs;
    private final JobLaunchService processing;
    private final StorageAuditLauncher audit;

    @Override
    public List<McpTool> tools() {
        return List.of(
                McpTool.read("jobs_list", "tool.jobs.list", args ->
                        McpRows.list("executions", jobs.recent(args.integer("limit", 25)).stream()
                                .map(McpRows::view).toList()),
                        McpParam.integer("limit", false, "tool.param.limit")),

                McpTool.read("jobs_get", "tool.jobs.get", args ->
                        McpRows.view(jobs.detail(args.requiredId("id"))),
                        McpParam.integer("id", true, "tool.param.id")),

                McpTool.run("jobs_run_processing", "tool.jobs.runProcessing", args ->
                        outcome(processing.launch(args.id("accountId"), args.id("sinceMessageId"), TRIGGER)),
                        McpParam.integer("accountId", false, "tool.param.accountId"),
                        McpParam.integer("sinceMessageId", false, "tool.param.sinceMessageId")),

                McpTool.run("jobs_run_audit", "tool.jobs.runAudit", args -> {
                    StorageAuditLauncher.LaunchOutcome outcome = audit.launch(TRIGGER);
                    return outcome(outcome.started(), outcome.message(), outcome.executionId());
                }));
    }

    private static Map<String, Object> outcome(JobLaunchService.LaunchOutcome launch) {
        return outcome(launch.started(), launch.message(), launch.executionId());
    }

    private static Map<String, Object> outcome(boolean started, String message, Long executionId) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("message", message);
        row.put("started", started);
        row.put("executionId", executionId);
        return row;
    }
}
