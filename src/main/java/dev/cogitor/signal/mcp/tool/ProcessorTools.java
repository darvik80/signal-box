package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.detect.DetectorRegistry;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.web.ProcessorForm;
import dev.cogitor.signal.web.ProcessorService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Processors page: the detector pipeline, its order, its switches and its parameters.
 */
@Component
@RequiredArgsConstructor
public class ProcessorTools implements McpToolProvider {

    private final ProcessorService processors;
    private final UiText text;

    @Override
    public List<McpTool> tools() {
        return List.of(
                McpTool.read("processors_list", "tool.processors.list", args ->
                        McpRows.list("processors", processors.views().stream().map(ProcessorTools::row).toList())),

                McpTool.write("processors_update", "tool.processors.update", args -> {
                    String key = args.required("key");
                    ProcessorForm form = ProcessorForm.of(view(key));
                    form.setEnabled(args.flag("enabled", form.isEnabled()));
                    form.setPriority(args.integer("priority", form.getPriority()));
                    if (args.present("targetFolderId")) {
                        form.setTargetFolderId(args.id("targetFolderId"));
                    }
                    form.setStopOnMatch(args.flag("stopOnMatch", form.isStopOnMatch()));
                    form.setParamsJson(args.text("paramsJson", form.getParamsJson()));
                    McpToolException.reject(processors.validate(form), text);
                    processors.update(key, form);
                    return Map.of("message", text.of("flash.processor.updated", key), "processor", row(view(key)));
                },
                        McpParam.string("key", true, "tool.param.key"),
                        McpParam.flag("enabled", false, "tool.param.enabled"),
                        McpParam.integer("priority", false, "tool.param.priority"),
                        McpParam.integer("targetFolderId", false, "tool.param.targetFolderId"),
                        McpParam.flag("stopOnMatch", false, "tool.param.stopOnMatch"),
                        McpParam.string("paramsJson", false, "tool.param.paramsJson")));
    }

    private DetectorRegistry.DetectorView view(String key) {
        return processors.views().stream()
                .filter(candidate -> candidate.key().equals(key))
                .findFirst()
                .orElseThrow(() -> new McpToolException("error.processor.unknown", key));
    }

    private static Map<String, Object> row(DetectorRegistry.DetectorView view) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("key", view.key());
        row.put("name", view.displayName());
        row.put("description", view.description());
        row.put("notice", view.notice());
        row.put("configured", view.configured());
        row.put("enabled", view.enabled());
        row.put("priority", view.settings().priority());
        row.put("targetFolderId", view.settings().targetFolderId());
        row.put("stopOnMatch", view.settings().stopOnMatch());
        row.put("params", view.settings().params());
        row.put("paramsJson", view.paramsJson());
        row.put("defaultParamsJson", view.defaultParamsJson());
        return row;
    }
}
