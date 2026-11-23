package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.domain.RuleCondition.Field;
import dev.cogitor.signal.domain.RuleCondition.Operator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The condition matrix: every {@link Field} against the {@link Operator operators} that make sense for it.
 */
class RuleConditionEvaluatorTest {

    private final RuleConditionEvaluator evaluator = new RuleConditionEvaluator();

    static Stream<Case> matrix() {
        return Stream.of(
                // FROM: the whole address, case-insensitive unless the condition opts out
                new Case(Field.FROM, Operator.EQUALS, "billing@example.org", false, true),
                new Case(Field.FROM, Operator.EQUALS, "BILLING@example.org", false, true),
                new Case(Field.FROM, Operator.EQUALS, "BILLING@example.org", true, false),
                new Case(Field.FROM, Operator.CONTAINS, "billing@", true, true),
                new Case(Field.FROM, Operator.STARTS_WITH, "billing", true, true),
                new Case(Field.FROM, Operator.ENDS_WITH, "@example.org", true, true),
                new Case(Field.FROM, Operator.IN_LIST, "other@example.org, billing@example.org", false, true),
                new Case(Field.FROM, Operator.REGEX, "^billing@example\\.(org|com)$", true, true),
                // FROM_DOMAIN
                new Case(Field.FROM_DOMAIN, Operator.EQUALS, "example.org", true, true),
                new Case(Field.FROM_DOMAIN, Operator.ENDS_WITH, "example", true, false),
                // TO and CC are lists, so "any element matches" wins
                new Case(Field.TO, Operator.CONTAINS, "team@cogitor.dev", true, true),
                new Case(Field.TO, Operator.EQUALS, "me@cogitor.dev", true, true),
                new Case(Field.CC, Operator.CONTAINS, "boss@", true, true),
                new Case(Field.CC, Operator.EQUALS, "nobody@cogitor.dev", true, false),
                // SUBJECT
                new Case(Field.SUBJECT, Operator.CONTAINS, "invoice", false, true),
                new Case(Field.SUBJECT, Operator.STARTS_WITH, "Invoice 2026", true, true),
                new Case(Field.SUBJECT, Operator.ENDS_WITH, "ready", true, true),
                new Case(Field.SUBJECT, Operator.REGEX, "Invoice\\s+\\d{4}-\\d{2}", true, true),
                // LIST_ID and ANY_HEADER
                new Case(Field.LIST_ID, Operator.CONTAINS, "news.example.org", true, true),
                new Case(Field.ANY_HEADER, Operator.EQUALS, "X-Spam-Score: 5.5", false, true),
                new Case(Field.ANY_HEADER, Operator.CONTAINS, "X-Custom: second", false, true),
                new Case(Field.ANY_HEADER, Operator.EQUALS, "5.5", false, false),
                // numeric fields
                new Case(Field.SIZE, Operator.GT, "4000", true, true),
                new Case(Field.SIZE, Operator.LT, "4000", true, false),
                new Case(Field.SIZE, Operator.EQUALS, "4096", true, true),
                new Case(Field.ATTACHMENT_COUNT, Operator.EQUALS, "2", true, true),
                new Case(Field.ATTACHMENT_COUNT, Operator.GT, "1", true, true),
                new Case(Field.ATTACHMENT_COUNT, Operator.LT, "1", true, false),
                // attachments
                new Case(Field.ATTACHMENT_NAME, Operator.CONTAINS, "invoice", false, true),
                new Case(Field.ATTACHMENT_NAME, Operator.ENDS_WITH, ".xml", false, true),
                new Case(Field.ATTACHMENT_TYPE, Operator.EQUALS, "application/pdf", true, true),
                new Case(Field.ATTACHMENT_TYPE, Operator.EQUALS, "image/png", true, false),
                // body and flags
                new Case(Field.BODY_TEXT, Operator.CONTAINS, "please pay", false, true),
                new Case(Field.BODY_TEXT, Operator.REGEX, "\\d+\\s*EUR", true, true),
                new Case(Field.BODY_HTML, Operator.CONTAINS, "invoice is attached", false, true),
                new Case(Field.BODY_HTML, Operator.REGEX, "<p>.*attached</p>", true, true),
                // the markup holds only what it holds: the plain part is not searched from here
                new Case(Field.BODY_HTML, Operator.CONTAINS, "please pay", false, false),
                new Case(Field.HAS_HTML, Operator.EQUALS, "true", true, true),
                new Case(Field.HAS_HTML, Operator.EQUALS, "false", true, false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("matrix")
    void evaluatesFieldOperatorPairs(Case testCase) {
        RuleCondition condition = condition(testCase);

        assertThat(evaluator.matches(condition, context())).isEqualTo(testCase.expected());
    }

    @Test
    void toleratesAnInvalidRegex() {
        RuleCondition condition = condition(new Case(Field.SUBJECT, Operator.REGEX, "([unclosed", true, false));

        assertThat(evaluator.matches(condition, context())).isFalse();
    }

    @Test
    void ignoresNonNumericOperandsForNumericFields() {
        RuleCondition condition = condition(new Case(Field.SIZE, Operator.GT, "big", true, false));

        assertThat(evaluator.matches(condition, context())).isFalse();
    }

    @Test
    void ignoresGTAndLTForTextFields() {
        RuleCondition condition = condition(new Case(Field.SUBJECT, Operator.GT, "invoice", true, false));

        assertThat(evaluator.matches(condition, context())).isFalse();
    }

    @Test
    void matchesTheSecondValueOfARepeatedHeader() {
        RuleCondition condition = condition(new Case(Field.ANY_HEADER, Operator.EQUALS, "Received: from b", true, true));

        assertThat(evaluator.matches(condition, context())).isTrue();
    }

    @Test
    void fallsBackToTheHtmlBodyWhenThereIsNoPlainPart() {
        MailContext htmlOnly = new MailContext("Newsletter", "news@example.org", "News", "example.org",
                List.of("me@cogitor.dev"), List.of(), Map.of(), null, Instant.EPOCH, 100, List.of(),
                null, "<html><body><p>Weekly <b>digest</b></p></body></html>");
        RuleCondition condition = condition(new Case(Field.BODY_TEXT, Operator.CONTAINS, "weekly digest", false, true));

        assertThat(evaluator.matches(condition, htmlOnly)).isTrue();
    }

    /**
     * The reason {@code BODY_HTML} exists: a campaign mailer spells its apply button out in the markup and
     * writes something else into the plain alternative, so the phrase is unreachable for {@code BODY_TEXT}.
     */
    @Test
    void bodyHtmlFindsALabelThePlainTextDoesNotCarry() {
        MailContext digest = new MailContext("Вакансия", "jobalerts-noreply@linkedin.com", "LinkedIn",
                "linkedin.com", List.of("me@cogitor.dev"), List.of(), Map.of(), null, Instant.EPOCH, 100,
                List.of(), "Подайте заявку, загрузив свое резюме",
                "<a aria-label=\"Простая подача заявки\">apply</a>");

        assertThat(evaluator.matches(
                condition(new Case(Field.BODY_HTML, Operator.CONTAINS, "простая подача заявки", false, true)), digest))
                .isTrue();
        assertThat(evaluator.matches(
                condition(new Case(Field.BODY_TEXT, Operator.CONTAINS, "простая подача заявки", false, false)), digest))
                .isFalse();
    }

    @Test
    void allModeRequiresEveryCondition() {
        MailRule all = rule(MailRule.MatchMode.ALL,
                condition(new Case(Field.SUBJECT, Operator.CONTAINS, "invoice", false, true)),
                condition(new Case(Field.FROM_DOMAIN, Operator.EQUALS, "example.org", true, true)));

        assertThat(evaluator.matches(all, context())).isTrue();
    }

    @Test
    void allModeFailsOnTheFirstMismatch() {
        MailRule all = rule(MailRule.MatchMode.ALL,
                condition(new Case(Field.SUBJECT, Operator.CONTAINS, "invoice", false, true)),
                condition(new Case(Field.FROM_DOMAIN, Operator.EQUALS, "elsewhere.net", true, false)));

        assertThat(evaluator.matches(all, context())).isFalse();
    }

    @Test
    void anyModeNeedsASingleMatch() {
        MailRule any = rule(MailRule.MatchMode.ANY,
                condition(new Case(Field.SUBJECT, Operator.CONTAINS, "nothing", false, false)),
                condition(new Case(Field.CC, Operator.CONTAINS, "boss@", true, true)));

        assertThat(evaluator.matches(any, context())).isTrue();
    }

    @Test
    void anyModeWithoutMatchIsFalse() {
        MailRule any = rule(MailRule.MatchMode.ANY,
                condition(new Case(Field.SUBJECT, Operator.CONTAINS, "nothing", false, false)));

        assertThat(evaluator.matches(any, context())).isFalse();
    }

    @Test
    void emptyRuleNeverMatches() {
        MailRule empty = rule(MailRule.MatchMode.ANY);

        assertThat(evaluator.matches(empty, context())).isFalse();
    }

    @Test
    void negateInvertsAPositiveMatch() {
        RuleCondition condition = condition(
                new Case(Field.FROM_DOMAIN, Operator.EQUALS, "example.org", true, true), true);

        assertThat(evaluator.matches(condition, context())).isFalse();
    }

    @Test
    void negateTurnsAnAbsentFieldIntoAMatch() {
        // the "freelancer.com but not a newsletter" shape: nothing to match on is a match once inverted
        RuleCondition condition = condition(
                new Case(Field.ANY_HEADER, Operator.CONTAINS, "X-Envelope: secret", true, false), true);

        assertThat(evaluator.matches(condition, context())).isTrue();
    }

    @Test
    void negatedConditionParticipatesInAllMode() {
        MailRule all = rule(MailRule.MatchMode.ALL,
                condition(new Case(Field.FROM_DOMAIN, Operator.EQUALS, "example.org", true, true)),
                condition(new Case(Field.SUBJECT, Operator.CONTAINS, "newsletter", false, false), true),
                condition(new Case(Field.CC, Operator.CONTAINS, "boss@", true, true), true));

        assertThat(evaluator.matches(all, context())).isFalse();
    }

    /**
     * The one predicate that does not read the message: it reads the folder codes the caller says the message
     * was filed into. A caller that knows none - a rule, a detector - has nothing for it to match.
     */
    @Test
    void folderReadsTheCodesTheCallerHandsOver() {
        List<String> filed = List.of("linkedin-easy-apply", "unclassified");

        assertThat(evaluator.matches(folder(Operator.EQUALS, "linkedin-easy-apply", false), context(), filed))
                .isTrue();
        assertThat(evaluator.matches(folder(Operator.IN_LIST, "invoices, linkedin-others", false), context(), filed))
                .isFalse();
        assertThat(evaluator.matches(folder(Operator.IN_LIST, "invoices, unclassified", false), context(), filed))
                .isTrue();
        assertThat(evaluator.matches(folder(Operator.EQUALS, "freelance", false), context(), filed)).isFalse();
        assertThat(evaluator.matches(folder(Operator.EQUALS, "linkedin-easy-apply", false), context())).isFalse();
    }

    @Test
    void anInvertedFolderConditionMatchesAMessageFiledElsewhere() {
        RuleCondition notFreelance = new RuleCondition(null, 1L, Field.FOLDER, Operator.EQUALS, "freelance",
                false, true, 0);

        assertThat(evaluator.matches(notFreelance, context(), List.of("linkedin-easy-apply"))).isTrue();
        assertThat(evaluator.matches(folder(Operator.EQUALS, "freelance", false), context(),
                List.of("linkedin-easy-apply"))).isFalse();
    }

    private static RuleCondition folder(Operator operator, String value, boolean caseSensitive) {
        return new RuleCondition(null, 1L, Field.FOLDER, operator, value, caseSensitive, false, 0);
    }

    private static RuleCondition condition(Case testCase) {
        return condition(testCase, false);
    }

    private static RuleCondition condition(Case testCase, boolean negate) {
        return new RuleCondition(null, 1L, testCase.field(), testCase.operator(), testCase.value(),
                testCase.caseSensitive(), negate, 0);
    }

    private static MailRule rule(MailRule.MatchMode mode, RuleCondition... conditions) {
        return new MailRule(1L, "rule", true, 10, mode, 1L, false, null, List.of(conditions), null, null);
    }

    private static MailContext context() {
        return new MailContext(
                "Invoice 2026-11 ready",
                "billing@example.org",
                "Example Billing",
                "example.org",
                List.of("me@cogitor.dev", "team@cogitor.dev"),
                List.of("boss@cogitor.dev"),
                Map.of("list-id", List.of("<news.example.org>"),
                        "x-spam-score", List.of("5.5"),
                        "x-custom", List.of("first", "second"),
                        "received", List.of("from a", "from b")),
                Instant.parse("2026-11-01T10:00:00Z"),
                Instant.parse("2026-11-01T10:00:05Z"),
                4096,
                List.of(new AttachmentInfo("invoice.pdf", "application/pdf", 1024),
                        new AttachmentInfo("Invoice.XML", "application/xml", 16)),
                "Your invoice is attached. Please pay 100 EUR.",
                "<html><body><p>Your invoice is attached</p></body></html>");
    }

    /**
     * One row of the field × operator table.
     */
    record Case(Field field, Operator operator, String value, boolean caseSensitive, boolean expected) {
    }
}
