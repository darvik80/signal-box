package dev.cogitor.signal.web;

import dev.cogitor.signal.domain.MailAccount;
import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.MailFlowRegistrar;
import dev.cogitor.signal.mail.MailPollService;
import dev.cogitor.signal.mail.MailReceiverFactory;
import dev.cogitor.signal.mail.PasswordCipher;
import dev.cogitor.signal.repository.AccountRepository;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * What the account form refuses before anything is stored. The mailbox list has the widest gap between what an
 * operator types and what a server accepts, and one wrong name costs a failed poll every interval - silently,
 * because the polling loop never asks the operator again.
 */
class AccountServiceTest {

    private final AccountRepository accounts = mock(AccountRepository.class);
    private final AccountService service = new AccountService(accounts, mock(PasswordCipher.class),
            mock(MailFlowRegistrar.class), mock(MailPollService.class), mock(MailReceiverFactory.class),
            new UiText(new StaticMessageSource()));

    @Test
    void acceptsTheNamesAServerCanSelect() {
        assertThat(mailboxError(null)).isEmpty();
        assertThat(mailboxError("   ")).isEmpty();
        assertThat(mailboxError("INBOX")).isEmpty();
        assertThat(mailboxError(" INBOX , Drafts/2026 ")).isEmpty();
        assertThat(mailboxError("Sent Messages, linkedin-easy-apply")).isEmpty();
    }

    /**
     * A name the protocol forbids can never be selected, so it is refused here rather than reported once per
     * poll by the server.
     */
    @Test
    void refusesTheCharactersTheProtocolReserves() {
        assertThat(mailboxError("INBOX, Drafts%")).isEqualTo("field.account.mailboxName");
        assertThat(mailboxError("INBOX, \"Quoted\"")).isEqualTo("field.account.mailboxName");
        assertThat(mailboxError("INBOX, Drafts\\2026")).isEqualTo("field.account.mailboxName");
    }

    @Test
    void refusesANameLongerThanAMailboxCanBe() {
        assertThat(mailboxError("x".repeat(101))).isEqualTo("field.account.mailboxName");
    }

    /**
     * One flow holds one connection per mailbox and servers cap how many one login may hold, so a list that
     * grows past the budget fails at the point it is written instead of in the poll that follows.
     */
    @Test
    void refusesAListTooLongToPoll() {
        assertThat(mailboxError(String.join(",", Collections.nCopies(20, "Folder")))).isEmpty();
        assertThat(mailboxError(String.join(",", Collections.nCopies(21, "Folder"))))
                .isEqualTo("field.account.mailboxTooMany");
    }

    @Test
    void pop3IsNeverAskedForMailboxes() {
        AccountForm form = form(MailAccount.Protocol.POP3, "INBOX%");

        assertThat(service.validate(form, true)).doesNotContainKey("mailboxList");
    }

    private String mailboxError(String mailboxList) {
        AccountForm form = form(MailAccount.Protocol.IMAP, mailboxList);

        Map<String, MessageRef> errors = service.validate(form, true);
        MessageRef error = errors.get("mailboxList");
        return error == null ? "" : error.code();
    }

    private AccountForm form(MailAccount.Protocol protocol, String mailboxList) {
        AccountForm form = AccountForm.empty();
        form.setName("yandex");
        form.setProtocol(protocol);
        form.setHost("imap.example.org");
        form.setUsername("me@example.org");
        form.setPassword("secret");
        form.setMailboxList(mailboxList);
        when(accounts.findByName("yandex")).thenReturn(Optional.empty());
        return form;
    }
}
