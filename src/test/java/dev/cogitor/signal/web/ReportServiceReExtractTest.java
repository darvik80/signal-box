package dev.cogitor.signal.web;

import dev.cogitor.signal.detect.MailContextFactory;
import dev.cogitor.signal.detect.ReportCache;
import dev.cogitor.signal.detect.ReportExtractor;
import dev.cogitor.signal.detect.RuleConditionEvaluator;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.ReportDefinition;
import dev.cogitor.signal.domain.ReportField;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.domain.RuleCondition.Field;
import dev.cogitor.signal.domain.RuleCondition.Operator;
import dev.cogitor.signal.domain.VirtualFolder;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.EmlStore;
import dev.cogitor.signal.repository.FolderRepository;
import dev.cogitor.signal.repository.MessageFilter;
import dev.cogitor.signal.repository.MessageFolderRepository;
import dev.cogitor.signal.repository.MessageReportRepository;
import dev.cogitor.signal.repository.MessageRepository;
import dev.cogitor.signal.repository.ReportRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Re-extracting a template over the messages it can answer: a folder predicate has to walk the members of that
 * folder, because reading the archive again is exactly what scoping a report to a rule's output avoids.
 */
class ReportServiceReExtractTest {

    private static final long REPORT_ID = 6L;
    private static final long FREELANCE = 6L;

    private final ReportRepository reports = mock(ReportRepository.class);
    private final MessageReportRepository answers = mock(MessageReportRepository.class);
    private final MessageFolderRepository messageFolders = mock(MessageFolderRepository.class);
    private final FolderRepository folderRepository = mock(FolderRepository.class);
    private final MessageRepository messages = mock(MessageRepository.class);
    private final MessageQueryService query = mock(MessageQueryService.class);

    private final ReportService service = new ReportService(reports, answers, messageFolders, folderRepository,
            mock(ReportCache.class), mock(ReportExtractor.class), mock(RuleConditionEvaluator.class), messages,
            query, mock(EmlStore.class), mock(MailContextFactory.class), mock(UiText.class));

    @Test
    void aTemplateScopedToAFolderReplaysOnlyItsMembers() {
        given(reportScopedTo("freelance"));
        when(folderRepository.findByCode("freelance"))
                .thenReturn(Optional.of(new VirtualFolder(FREELANCE, "freelance", "Freelance", null, false, 110,
                        Instant.EPOCH)));
        when(messages.findIdsMatching(any(), anyInt())).thenReturn(List.of(49L, 50L));
        when(messages.count(any())).thenReturn(2L);

        service.reExtract(REPORT_ID, 100);

        ArgumentCaptor<MessageFilter> scope = ArgumentCaptor.forClass(MessageFilter.class);
        verify(messages).findIdsMatching(scope.capture(), anyInt());
        assertThat(scope.getValue().folderId()).isEqualTo(FREELANCE);
        assertThat(scope.getValue().sender()).isNull();
        verify(query).reprocess(argThat((Collection<Long> ids) -> ids.size() == 2
                && ids.containsAll(List.of(49L, 50L))));
    }

    /**
     * A folder the operator renamed away cannot scope anything. Guessing would re-extract nothing at all, while
     * dropping the needle leaves a wide snapshot that the batch job still judges message by message.
     */
    @Test
    void anUnknownFolderCodeWidensTheSnapshotInsteadOfEmptyingIt() {
        given(reportScopedTo("gone-away"));
        when(folderRepository.findByCode("gone-away")).thenReturn(Optional.empty());
        when(messages.findIdsMatching(any(), anyInt())).thenReturn(List.of());
        when(messages.count(any())).thenReturn(0L);

        service.reExtract(REPORT_ID, 100);

        ArgumentCaptor<MessageFilter> scope = ArgumentCaptor.forClass(MessageFilter.class);
        verify(messages).findIdsMatching(scope.capture(), anyInt());
        assertThat(scope.getValue().folderId()).isNull();
    }

    /**
     * An AND of predicates has to tighten one branch instead of producing two: what a template scoped to both a
     * folder and a sender walks is the members of that folder, not everything either of them names.
     */
    @Test
    void conjunctionTightensOneBranch() {
        given(ReportDefinition.builder().id(REPORT_ID).code("freelance-dev-projects")
                .name("Freelance dev projects").enabled(true).matchMode(MailRule.MatchMode.ALL)
                .conditions(List.of(
                        new RuleCondition(null, REPORT_ID, Field.FOLDER, Operator.EQUALS, "freelance", false, false, 0),
                        new RuleCondition(null, REPORT_ID, Field.FROM, Operator.CONTAINS, "jobmail@", false, false, 1)))
                .fields(List.of()).createdAt(Instant.EPOCH).updatedAt(Instant.EPOCH).build());
        when(folderRepository.findByCode("freelance"))
                .thenReturn(Optional.of(new VirtualFolder(FREELANCE, "freelance", "Freelance", null, false, 110,
                        Instant.EPOCH)));
        when(messages.findIdsMatching(any(), anyInt())).thenReturn(List.of(49L));
        when(messages.count(any())).thenReturn(1L);

        service.reExtract(REPORT_ID, 100);

        ArgumentCaptor<MessageFilter> scope = ArgumentCaptor.forClass(MessageFilter.class);
        verify(messages).findIdsMatching(scope.capture(), anyInt());
        assertThat(scope.getValue().folderId()).isEqualTo(FREELANCE);
        assertThat(scope.getValue().sender()).isEqualTo("jobmail@");
    }

    private void given(ReportDefinition report) {
        when(reports.findById(anyLong())).thenReturn(Optional.of(report));
        when(answers.selectMessageIds(anyLong(), anyInt())).thenReturn(List.of());
        when(query.reprocess(any())).thenReturn(null);
    }

    private static ReportDefinition reportScopedTo(String folderCode) {
        return ReportDefinition.builder()
                .id(REPORT_ID)
                .code("freelance-dev-projects")
                .name("Freelance dev projects")
                .enabled(true)
                .matchMode(MailRule.MatchMode.ALL)
                .rowPattern("(?ism)Budget: \\$2\\d{2}")
                .conditions(List.of(new RuleCondition(null, REPORT_ID, Field.FOLDER, Operator.EQUALS, folderCode,
                        false, false, 0)))
                .fields(List.of(mock(ReportField.class)))
                .createdAt(Instant.EPOCH)
                .updatedAt(Instant.EPOCH)
                .build();
    }
}
