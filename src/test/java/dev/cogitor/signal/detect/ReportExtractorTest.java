package dev.cogitor.signal.detect;

import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.domain.ReportField.Pick;
import dev.cogitor.signal.domain.ReportField.Source;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.domain.RuleCondition.Field;
import dev.cogitor.signal.domain.RuleCondition.Operator;
import dev.cogitor.signal.repository.MessageReportRepository.Extraction;
import dev.cogitor.signal.repository.MessageReportRepository.Value;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The report extractor: which messages a template answers, what a column finds in one, and what a column that
 * stopped working reports back.
 */
class ReportExtractorTest {

    private static final long REPORT_ID = 5L;

    private final ReportCache cache = mock(ReportCache.class);
    private final ReportExtractor extractor = new ReportExtractor(cache, new RuleConditionEvaluator());

    @Test
    void answersTheColumnsOfAMatchingMessage() {
        when(cache.enabled()).thenReturn(List.of(linkedInReport(
                column("position", Source.SUBJECT, "New job: (.+) at", 1, Pick.FIRST, true, 0),
                column("company", Source.SUBJECT, "at (.+) in ", 1, Pick.FIRST, true, 1),
                column("apply_link", Source.LINK, "jobs/view/(\\d+)", 1, Pick.FIRST, true, 2))));

        Extraction answer = answered(linkedIn());

        assertThat(answer.complete()).isTrue();
        assertThat(answer.values()).extracting(Value::value)
                .containsExactly("Senior Engineer", "Acme GmbH", "1234567890");
        assertThat(answer.values()).allSatisfy(value -> assertThat(value.matched()).isTrue());
    }

    @Test
    void unfoldsTheTargetOfATrackerLink() {
        when(cache.enabled()).thenReturn(List.of(linkedInReport(
                column("apply_link", Source.LINK,
                        "(?i)(https?://\\S*linkedin\\.com/jobs/view/\\d+)", 1, Pick.FIRST, false, 0))));

        Extraction answer = answered(linkedIn());

        // the href of the mail is a campaign counter; the posting is the address encoded inside it
        assertThat(answer.values().getFirst().value())
                .isEqualTo("https://www.linkedin.com/jobs/view/1234567890");
    }

    @Test
    void skipsAMessageTheConditionsReject() {
        when(cache.enabled()).thenReturn(List.of(linkedInReport(
                column("position", Source.SUBJECT, "New job: (.+)", 1, Pick.FIRST, true, 0))));

        MailContext other = message("Invoice 4711", "billing@billing.example", null, null);

        assertThat(extractor.extract(1L, 2L, other)).isEmpty();
    }

    @Test
    void brokenPatternMatchesNothingInsteadOfFailingTheMessage() {
        when(cache.enabled()).thenReturn(List.of(linkedInReport(
                column("position", Source.SUBJECT, "([unclosed", 1, Pick.FIRST, true, 0))));

        Extraction answer = answered(linkedIn());

        assertThat(answer.values()).singleElement().satisfies(value -> {
            assertThat(value.matched()).isFalse();
            assertThat(value.value()).isNull();
        });
        assertThat(answer.complete()).isFalse();
    }

    @Test
    void aMissingRequiredColumnMarksTheRowIncomplete() {
        when(cache.enabled()).thenReturn(List.of(linkedInReport(
                column("position", Source.SUBJECT, "New job: (.+) at", 1, Pick.FIRST, true, 0),
                column("salary", Source.BODY, "(\\d+\\s*EUR)", 1, Pick.FIRST, true, 1))));

        Extraction answer = answered(linkedIn());

        assertThat(answer.values()).filteredOn(value -> value.fieldKey().equals("position"))
                .singleElement().satisfies(value -> assertThat(value.matched()).isTrue());
        assertThat(answer.values()).filteredOn(value -> value.fieldKey().equals("salary"))
                .singleElement().satisfies(value -> assertThat(value.matched()).isFalse());
        assertThat(answer.complete()).isFalse();
    }

    @Test
    void optionalColumnsDoNotMakeARowIncomplete() {
        when(cache.enabled()).thenReturn(List.of(linkedInReport(
                column("salary", Source.BODY, "(\\d+\\s*EUR)", 1, Pick.FIRST, false, 0))));

        assertThat(extractor.extract(1L, 2L, linkedIn()).getFirst().complete()).isTrue();
    }

    @Test
    void joinsEveryHitWhenTheColumnKeepsThemAll() {
        when(cache.enabled()).thenReturn(List.of(linkedInReport(
                column("tags", Source.BODY, "(#[A-Za-z]+)", 1, Pick.ALL, false, 0))));
        MailContext withTags = message("New job: X at Y in Z", "career@example.org", null,
                "#Engineer and #Remote and #Senior");

        Extraction answer = answered(withTags);

        assertThat(answer.values().getFirst().value()).isEqualTo("#Engineer, #Remote, #Senior");
    }

