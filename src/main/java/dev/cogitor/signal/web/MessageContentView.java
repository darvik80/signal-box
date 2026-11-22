package dev.cogitor.signal.web;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeUtility;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * Extracts attachment bytes and complete body parts from a stored EML on demand.
 *
 * <p>The traversal mirrors {@code MailContextFactory} exactly (same predicate, same order) so an index
 * shown on the message page resolves to the same part the ingestion counted.
 */
@Component
public class MessageContentView {

    private static final Session SESSION = Session.getInstance(new Properties());
    private static final int MAX_DEPTH = 10;

    /**
     * Ceiling of one body part. The preview of the detection context is cut much earlier because it feeds rules;
     * a renderer needs a whole document, and this is what bounds one read instead of the file on disk.
     */
    private static final int MAX_BODY_BYTES = 1 << 20;

    public AttachmentPayload attachment(byte[] raw, int index) throws MessagingException, IOException {
        List<Part> parts = new ArrayList<>();
        collect(new MimeMessage(SESSION, new ByteArrayInputStream(raw)), 0, parts);
        if (index < 0 || index >= parts.size()) {
            return null;
        }
        Part part = parts.get(index);
        try (InputStream input = part.getInputStream()) {
            return new AttachmentPayload(fileNameOf(part), baseType(part.getContentType()), input.readAllBytes());
        }
    }

    /**
     * One image referenced by its Content-ID, which is how an HTML body asks for a picture the message carries
     * rather than fetching one from the internet.
     *
     * <p>Only images are handed out: a part of another type served from this application's origin would be read
     * as markup or as script by the browser that asks for it.
     */
    public AttachmentPayload inlineImage(byte[] raw, String cid) throws MessagingException, IOException {
        Part part = findImage(new MimeMessage(SESSION, new ByteArrayInputStream(raw)), 0, bareCid(cid));
        if (part == null) {
            return null;
        }
        try (InputStream input = part.getInputStream()) {
            return new AttachmentPayload(bareCid(cid), baseType(part.getContentType()), input.readAllBytes());
        }
    }

    /**
     * The whole body of one kind - the plain text part or the HTML one - together with the Content-IDs of the
     * images the message carries inline.
     */
    public Body body(byte[] raw, boolean html) throws MessagingException, IOException {
        BodySink sink = new BodySink();
        read(new MimeMessage(SESSION, new ByteArrayInputStream(raw)), 0, html, sink);
        return new Body(sink.content, Set.copyOf(sink.cids));
    }

    private static void read(Part part, int depth, boolean html, BodySink sink) throws MessagingException, IOException {
        if (depth > MAX_DEPTH) {
            return;
        }
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart bodyPart = multipart.getBodyPart(i);
                if (bodyPart != null) {
                    read(bodyPart, depth + 1, html, sink);
                }
            }
            return;
        }
        String type = baseType(part.getContentType());
        String cid = contentIdOf(part);
        if (cid != null && type.startsWith("image/")) {
            sink.cids.add(cid);
        }
        if (sink.content == null && type.equals(html ? "text/html" : "text/plain")) {
            sink.content = textOf(part);
        }
    }

    private static Part findImage(Part part, int depth, String cid) throws MessagingException, IOException {
        if (depth > MAX_DEPTH || cid.isEmpty()) {
            return null;
        }
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart bodyPart = multipart.getBodyPart(i);
                Part found = bodyPart == null ? null : findImage(bodyPart, depth + 1, cid);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
        return cid.equals(contentIdOf(part)) && baseType(part.getContentType()).startsWith("image/") ? part : null;
    }

    private static String textOf(Part part) throws MessagingException, IOException {
        Object content = part.getContent();
        if (content instanceof String text) {
            return text;
        }
        if (content instanceof InputStream stream) {
            try (InputStream input = stream) {
                return new String(input.readNBytes(MAX_BODY_BYTES), charsetOf(part));
            }
        }
        return null;
    }

    private static Charset charsetOf(Part part) {
        try {
            String charset = new ContentType(part.getContentType()).getParameter("charset");
            if (charset != null) {
                return Charset.forName(MimeUtility.javaCharset(charset.trim()));
            }
        } catch (Exception ignored) {
            // fall through to UTF-8, which is what a message without a declared charset means today
        }
        return StandardCharsets.UTF_8;
    }

    /** A Content-ID is written with angle brackets in the headers and without them in a {@code cid:} link. */
    static String bareCid(String value) {
        if (value == null) {
            return "";
        }
        String bare = value.trim();
        if (bare.startsWith("<") && bare.endsWith(">") && bare.length() > 2) {
            bare = bare.substring(1, bare.length() - 1).trim();
        }
        return bare;
    }

    private static String contentIdOf(Part part) {
        try {
            String[] values = part.getHeader("Content-ID");
            String bare = values == null || values.length == 0 ? "" : bareCid(values[0]);
            return bare.isEmpty() ? null : bare;
        } catch (MessagingException e) {
            return null;
        }
    }

    private static void collect(Part part, int depth, List<Part> parts) throws MessagingException, IOException {
        if (depth > MAX_DEPTH) {
            return;
        }
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart bodyPart = multipart.getBodyPart(i);
                if (bodyPart != null) {
                    collect(bodyPart, depth + 1, parts);
                }
            }
            return;
        }
        String fileName = fileNameOf(part);
        if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) || fileName != null) {
            parts.add(part);
            return;
        }
        if (baseType(part.getContentType()).equals("message/rfc822")) {
            parts.add(part);
        }
    }

    private static String fileNameOf(Part part) {
        try {
            String name = part.getFileName();
            return name == null ? null : MimeUtility.decodeText(name);
        } catch (MessagingException | java.io.UnsupportedEncodingException e) {
            return null;
        }
    }

    private static String baseType(String contentType) {
        if (contentType == null) {
            return "application/octet-stream";
        }
        int semicolon = contentType.indexOf(';');
        return (semicolon < 0 ? contentType : contentType.substring(0, semicolon)).trim();
    }

    public record AttachmentPayload(String fileName, String contentType, byte[] bytes) {

        public String fileNameOrFallback(int index) {
            return fileName == null || fileName.isBlank() ? "attachment-" + (index + 1) : fileName;
        }
    }

    /**
     * A body part as stored, with the inline images the message offers to it.
     *
     * @param content   the part, {@code null} when the message has no part of the asked kind
     * @param inlineCids Content-IDs of the image parts, which is what tells a renderer which {@code cid:} link
     *                   can be served and which one the sender never attached
     */
    public record Body(String content, Set<String> inlineCids) {

        public Body {
            inlineCids = inlineCids == null ? Set.of() : Set.copyOf(inlineCids);
        }

        public boolean hasContent() {
            return content != null && !content.isBlank();
        }
    }

    /** The accumulator of one walk, so a body and its inline images are found in a single pass over the MIME tree. */
    private static final class BodySink {

        private String content;
        private final Set<String> cids = new LinkedHashSet<>();
    }
}
