package dev.cogitor.signal.detect;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.i18n.UiText;
import jakarta.mail.internet.MimeUtility;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Header extraction and MIME walking: RFC 2047 subjects, missing headers, attachment metadata, body preview.
 */
class MailContextFactoryTest {

    private static final Instant RECEIVED = Instant.parse("2026-11-01T10:00:05Z");

    @Test
    void extractsEnvelopeAndHeaders() {
        String raw = simpleMessage("Invoice 2026-11 ready");
        MailContext context = context(raw);

        assertThat(context.subject()).isEqualTo("Invoice 2026-11 ready");
        assertThat(context.fromAddress()).isEqualTo("billing@example.org");
        assertThat(context.fromName()).isEqualTo("Example Billing");
        assertThat(context.fromDomain()).isEqualTo("example.org");
        assertThat(context.to()).containsExactly("me@cogitor.dev", "team@cogitor.dev");
        assertThat(context.cc()).containsExactly("boss@cogitor.dev");
        assertThat(context.header("Message-ID")).isEqualTo("<abc@example.org>");
        assertThat(context.listId()).isEqualTo("<news.example.org>");
        assertThat(context.sentAt()).isEqualTo(Instant.parse("2026-11-01T09:59:00Z"));
        assertThat(context.receivedAt()).isEqualTo(RECEIVED);
        assertThat(context.sizeBytes()).isEqualTo(raw.getBytes(StandardCharsets.UTF_8).length);
        assertThat(context.plainText()).startsWith("Your invoice is attached.");
    }

    @Test
    void decodesRfc2047SubjectsAndPersonalNames() throws Exception {
        String subject = MimeUtility.encodeText("Счёт за ноябрь", "UTF-8", "B");
        String personal = MimeUtility.encodeText("Бухгалтерия", "UTF-8", "B");
        String raw = message(
                "From: " + personal + " <billing@example.org>",
                "Subject: " + subject,
                "Date: Sun, 1 Nov 2026 09:59:00 +0000",
                "Content-Type: text/plain; charset=UTF-8",
                "",
                "Тело письма");

        MailContext context = context(raw);

        assertThat(context.subject()).isEqualTo("Счёт за ноябрь");
        assertThat(context.fromName()).isEqualTo("Бухгалтерия");
        assertThat(context.plainText()).startsWith("Тело письма");
    }

    @Test
    void toleratesMissingHeaders() {
        MailContext context = context(message("Date: Sun, 1 Nov 2026 09:59:00 +0000", "", "no headers at all"));

        assertThat(context.subject()).isNull();
        assertThat(context.fromAddress()).isNull();
        assertThat(context.fromName()).isNull();
        assertThat(context.fromDomain()).isNull();
        assertThat(context.to()).isEmpty();
        assertThat(context.cc()).isEmpty();
        assertThat(context.hasAttachments()).isFalse();
        assertThat(context.header("List-Id")).isNull();
        assertThat(context.headerValues("X-Missing")).isEmpty();
        assertThat(context.plainText()).contains("no headers at all");
    }

    @Test
    void collectsAttachmentMetadata() {
        MailContext context = context(multipartWithAttachment());

        assertThat(context.hasAttachments()).isTrue();
        assertThat(context.attachments()).singleElement().satisfies(attachment -> {
            assertThat(attachment.fileName()).isEqualTo("invoice.pdf");
            assertThat(attachment.contentType()).isEqualTo("application/pdf");
            assertThat(attachment.size()).isPositive();
        });
        assertThat(context.attachmentNames()).containsExactly("invoice.pdf");
        assertThat(context.attachmentTypes()).containsExactly("application/pdf");
        assertThat(context.plainText()).startsWith("Your invoice is attached.");
    }

