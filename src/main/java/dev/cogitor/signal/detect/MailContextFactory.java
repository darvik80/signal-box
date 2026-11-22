package dev.cogitor.signal.detect;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.MailProcessingException;
import jakarta.mail.BodyPart;
import jakarta.mail.Header;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeUtility;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Turns raw {@code .eml} bytes into a {@link MailContext}: headers, envelope, attachment metadata and a
 * size-limited body preview.
 */
@Component
public class MailContextFactory {

    private static final int MAX_DEPTH = 10;
    private static final Session PARSING_SESSION = Session.getInstance(new Properties());

    private final int maxBodyChars;
    private final UiText text;

    public MailContextFactory(AppProperties properties, UiText text) {
        this.maxBodyChars = properties.processing().maxBodyChars();
        this.text = text;
    }

    public MailContext create(byte[] raw, Instant receivedFallback) {
        MimeMessage mime;
        try {
            mime = new MimeMessage(PARSING_SESSION, new ByteArrayInputStream(raw));
        } catch (MessagingException e) {
            throw new MailProcessingException(text.of("error.mime.parse"), e);
        }
        try {
            Map<String, List<String>> headers = new LinkedHashMap<>();
            Enumeration<Header> all = mime.getAllHeaders();
            while (all.hasMoreElements()) {
                Header header = all.nextElement();
                headers.computeIfAbsent(header.getName().toLowerCase(Locale.ROOT), key -> new ArrayList<>())
                        .add(header.getValue());
            }
            BodyCollector collector = new BodyCollector(maxBodyChars);
            collector.walk(mime, 0);

            InternetAddress from = firstAddress(mime);
            Instant sentAt = mime.getSentDate() != null ? mime.getSentDate().toInstant() : null;
            return new MailContext(
                    decode(mime.getSubject()),
                    from == null ? null : from.getAddress(),
                    from == null ? null : decode(from.getPersonal()),
                    from == null ? null : domainOf(from.getAddress()),
                    addresses(mime.getRecipients(Message.RecipientType.TO)),
                    addresses(mime.getRecipients(Message.RecipientType.CC)),
                    Map.copyOf(headers),
                    sentAt,
                    receivedFallback,
                    raw.length,
                    List.copyOf(collector.attachments),
                    collector.plainText,
                    collector.htmlText);
        } catch (MessagingException | IOException e) {
            throw new MailProcessingException(text.of("error.mime.read"), e);
        }
    }

    public String domainOf(String address) {
        if (address == null) {
            return null;
        }
        int at = address.lastIndexOf('@');
        return at < 0 ? null : address.substring(at + 1).toLowerCase(Locale.ROOT);
    }

    private static InternetAddress firstAddress(MimeMessage mime) throws MessagingException {
        jakarta.mail.Address[] from = mime.getFrom();
        if (from == null || from.length == 0) {
            return null;
        }
        return from[0] instanceof InternetAddress address ? address : new InternetAddress(from[0].toString());
    }

    private static List<String> addresses(jakarta.mail.Address[] addresses) {
        if (addresses == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>(addresses.length);
        for (jakarta.mail.Address address : addresses) {
            if (address instanceof InternetAddress internetAddress) {
                result.add(internetAddress.getAddress());
            } else if (address != null) {
                result.add(address.toString());
            }
        }
        return List.copyOf(result);
    }

    private static String decode(String value) {
        if (value == null) {
            return null;
        }
        try {
            return MimeUtility.decodeText(value);
        } catch (Exception e) {
            return value;
        }
    }

    private static String contentTypeOf(Part part) {
        try {
            String value = part.getContentType();
            return value == null ? "application/octet-stream" : value.toLowerCase(Locale.ROOT);
        } catch (MessagingException e) {
            return "application/octet-stream";
        }
    }

    private static String baseType(String contentType) {
        int semicolon = contentType.indexOf(';');
        return (semicolon < 0 ? contentType : contentType.substring(0, semicolon)).trim();
    }

    private static Charset charsetOf(Part part) {
        try {
            ContentType type = new ContentType(part.getContentType());
            String charset = type.getParameter("charset");
            if (charset != null) {
                return Charset.forName(MimeUtility.javaCharset(charset.trim()));
            }
        } catch (Exception ignored) {
            // fall through to UTF-8
        }
        return StandardCharsets.UTF_8;
    }

    private static String fileNameOf(Part part) {
        try {
            String name = part.getFileName();
            return name == null ? null : decode(name);
        } catch (MessagingException e) {
            return null;
        }
    }

    /**
     * Walks the MIME tree once, collecting the first text/plain and text/html bodies plus attachment metadata.
     */
    private static final class BodyCollector {

        private final int limit;
        private final List<AttachmentInfo> attachments = new ArrayList<>();
        private String plainText;
        private String htmlText;

        private BodyCollector(int limit) {
            this.limit = limit;
        }

        private void walk(Part part, int depth) throws MessagingException, IOException {
            if (depth > MAX_DEPTH) {
                return;
            }
            String contentType = contentTypeOf(part);
            if (part.isMimeType("multipart/*")) {
                Multipart multipart = (Multipart) part.getContent();
                for (int i = 0; i < multipart.getCount(); i++) {
                    BodyPart bodyPart = multipart.getBodyPart(i);
                    if (bodyPart != null) {
                        walk(bodyPart, depth + 1);
                    }
                }
                return;
            }
            String fileName = fileNameOf(part);
            boolean attachment = Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) || fileName != null;
            if (attachment) {
                attachments.add(new AttachmentInfo(fileName, baseType(contentType), Math.max(part.getSize(), -1)));
                return;
            }
            String base = baseType(contentType);
            if (base.equals("text/plain")) {
                if (plainText == null) {
                    plainText = readText(part);
                }
            } else if (base.equals("text/html")) {
                if (htmlText == null) {
                    htmlText = readText(part);
                }
            } else if (base.equals("message/rfc822")) {
                attachments.add(new AttachmentInfo(fileName, base, Math.max(part.getSize(), -1)));
            }
        }

        private String readText(Part part) throws MessagingException, IOException {
            Object content = part.getContent();
            if (content instanceof String text) {
                return truncate(text);
            }
            if (content instanceof InputStream stream) {
                try (InputStream input = stream) {
                    byte[] bytes = input.readNBytes(limit * 2);
                    return truncate(new String(bytes, charsetOf(part)));
                }
            }
            return null;
        }

        private String truncate(String text) {
            if (text == null) {
                return null;
            }
            return text.length() <= limit ? text : text.substring(0, limit);
        }
    }
}
