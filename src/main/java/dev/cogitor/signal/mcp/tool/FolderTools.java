package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.web.FolderForm;
import dev.cogitor.signal.web.FolderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * The Folders page: the virtual folders messages are sorted into.
 */
@Component
@RequiredArgsConstructor
public class FolderTools implements McpToolProvider {

    private final FolderService folders;
    private final UiText text;

    @Override
    public List<McpTool> tools() {
        return List.of(
                McpTool.read("folders_list", "tool.folders.list", args ->
                        McpRows.list("folders", folders.findAll().stream().map(McpRows::view).toList())),

                McpTool.read("folders_get", "tool.folders.get", args ->
                        McpRows.view(folders.require(args.requiredId("id")))),

                McpTool.write("folders_create", "tool.folders.create", args -> {
                    FolderForm form = new FolderForm();
                    form.setCode(args.string("code"));
                    form.setName(args.string("name"));
                    form.setDescription(args.string("description"));
                    form.setSortOrder(args.integer("sortOrder", form.getSortOrder()));
                    McpToolException.reject(folders.validate(form, true), text);
                    long id = folders.create(form);
                    return folderRow(id, text.of("flash.folder.created", form.getName()));
                },
                        McpParam.string("code", true, "tool.param.code"),
                        McpParam.string("name", true, "tool.param.name"),
                        McpParam.string("description", false, "tool.param.description"),
                        McpParam.integer("sortOrder", false, "tool.param.sortOrder")),

                McpTool.write("folders_update", "tool.folders.update", args -> {
                    long id = args.requiredId("id");
                    FolderForm form = folders.formFor(id);
                    form.setName(args.text("name", form.getName()));
                    form.setDescription(args.text("description", form.getDescription()));
                    form.setSortOrder(args.integer("sortOrder", form.getSortOrder()));
                    McpToolException.reject(folders.validate(form, false), text);
                    folders.update(id, form);
                    return folderRow(id, text.of("flash.folder.updated", form.getName()));
                },
                        McpParam.integer("id", true, "tool.param.id"),
                        McpParam.string("name", false, "tool.param.name"),
                        McpParam.string("description", false, "tool.param.description"),
                        McpParam.integer("sortOrder", false, "tool.param.sortOrder")),

                McpTool.remove("folders_delete", "tool.folders.delete", args -> {
                    long id = args.requiredId("id");
                    String name = folders.require(id).name();
                    folders.delete(id);
                    return Map.of("message", text.of("flash.folder.deleted", name), "id", id);
                }, McpParam.integer("id", true, "tool.param.id")));
    }

    private Map<String, Object> folderRow(long id, String message) {
        Map<String, Object> row = McpRows.view(folders.require(id));
        row.put("message", message);
        return row;
    }
}
