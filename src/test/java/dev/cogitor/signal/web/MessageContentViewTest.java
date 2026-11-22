package dev.cogitor.signal.web;

import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reading a stored message back part by part.
 *
 * <p>The detection context hands out a body cut short on purpose, because a rule only needs to recognise the
 * message; a renderer and a machine caller need the document, and an HTML body cut between a tag and its end is
 * markup the browser has to repair. The Content-IDs collected in the same walk are what tells a {@code cid:}
 * reference of the sender from one that was never attached.
 */
class MessageContentViewTest {

    /** The smallest picture a mail template can carry: one pixel, base64 of a PNG. */
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==");

    private static final MessageContentView view = new MessageContentView();

    private static byte[] digest;
    private static byte[] textOnly;
    private static byte[] noteCarryingPart;

    @BeforeAll
    static void storeMessages() throws Exception {
        MimeMultipart related = new MimeMultipart("related");
        related.addBodyPart(textPart("<p>Digest <b>1</b> <img src=\"cid:logo\"></p>", "text/html; charset=UTF-8", null));
        related.addBodyPart(imagePart("logo"));

        MimeMultipart alternative = new MimeMultipart("alternative");
        alternative.addBodyPart(textPart("Digest 1", "text/plain; charset=UTF-8", null));
        MimeBodyPart nested = new MimeBodyPart();
        nested.setContent(related);
        alternative.addBodyPart(nested);
        digest = bytes(alternative);

        MimeMultipart plain = new MimeMultipart("alternative");
        plain.addBodyPart(textPart("Just text", "text/plain; charset=UTF-8", null));
        textOnly = bytes(plain);

        MimeMultipart notes = new MimeMultipart("related");
        notes.addBodyPart(textPart("<p>Read <b>this</b></p>", "text/html; charset=UTF-8", null));
        notes.addBodyPart(textPart("A note, not a picture", "text/plain; charset=UTF-8", "<note>"));
        noteCarryingPart = bytes(notes);
    }

    @Test
    void readsTheWholeHtmlPartTogetherWithThePicturesBesideIt() throws Exception {
        MessageContentView.Body body = view.body(digest, true);

        assertThat(body.content()).contains("<img src=\"cid:logo\">").contains("<b>1</b>");
        assertThat(body.inlineCids()).containsExactly("logo");
        assertThat(body.hasContent()).isTrue();
    }

    @Test
    void readsThePlainTextPartOfTheSameMessage() throws Exception {
        MessageContentView.Body body = view.body(digest, false);

        assertThat(body.content()).isEqualTo("Digest 1");
        assertThat(body.inlineCids()).containsExactly("logo");
    }

    @Test
    void aMessageWithoutTheAskedPartHasNone() throws Exception {
        MessageContentView.Body body = view.body(textOnly, true);

        assertThat(body.content()).isNull();
        assertThat(body.hasContent()).isFalse();
        assertThat(body.inlineCids()).isEmpty();
    }

    /**
     * The identifier is written with brackets in the header and without them in the body, and both have to reach
     * the same part - a sender that forgot one of the two would otherwise show the reader an empty box.
     */
    @Test
    void handsOutTheImageBehindEitherSpellingOfItsIdentifier() throws Exception {
        MessageContentView.AttachmentPayload image = view.inlineImage(digest, "logo");

        assertThat(image.bytes()).isEqualTo(PNG);
        assertThat(image.contentType()).isEqualTo("image/png");
        assertThat(view.inlineImage(digest, "<logo>").bytes()).isEqualTo(PNG);
    }

    @Test
    void anIdentifierTheMessageDoesNotCarryIsNoPart() throws Exception {
        assertThat(view.inlineImage(digest, "absent")).isNull();
        assertThat(view.inlineImage(digest, "")).isNull();
        assertThat(view.inlineImage(digest, "<>")).isNull();
    }

    /**
     * Only pictures are handed out. The bytes of another part would be read by the browser as markup or as
     * script of this application, and a mail body has no business asking for that.
     */
    @Test
    void aPartThatIsNotAnImageIsNeverServedAsAPicture() throws Exception {
        assertThat(view.inlineImage(noteCarryingPart, "note")).isNull();
        assertThat(view.body(noteCarryingPart, true).inlineCids()).isEmpty();
    }

    @Test
    void attachmentsAreStillCountedTheWayThePipelineCountedThem() throws Exception {
        assertThat(view.attachment(digest, 0)).isNull();
    }

    private static MimeBodyPart textPart(String content, String type, String cid) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        part.setContent(content, type);
        if (cid != null) {
            part.setHeader("Content-ID", cid);
        }
        return part;
    }

    private static MimeBodyPart imagePart(String cid) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        part.setContent(PNG, "image/png");
        part.setHeader("Content-ID", "<" + cid + ">");
        part.setDisposition(MimeBodyPart.INLINE);
        return part;
    }

    private static byte[] bytes(MimeMultipart multipart) throws Exception {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setSubject("Stored");
        message.setContent(multipart);
        message.saveChanges();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        message.writeTo(out);
        return out.toByteArray();
    }
}
