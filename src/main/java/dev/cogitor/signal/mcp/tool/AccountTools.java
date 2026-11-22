package dev.cogitor.signal.mcp.tool;

import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.web.AccountForm;
import dev.cogitor.signal.web.AccountService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Accounts page: browse, edit, enable, poll and test the configured mail sources.
 */
@Component
@RequiredArgsConstructor
public class AccountTools implements McpToolProvider {

    private final AccountService accounts;
    private final UiText text;

    @Override
    public List<McpTool> tools() {
        List<McpParam> fields = fields();
        return List.of(
                McpTool.read("accounts_list", "tool.accounts.list", args ->
                        McpRows.list("accounts", accounts.findAll().stream().map(McpRows::account).toList())),

                McpTool.read("accounts_get", "tool.accounts.get",
                        args -> accountRow(args.requiredId("id"))),

                McpTool.read("accounts_mailboxes", "tool.accounts.mailboxes", args -> {
                    long id = args.requiredId("id");
                    List<String> server = accounts.listMailboxes(id);
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", id);
                    row.put("mailboxes", server);
                    row.put("count", server.size());
                    // the comparison a caller needs: what the account asks for against what the server has
                    row.put("configured", accounts.require(id).mailboxes());
                    return row;
                }, McpParam.integer("id", true, "tool.param.id")),

                McpTool.write("accounts_create", "tool.accounts.create", args -> {
                    AccountForm form = new AccountForm();
                    apply(form, args);
                    McpToolException.reject(accounts.validate(form, true), text);
                    long id = accounts.create(form);
                    return accountRow(id, text.of("flash.account.created", form.getName()));
                }, fields),

                McpTool.write("accounts_update", "tool.accounts.update", args -> {
                    long id = args.requiredId("id");
                    AccountForm form = accounts.formFor(id);
                    apply(form, args);
                    McpToolException.reject(accounts.validate(form, false), text);
                    accounts.update(id, form);
                    return accountRow(id, text.of("flash.account.updated", form.getName()));
                }, withId(fields)),

                McpTool.remove("accounts_delete", "tool.accounts.delete", args -> {
                    long id = args.requiredId("id");
                    String name = accounts.require(id).name();
                    accounts.delete(id);
                    return Map.of("message", text.of("flash.account.deleted", name), "id", id);
                }, McpParam.integer("id", true, "tool.param.id")),

                McpTool.write("accounts_toggle", "tool.accounts.toggle", args -> {
                    long id = args.requiredId("id");
                    boolean enabled = accounts.toggle(id);
                    return Map.of("message", text.of(enabled ? "flash.account.pollingEnabled"
                                    : "flash.account.pollingDisabled"),
                            "id", id, "enabled", enabled);
                }, McpParam.integer("id", true, "tool.param.id")),

                McpTool.run("accounts_poll", "tool.accounts.poll", args -> {
                    var result = accounts.pollNow(args.requiredId("id"));
                    String summary = text.of("flash.account.pollSummary", result.ingested(), result.skipped());
                    Map<String, Object> row = McpRows.message(text,
                            result.errors().isEmpty() ? "flash.account.pollFinished"
                                    : "flash.account.pollFinishedWithErrors",
                            summary, String.join("; ", result.errors()));
                    row.put("ingested", result.ingested());
                    row.put("skipped", result.skipped());
                    row.put("errors", result.errors());
                    return row;
                }, McpParam.integer("id", true, "tool.param.id")),

                McpTool.run("accounts_test", "tool.accounts.test", args -> {
                    var test = accounts.testConnection(args.requiredId("id"));
                    return Map.of("message", text.of(test.success() ? "flash.account.testOk"
                                    : "flash.account.testFailed", test.message()),
                            "success", test.success(), "detail", test.message());
                }, McpParam.integer("id", true, "tool.param.id")));
    }

    /**
     * The mutable fields of an account. All of them are optional, and the stored value is the default of every
     * one, which is what makes {@code accounts_update} a patch instead of a full replacement.
     */
    private List<McpParam> fields() {
        return List.of(
                McpParam.string("name", false, "tool.param.name"),
                McpParam.choice("protocol", false, "tool.param.protocol", MailAccount.Protocol.class),
                McpParam.string("host", false, "tool.param.host"),
                McpParam.integer("port", false, "tool.param.port"),
                McpParam.string("username", false, "tool.param.username"),
                McpParam.string("password", false, "tool.param.password"),
                McpParam.choice("security", false, "tool.param.security", MailAccount.SecurityMode.class),
                McpParam.string("mailboxList", false, "tool.param.mailboxList"),
                McpParam.string("extraProps", false, "tool.param.extraProps"),
                McpParam.integer("pollIntervalSec", false, "tool.param.pollIntervalSec"),
                McpParam.integer("readBatchSize", false, "tool.param.readBatchSize"),
                McpParam.choice("postAction", false, "tool.param.postAction", MailAccount.PostAction.class),
                McpParam.flag("enabled", false, "tool.param.enabled"));
    }

    private static List<McpParam> withId(List<McpParam> fields) {
        List<McpParam> params = new ArrayList<>(fields.size() + 1);
        params.add(McpParam.integer("id", true, "tool.param.id"));
        params.addAll(fields);
        return params;
    }

    private void apply(AccountForm form, McpArgs args) {
        form.setName(args.text("name", form.getName()));
        form.setProtocol(args.choice("protocol", MailAccount.Protocol.class, form.getProtocol()));
        form.setHost(args.text("host", form.getHost()));
        form.setPort(args.integer("port", form.getPort()));
        form.setUsername(args.text("username", form.getUsername()));
        if (args.present("password")) {
            form.setPassword(args.string("password"));
        }
        form.setSecurity(args.choice("security", MailAccount.SecurityMode.class, form.getSecurity()));
        form.setMailboxList(args.text("mailboxList", form.getMailboxList()));
        form.setExtraProps(args.text("extraProps", form.getExtraProps()));
        form.setPollIntervalSec(args.integer("pollIntervalSec", form.getPollIntervalSec()));
        form.setReadBatchSize(args.integer("readBatchSize", form.getReadBatchSize()));
        form.setPostAction(args.choice("postAction", MailAccount.PostAction.class, form.getPostAction()));
        form.setEnabled(args.flag("enabled", form.isEnabled()));
    }

    private Map<String, Object> accountRow(long id) {
        return accountRow(id, null);
    }

    private Map<String, Object> accountRow(long id, String message) {
        MailAccount account = accounts.require(id);
        Map<String, Object> row = McpRows.account(account);
        row.put("passwordSet", account.secretCipher() != null && !account.secretCipher().isBlank());
        if (message != null) {
            row.put("message", message);
        }
        return row;
    }
}
