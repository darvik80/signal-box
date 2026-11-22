package dev.cogitor.signal.web;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Safelist;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The HTML part of a message as markup the message page may carry.
 *
 * <p>A mail body is markup written for a renderer the sender controls, and it is being read inside an
 * authenticated application. Everything that could act is therefore removed rather than neutralised: no script,
 * no style sheet, no frame, no form, no event handler. What survives is structure and the inline {@code style}
 * attributes that carry the layout of a mail template.
 *
 * <p>Two rewrites make the result readable rather than merely safe. A {@code cid:} reference is pointed at the
 * inline part of the same message, because a picture the sender attached cannot be fetched any other way; a
 * reference the message never carried is dropped instead of left to break. And every link leaves the page on
 * purpose: a mail body must not be able to navigate the application, so links open a window of their own and
 * carry neither the referrer nor a follow.
 */
@Component
public class MailHtmlView {

    private static final String INLINE_PATH = "/messages/";
    private static final String INLINE_QUERY = "/inline?cid=";
    private static final String CID_PREFIX = "cid:";

    /** The relations a link out of a mail body gets; spelled apart so no sentence is assembled in Java. */
    private static final String LINK_REL = String.join(" ", List.of("noopener", "noreferrer", "nofollow"));

    /** Attributes that name a place, and are therefore the only ones a scheme has to be checked on. */
    private static final List<String> REFERRING = List.of("href", "src", "background", "cite");

    /**
     * The markup a mail template is built from, listed rather than taken from {@code Safelist.relaxed()}: the
     * relaxed set declares protocol rules that would have to be re-tuned for the {@code cid:} rewrite below, and
     * a mail body needs neither applets nor anchors on foreign schemes.
     */
    private static final Safelist SAFE = new Safelist()
            .addTags("a", "abbr", "article", "aside", "b", "blockquote", "br", "caption", "cite", "code", "col",
                    "colgroup", "dd", "del", "dfn", "div", "dl", "dt", "em", "figcaption", "figure", "font",
                    "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "i", "img", "ins", "kbd", "li",
                    "main", "mark", "nav", "ol", "p", "pre", "q", "s", "samp", "section", "small", "span",
                    "strong", "sub", "sup", "table", "tbody", "td", "tfoot", "th", "thead", "tr", "u", "ul",
                    "var", "wbr", "center")
            .addAttributes(":all", "class", "id", "style", "dir", "lang", "title", "role", "width", "height",
                    "align", "valign", "bgcolor", "background", "border", "cellpadding", "cellspacing", "nowrap",
                    "hspace", "vspace")
            .addAttributes("a", "href", "name", "target", "rel")
            .addAttributes("img", "src", "alt")
            .addAttributes("font", "color", "size", "face")
            .addAttributes("blockquote", "cite")
            .addAttributes("del", "cite", "datetime")
            .addAttributes("ins", "cite", "datetime")
            .addAttributes("col", "span", "width")
            .addAttributes("colgroup", "span", "width")
            .addAttributes("table", "summary")
            .addAttributes("td", "colspan", "rowspan", "abbr", "scope")
            .addAttributes("th", "colspan", "rowspan", "abbr", "scope")
            .addAttributes("ol", "start", "reversed", "type")
            .addAttributes("ul", "type")
            .addEnforcedAttribute("a", "target", "_blank")
            .addEnforcedAttribute("a", "rel", LINK_REL)
            .addEnforcedAttribute("img", "referrerpolicy", "no-referrer")
            .addEnforcedAttribute("img", "loading", "lazy");

    /**
     * A cleaned fragment of the body, empty when there is nothing to show.
     *
     * @param messageId  the message whose inline parts the rewritten {@code cid:} links address
     * @param html       the HTML part as stored, which may be {@code null} when the message has none
     * @param inlineCids Content-IDs of the images that part may refer to
     */
    public String render(long messageId, String html, Set<String> inlineCids) {
        if (html == null || html.isBlank()) {
            return "";
        }
        Document dirty = Jsoup.parse(html);
        // pretty printing would re-flow the whitespace a mail table depends on
        dirty.outputSettings().prettyPrint(false);
        // the head of a mail document is style sheets and metadata, none of which belongs to this page
        dirty.select("head, style, script, link, meta, title").remove();
        rewriteReferences(messageId, dirty, inlineCids);
        dropUnusableStyles(dirty);
        dirty.select("img:not([src])").remove();
        Document.OutputSettings output = new Document.OutputSettings().prettyPrint(false);
        return Jsoup.clean(dirty.body().html(), "", SAFE, output);
    }

    /**
     * References resolved against the message itself.
     *
     * <p>A {@code cid:} link becomes the address of that part in this message, so the picture the sender
     * attached is shown without the browser reaching for another host. A link to a part the message does not
     * carry is removed, because an address that answers 404 only decorates the body with broken icons.
     */
    private static void rewriteReferences(long messageId, Document dirty, Set<String> inlineCids) {
        for (String name : REFERRING) {
            for (Element element : dirty.select("[" + name + "]")) {
                String value = element.attr(name);
                if (value.regionMatches(true, 0, CID_PREFIX, 0, CID_PREFIX.length())) {
                    String target = inlinePath(messageId, value.substring(CID_PREFIX.length()), inlineCids);
                    if (target == null) {
                        element.removeAttr(name);
                    } else {
                        element.attr(name, target);
                    }
                } else if (!readableScheme(value)) {
                    element.removeAttr(name);
                }
            }
        }
    }

    /**
     * The schemes a body may point at on its own.
     *
     * <p>Anything without a scheme is refused, relative addresses included: those resolve against this
     * application rather than against the sender's site, so the only pages they can reach are the operator's own.
     * The address this class writes for an inline part is absolute by the same reasoning - the request is made
     * against the page the reader is already looking at.
     */
    private static boolean readableScheme(String value) {
        String scheme = value.strip().toLowerCase(Locale.ROOT);
        return scheme.isEmpty() || scheme.startsWith("#")
                || scheme.startsWith("http:") || scheme.startsWith("https:") || scheme.startsWith("mailto:")
                || scheme.startsWith("tel:") || scheme.startsWith("data:image/");
    }

    /**
     * Inline styles that reach beyond their own element.
     *
     * <p>The attribute is kept for layout, which is what a mail template is made of, but a style that imports a
     * sheet or asks for script is dropped whole: it can only be there to do something the reader never agreed to.
     */
    private static void dropUnusableStyles(Document dirty) {
        for (Element element : dirty.select("[style]")) {
            String style = element.attr("style").toLowerCase(Locale.ROOT);
            if (style.contains("javascript") || style.contains("expression(") || style.contains("@import")) {
                element.removeAttr("style");
            }
        }
    }

    /** The address of one inline part, or {@code null} when this message never carried it. */
    private static String inlinePath(long messageId, String cid, Set<String> inlineCids) {
        String bare = MessageContentView.bareCid(cid);
        if (bare.isEmpty() || !inlineCids.contains(bare)) {
            return null;
        }
        // the identifier travels as a parameter, because a Content-ID may hold anything the sender put in it
        return INLINE_PATH + messageId + INLINE_QUERY + UriUtils.encodeQueryParam(bare, StandardCharsets.UTF_8);
    }
}