    @Test
    void picksTheLastHitOfAColumn() {
        when(cache.enabled()).thenReturn(List.of(linkedInReport(
                column("tag", Source.BODY, "(#[A-Za-z]+)", 1, Pick.LAST, false, 0))));
        MailContext withTags = message("New job: X at Y in Z", "career@example.org", null,
                "#Engineer and #Remote");

        assertThat(answered(withTags).values().getFirst().value()).isEqualTo("#Remote");
    }

    @Test
    void readsAHeaderColumnAndASenderColumn() {
        when(cache.enabled()).thenReturn(List.of(linkedInReport(
                column("list", Source.HEADER, "jobs-(\\d+)", 1, Pick.FIRST, false, 0),
                column("who", Source.FROM, "(.+)@(.+)", 2, Pick.FIRST, false, 1))));
        MailContext withListId = message("New job: X at Y in Z", "career@example.org",
                "<https://lists.linkedin.com> jobs-99", null);

        Extraction answer = answered(withListId);

        assertThat(answer.values()).extracting(Value::value).containsExactly("99", "example.org");
    }

    @Test
    void aGroupThePatternDoesNotHaveIsNoAnswer() {
        when(cache.enabled()).thenReturn(List.of(linkedInReport(
                column("position", Source.SUBJECT, "New job: (.+)", 4, Pick.FIRST, false, 0))));

        assertThat(answered(linkedIn()).values().getFirst().matched()).isFalse();
    }

    @Test
    void answersOneTemplateWithoutCheckingItsPredicatesForTheEditor() {
        ReportDefinition report = linkedInReport(
                column("position", Source.SUBJECT, "New job: (.+) at", 1, Pick.FIRST, true, 0));

        Extraction answer = extractor.answer(1L, 2L, report, message("Invoice", "billing@example.org", null, null));

        assertThat(answer.reportId()).isEqualTo(REPORT_ID);
        assertThat(answer.values()).singleElement().satisfies(value -> assertThat(value.matched()).isFalse());
    }

    /** One report is enabled in these fixtures, so one message answers exactly one of them. */
    private Extraction answered(MailContext context) {
        return extractor.extract(1L, 2L, context).getFirst();
    }

    private static ReportDefinition linkedInReport(ReportField... fields) {
        return ReportDefinition.builder()
                .id(REPORT_ID)
                .code("linkedin-easy-apply")
                .name("LinkedIn easy apply")
                .enabled(true)
                .priority(100)
                .matchMode(MailRule.MatchMode.ALL)
                .linkField("apply_link")
                .conditions(List.of(new RuleCondition(null, REPORT_ID, Field.FROM_DOMAIN, Operator.EQUALS,
                        "example.org", true, false, 0)))
                .fields(List.of(fields))
                .createdAt(Instant.EPOCH)
                .updatedAt(Instant.EPOCH)
                .build();
    }

    private static ReportField column(String key, Source source, String pattern, int group, Pick pick,
                                      boolean required, int position) {
        return new ReportField(null, REPORT_ID, key, key, source, "List-Id", pattern, group, pick, ", ",
                required, position);
    }

    /**
     * The shape a LinkedIn mailing really has: the apply button is a counter link whose {@code url} parameter
     * carries the posting, and the entity in the attribute is left encoded by the sender.
     */
    private static MailContext linkedIn() {
        String html = """
                <html><body>
                  <p>New job: Senior Engineer at Acme GmbH in Berlin</p>
                  <a href="https://www.linkedin.com/email/redirect?trk=email&amp;\
                url=https%3A%2F%2Fwww.linkedin.com%2Fjobs%2Fview%2F1234567890">Apply</a>
                </body></html>""";
        return new MailContext("New job: Senior Engineer at Acme GmbH in Berlin", "career@example.org",
                "LinkedIn", "example.org", List.of("me@cogitor.dev"), List.of(), Map.of(), null,
                Instant.EPOCH, 1000, List.of(), null, html);
    }

    private static MailContext message(String subject, String from, String listId, String plainText) {
        Map<String, List<String>> headers = listId == null
                ? Map.of()
                : Map.of("list-id", List.of(listId));
        return new MailContext(subject, from, "Sender", from.substring(from.indexOf('@') + 1),
                List.of("me@cogitor.dev"), List.of(), headers, null, Instant.EPOCH, 500, List.of(),
                plainText, null);
    }
}
