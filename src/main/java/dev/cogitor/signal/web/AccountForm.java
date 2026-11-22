package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.MailAccount;
import lombok.Getter;
import lombok.Setter;

/**
 * Bound from {@code accounts/form.html}. {@code password} is write-only: it is never rendered back,
 * an empty value on update keeps the stored secret.
 */
@Getter
@Setter
public class AccountForm {

    private Long id;
    private long version;
    private String name;
    private MailAccount.Protocol protocol = MailAccount.Protocol.IMAP;
    private String host;
    private Integer port;
    private String username;
    private String password;
    private MailAccount.SecurityMode security = MailAccount.SecurityMode.SSL;
    private String mailboxList;
    private String extraProps = "{}";
    private Integer pollIntervalSec = 300;
    private Integer readBatchSize = 50;
    private MailAccount.PostAction postAction = MailAccount.PostAction.KEEP;
    private boolean enabled = true;

    public static AccountForm empty() {
        return new AccountForm();
    }

    public static AccountForm of(MailAccount account) {
        AccountForm form = new AccountForm();
        form.id = account.id();
        form.version = account.version();
        form.name = account.name();
        form.protocol = account.protocol();
        form.host = account.host();
        form.port = account.port();
        form.username = account.username();
        form.security = account.security();
        form.mailboxList = account.mailboxList();
        form.extraProps = account.extraProps() == null ? "{}" : account.extraProps();
        form.pollIntervalSec = account.pollIntervalSec();
        form.readBatchSize = account.readBatchSize();
        form.postAction = account.postAction();
        form.enabled = account.enabled();
        return form;
    }
}
