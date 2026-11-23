package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.web.RuleForm;
import dev.cogitor.signal.web.RuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The Rules page: the condition editor, the switch that enables a rule and the tester that replays it against
 * one stored message.
 */
@Component
@RequiredArgsConstructor
public class RuleTools implements McpToolProvider {

    private final RuleService rules;
    private final UiText text;

    @Override
    public List<McpTool> tools() {
        return List.of(
                McpTool.read("rules_list", "tool.rules.list", args ->
                        McpRows.list("rules", rules.findAll().stream().map(McpRows::view).toList())),

                McpTool.read("rules_get", "tool.rules.get", args ->
                        McpRows.view(rules.require(args.requiredId("id")))),

                McpTool.read("rules_history", "tool.rules.history", args ->
                        McpRows.list("revisions", rules.history(args.requiredId("id")).stream()
                                .map(McpRows::view).toList()),
                        McpParam.integer("id", true, "tool.param.id")),

                McpTool.read("rules_test", "tool.rules.test", args ->
                        McpRows.view(rules.test(args.requiredId("id"), args.requiredId("messageId"))),
                        McpParam.integer("id", true, "tool.param.id"),
                        McpParam.integer("messageId", true, "tool.param.messageId")),

                McpTool.write("rules_create", "tool.rules.create", args -> {
                    RuleForm form = new RuleForm();
                    apply(form, args);
                    McpToolException.reject(rules.validate(form), text);
                    long id = rules.create(form);
                    return ruleRow(id, text.of("flash.rule.created", form.getName()));
                }, ruleFields(false)),

                McpTool.write("rules_update", "tool.rules.update", args -> {
                    long id = args.requiredId("id");
                    RuleForm form = rules.formFor(id);
                    apply(form, args);
                    McpToolException.reject(rules.validate(form), text);
                    rules.update(id, form);
                    return ruleRow(id, text.of("flash.rule.updated", form.getName()));
                }, ruleFields(true)),

                McpTool.remove("rules_delete", "tool.rules.delete", args -> {
                    long id = args.requiredId("id");
                    String name = rules.require(id).name();
                    rules.delete(id);
                    return Map.of("message", text.of("flash.rule.deleted", name), "id", id);
                }, McpParam.integer("id", true, "tool.param.id")),

                McpTool.write("rules_toggle", "tool.rules.toggle", args -> {
                    long id = args.requiredId("id");
                    boolean enabled = rules.toggle(id);
                    return Map.of("message", text.of(enabled ? "flash.rule.enabled" : "flash.rule.disabled"),
                            "id", id, "enabled", enabled);
                }, McpParam.integer("id", true, "tool.param.id")));
    }

    /**
     * A rule is submitted as a whole, because a condition list cannot be patched one row at a time: the position
     * of every predicate is part of its meaning. On update the whole list may stay out, in which case the stored
     * conditions are kept.
     */
    private static List<McpParam> ruleFields(boolean updating) {
        List<McpParam> fields = new ArrayList<>(List.of(
                McpParam.string("name", true, "tool.param.name"),
                McpParam.flag("enabled", false, "tool.param.enabled"),
                McpParam.integer("priority", false, "tool.param.priority"),
                McpParam.choice("matchMode", false, "tool.param.matchMode", MailRule.MatchMode.class),
                McpParam.integer("targetFolderId", true, "tool.param.targetFolderId"),
                McpParam.flag("stopOnMatch", false, "tool.param.stopOnMatch"),
                McpParam.choice("reviewStatus", false, "tool.param.ruleReviewStatus",
                        MailMessage.ReviewStatus.class),
                McpParam.objects("conditions", !updating, "tool.param.conditions",
                        McpParam.choice("field", true, "tool.param.field", RuleCondition.Field.class),
                        McpParam.choice("operator", true, "tool.param.operator", RuleCondition.Operator.class),
                        McpParam.string("value", false, "tool.param.value"),
                        McpParam.flag("caseSensitive", false, "tool.param.caseSensitive"),
                        McpParam.flag("negate", false, "tool.param.negate"))));
        if (updating) {
            fields.add(0, McpParam.integer("id", true, "tool.param.id"));
        }
        return fields;
    }

    private void apply(RuleForm form, McpArgs args) {
        form.setName(args.text("name", form.getName()));
        form.setEnabled(args.flag("enabled", form.isEnabled()));
        form.setPriority(args.integer("priority", form.getPriority()));
        form.setMatchMode(args.choice("matchMode", MailRule.MatchMode.class, form.getMatchMode()));
        if (args.present("targetFolderId")) {
            form.setTargetFolderId(args.id("targetFolderId"));
        }
        form.setStopOnMatch(args.flag("stopOnMatch", form.isStopOnMatch()));
        // The triage is the one argument a caller may also take away: naming it empty or NONE is the "leave
        // alone" of the page, while leaving it out of the call keeps what is stored.
        String triage = args.string("reviewStatus");
        if (triage != null) {
            form.setReviewStatus(triage.isEmpty() || "NONE".equalsIgnoreCase(triage)
                    ? null : args.choice("reviewStatus", MailMessage.ReviewStatus.class));
        }
        List<Map<String, Object>> rows = args.rows("conditions");
        if (!rows.isEmpty()) {
            form.setConditions(rows.stream().map(row -> condition(args.child(row))).toList());
        }
    }

    private RuleForm.ConditionRow condition(McpArgs row) {
        RuleForm.ConditionRow condition = new RuleForm.ConditionRow();
        condition.setField(row.text("field", condition.getField()));
        condition.setOperator(row.text("operator", condition.getOperator()));
        condition.setValue(row.text("value", null));
        condition.setCaseSensitive(row.flag("caseSensitive", false));
        condition.setNegate(row.flag("negate", false));
        return condition;
    }

    private Map<String, Object> ruleRow(long id, String message) {
        MailRule rule = rules.require(id);
        Map<String, Object> row = McpRows.view(rule);
        row.put("definition", rule.definition());
        row.put("message", message);
        return row;
    }
}
