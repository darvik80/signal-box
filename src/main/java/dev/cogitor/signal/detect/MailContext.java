package dev.cogitor.signal.detect;

import java.time.Instant;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Everything a detector or a rule may look at. Header keys are lower-cased.
 */
public record MailContext(
        String subject,
        String fromAddress,
        String fromName,
        String fromDomain,
        List<String> to,
        List<String> cc,
        Map<String, List<String>> headers,
        Instant sentAt,
        Instant receivedAt,
        long sizeBytes,
        List<AttachmentInfo> attachments,
        String plainText,
        String htmlText) {

    private static final Pattern TAGS = Pattern.compile("<[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern LINK_ATTRIBUTE = Pattern.compile(
            "(?i)\\b(?:href|src|data-url)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))");
    private static final Pattern BARE_URL = Pattern.compile("(?i)https?://[^\\s\"'<>()\\[\\]{}|\\\\^]+");

    public boolean hasAttachments() {
        return !attachments.isEmpty();
    }

    public String header(String name) {
        List<String> values = headers.get(name.toLowerCase());
        return values == null || values.isEmpty() ? null : values.getFirst();
    }

    public List<String> headerValues(String name) {
        return headers.getOrDefault(name.toLowerCase(), List.of());
    }

    public String listId() {
        return header("list-id");
    }

    public boolean hasHtml() {
        return htmlText != null;
    }

    /**
     * Text used by {@code BODY_TEXT} rules: the plain part when present, otherwise a tag-stripped HTML body.
     * A label a campaign mailer only ever puts in the markup is therefore invisible here, which is what
     * {@code BODY_HTML} exists for: it reads the HTML part itself, tags included.
     */
    public String searchableText() {
        if (plainText != null && !plainText.isBlank()) {
            return plainText;
        }
        if (htmlText == null) {
            return "";
        }
        return WHITESPACE.matcher(TAGS.matcher(htmlText).replaceAll(" ")).replaceAll(" ").trim();
    }

    public List<String> attachmentNames() {
        return attachments.stream()
                .map(AttachmentInfo::fileName)
                .filter(name -> name != null && !name.isBlank())
                .toList();
    }

    /**
     * Every address the message points at: the targets of the markup links, the addresses written out as text,
     * and the address a tracker URL itself carries in its query.
     *
     * <p>A campaign mailer rarely spells its real target out in prose - an apply button is an
     * {@code href} whose query parameter is the posting. The wrapper is unfolded here so a report pattern can
     * match the address the sender meant rather than the counter of the sender.
     *
     * <p>Anchor, {@code mailto:} and {@code cid:} references are left out: they address the message itself,
     * not something a reader can act on.
     */
    public List<String> linkUrls() {
        Set<String> urls = new LinkedHashSet<>();
        if (htmlText != null) {
            collectLinks(htmlText, urls);
        }
        collectLinks(searchableText(), urls);
        return List.copyOf(urls);
    }

    /**
     * The addresses written inside one piece of the message, which is how a report that splits a digest into
     * rows asks for the link of a single item of it. A fragment of stripped text carries its addresses as
     * words, a fragment of markup as attributes; both are read here, so the caller hands over the region its
     * row pattern matched without caring which of the two it came from.
     */
    public static List<String> linksIn(String fragment) {
        if (fragment == null || fragment.isBlank()) {
            return List.of();
        }
        Set<String> urls = new LinkedHashSet<>();
        collectLinks(fragment, urls);
        return List.copyOf(urls);
    }

    private static void collectLinks(String text, Set<String> urls) {
        Matcher attribute = LINK_ATTRIBUTE.matcher(text);
        while (attribute.find()) {
            collectUrl(attribute.group(1) != null ? attribute.group(1) : attribute.group(2), urls);
            if (attribute.group(1) == null && attribute.group(2) == null) {
                collectUrl(attribute.group(3), urls);
            }
        }
        Matcher bare = BARE_URL.matcher(text);
        while (bare.find()) {
            collectUrl(bare.group(), urls);
        }
    }

    private static void collectUrl(String candidate, Set<String> urls) {
        if (candidate == null) {
            return;
        }
        String url = unescapeEntities(candidate.trim());
        if (isHttp(url)) {
            urls.add(url);
        }
        // a trailing quote or punctuation mark is part of the markup, not of the address
        String trimmed = trimTrailing(url);
        if (isHttp(trimmed)) {
            urls.add(trimmed);
        }
        unwrapTarget(url, urls);
    }

    /**
     * The target of a redirect link, {@code https://tracker.example/go?url=https%3A%2F%2Fhost%2Fposting}.
     * Only a parameter whose name says "target" is followed, so a tracking id is never mistaken for one.
     */
    private static void unwrapTarget(String url, Set<String> urls) {
        int mark = url.indexOf('?');
        if (mark < 0 || mark == url.length() - 1) {
            return;
        }
        for (String pair : url.substring(mark + 1).split("&")) {
            int equals = pair.indexOf('=');
            if (equals <= 0 || !isTargetParameter(pair.substring(0, equals))) {
                continue;
            }
            String target = percentDecode(pair.substring(equals + 1));
            if (isHttp(target)) {
                urls.add(target);
            }
        }
    }

    private static boolean isTargetParameter(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        return key.equals("url") || key.equals("u") || key.equals("link") || key.startsWith("target")
                || key.startsWith("redirect") || key.equals("dest") || key.equals("continue")
                || key.endsWith("returnurl");
    }

    private static boolean isHttp(String value) {
        return value.regionMatches(true, 0, "http://", 0, 7) || value.regionMatches(true, 0, "https://", 0, 8);
    }

    private static String trimTrailing(String value) {
        int end = value.length();
        while (end > 0 && ")],;'.\"".indexOf(value.charAt(end - 1)) >= 0) {
            end--;
        }
        return value.substring(0, end);
    }

    /**
     * Percent-decoding of one query value. A {@code +} stays a {@code +}: an encoded address is written by the
     * sender, not by a form, so treating a plus as a space would corrupt it.
     */
    private static String percentDecode(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    /**
     * The entities a mail client leaves inside an attribute, most often the {@code &amp;} of a tracker query.
     */
    private static String unescapeEntities(String value) {
        if (value.indexOf('&') < 0) {
            return value;
        }
        return value.replace("&amp;", "&").replace("&#38;", "&").replace("&quot;", "\"")
                .replace("&#34;", "\"").replace("&apos;", "'").replace("&#39;", "'")
                .replace("&nbsp;", " ");
    }

    public List<String> attachmentTypes() {
        return attachments.stream().map(AttachmentInfo::contentType).distinct().toList();
    }
}