    @Test
    void reportsHtmlOnlyMessages() {
        String raw = message(
                "From: news@example.org",
                "Subject: Weekly digest",
                "Date: Sun, 1 Nov 2026 09:59:00 +0000",
                "Content-Type: text/html; charset=UTF-8",
                "",
                "<html><body><p>Weekly <b>digest</b></p></body></html>");

        MailContext context = context(raw);

        assertThat(context.hasHtml()).isTrue();
        assertThat(context.plainText()).isNull();
        assertThat(context.searchableText()).isEqualTo("Weekly digest");
    }

    @Test
    void truncatesTheBodyPreview() {
        String raw = message(
                "From: news@example.org",
                "Subject: Long body",
                "Content-Type: text/plain; charset=UTF-8",
                "",
                "y".repeat(500));

        MailContext context = context(50, raw);

        assertThat(context.plainText()).hasSize(50);
        assertThat(context.sizeBytes()).isGreaterThan(500);
    }

    @Test
    void honoursTheDeclaredCharset() {
        byte[] head = message(
                "From: billing@example.org",
                "Subject: charset",
                "Content-Type: text/plain; charset=ISO-8859-1",
                "").getBytes(StandardCharsets.US_ASCII);
        byte[] body = "café au lait".getBytes(StandardCharsets.ISO_8859_1);
        byte[] raw = new byte[head.length + body.length];
        System.arraycopy(head, 0, raw, 0, head.length);
        System.arraycopy(body, 0, raw, head.length, body.length);

        assertThat(factory(1000).create(raw, RECEIVED).plainText()).contains("café au lait");
    }

    @Test
    void derivesTheDomainCaseInsensitively() {
        MailContextFactory factory = factory(1000);

        assertThat(factory.domainOf("User@Example.ORG")).isEqualTo("example.org");
        assertThat(factory.domainOf("no-at-sign")).isNull();
        assertThat(factory.domainOf(null)).isNull();
    }

    @Test
    void toleratesAnUnparseableDate() {
        MailContext context = context(message("From: billing@example.org", "Date: not-a-date", "", "body"));

        assertThat(context.sentAt()).isNull();
        assertThat(context.fromAddress()).isEqualTo("billing@example.org");
    }

    private static MailContext context(String raw) {
        return context(1000, raw);
    }

    private static MailContext context(int maxBodyChars, String raw) {
        return factory(maxBodyChars).create(raw.getBytes(StandardCharsets.UTF_8), RECEIVED);
    }

    private static MailContextFactory factory(int maxBodyChars) {
        AppProperties properties = new AppProperties("./build/test-storage", null, null,
                new AppProperties.Processing(null, 25, maxBodyChars, 10), null, null);
        return new MailContextFactory(properties, new UiText(new StaticMessageSource()));
    }

    private static String simpleMessage(String subject) {
        return message(
                "From: Example Billing <billing@example.org>",
                "To: me@cogitor.dev, team@cogitor.dev",
                "Cc: boss@cogitor.dev",
                "Message-ID: <abc@example.org>",
                "List-Id: <news.example.org>",
                "Subject: " + subject,
                "Date: Sun, 1 Nov 2026 09:59:00 +0000",
                "Content-Type: text/plain; charset=UTF-8",
                "",
                "Your invoice is attached.");
    }

    private static String multipartWithAttachment() {
        return message(
                "From: Example Billing <billing@example.org>",
                "Subject: Invoice",
                "Date: Sun, 1 Nov 2026 09:59:00 +0000",
                "MIME-Version: 1.0",
                "Content-Type: multipart/mixed; boundary=\"cut\"",
                "",
                "--cut",
                "Content-Type: text/plain; charset=UTF-8",
                "",
                "Your invoice is attached.",
                "--cut",
                "Content-Type: application/pdf; name=\"invoice.pdf\"",
                "Content-Disposition: attachment; filename=\"invoice.pdf\"",
                "Content-Transfer-Encoding: base64",
                "",
                "JVBERi0xLjQK",
                "--cut--");
    }

    private static String message(String... lines) {
        return String.join("\r\n", lines) + "\r\n";
    }
}
