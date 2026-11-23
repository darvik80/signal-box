package dev.cogitor.signal.web;

import dev.cogitor.signal.detect.MailContext;
import dev.cogitor.signal.detect.MailContextFactory;
import dev.cogitor.signal.detect.RuleCache;
import dev.cogitor.signal.detect.RuleConditionEvaluator;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.domain.MailRule;
import dev.cogitor.signal.domain.RuleCondition;
import dev.cogitor.signal.domain.RuleRevision;
import dev.cogitor.signal.i18n.MessageRef;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.EmlStore;
import dev.cogitor.signal.repository.FolderRepository;
import dev.cogitor.signal.repository.MessageRepository;
import dev.cogitor.signal.repository.RuleRepository;
import dev.cogitor.signal.repository.RuleRevisionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Rule CRUD plus the "test this rule against a message" feature of the rules page.
 * Every write invalidates the {@link RuleCache} so the next batch chunk sees the change, and leaves a
 * {@link RuleRevision} behind so past folder assignments stay explainable.
 */
@Service
@RequiredArgsConstructor
public class RuleService {

    private final RuleRepository rules;
    private final RuleRevisionRepository revisions;
    private final FolderRepository folders;
    private final RuleCache cache;
    private final RuleConditionEvaluator evaluator;
    private final MessageRepository messages;
    private final EmlStore emlStore;
    private final MailContextFactory contextFactory;
    private final UiText text;

    public List<MailRule> findAll() {
        return rules.findAll();
    }

    /**
     * Recent edits of one rule, newest first; empty for a rule created before the history existed.
     */
    public List<RuleRevision> history(long ruleId) {
        return revisions.findByRuleId(ruleId, RuleRevisionRepository.HISTORY_SIZE);
    }

    public MailRule require(long id) {
        return rules.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.rule.notFound", id)));
    }

    public RuleForm formFor(long id) {
        return RuleForm.of(require(id));
    }

    public Map<String, MessageRef> validate(RuleForm form) {
        Map<String, MessageRef> errors = new LinkedHashMap<>();
        if (form.getName() == null || form.getName().isBlank()) {
            errors.put("name", MessageRef.of("field.rule.nameRequired"));
        }
        if (form.getPriority() != null && form.getPriority() < 0) {
            errors.put("priority", MessageRef.of("field.rule.priorityNegative"));
        }
        if (form.getTargetFolderId() == null) {
            errors.put("targetFolderId", MessageRef.of("field.rule.folderRequired"));
        } else if (folders.findById(form.getTargetFolderId()).isEmpty()) {
            errors.put("targetFolderId", MessageRef.of("field.rule.folderMissing"));
        }
        errors.putAll(validateConditions(form));
        return errors;
    }

    public long create(RuleForm form) {
        Instant now = Instant.now();
        MailRule rule = new MailRule(null, form.getName().trim(), form.isEnabled(), priority(form),
                form.getMatchMode(), form.getTargetFolderId(), form.isStopOnMatch(), form.getReviewStatus(),
                toConditions(form), now, now);
        long id = rules.insert(rule);
        revisions.record(rule.toBuilder().id(id).build(), RuleRevision.Action.CREATED);
        cache.invalidate();
        return id;
    }

    public void update(long id, RuleForm form) {
        MailRule existing = require(id);
        MailRule updated = new MailRule(existing.id(), form.getName().trim(), form.isEnabled(), priority(form),
                form.getMatchMode(), form.getTargetFolderId(), form.isStopOnMatch(), form.getReviewStatus(),
                toConditions(form), existing.createdAt(), existing.updatedAt());
        rules.update(updated);
        revisions.record(updated, RuleRevision.Action.UPDATED);
        cache.invalidate();
    }

    public void delete(long id) {
        MailRule existing = require(id);
        rules.delete(id);
        revisions.record(existing, RuleRevision.Action.DELETED);
        cache.invalidate();
    }

    public boolean toggle(long id) {
        MailRule existing = require(id);
        MailRule toggled = existing.toBuilder()
                .enabled(!existing.enabled())
                .build();
        rules.update(toggled);
        revisions.record(toggled, toggled.enabled() ? RuleRevision.Action.ENABLED : RuleRevision.Action.DISABLED);
        cache.invalidate();
        return toggled.enabled();
    }

    /**
     * Replays the rule against the stored EML of a message and reports each predicate.
     */
    public RuleTestResult test(long ruleId, long messageId) {
        MailRule rule = require(ruleId);
        MailMessage message = messages.findById(messageId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        text.of("error.message.notFound", messageId)));
        if (!emlStore.exists(message.emlPath())) {
            return new RuleTestResult(false, text.of("error.eml.missingForMessage"), List.of());
        }
        MailContext context;
        try {
            context = contextFactory.create(emlStore.read(message.emlPath()), message.receivedAt());
        } catch (RuntimeException e) {
            return new RuleTestResult(false, text.of("error.rule.parseFailed", e.getMessage()), List.of());
        }
        List<ConditionResult> results = new ArrayList<>();
        for (RuleCondition condition : rule.conditions()) {
            results.add(new ConditionResult(condition.field().name(), condition.operator().name(),
                    condition.value(), condition.negate(), evaluator.matches(condition, context)));
        }
        boolean matched = evaluator.matches(rule, context);
        String summary = text.of(matched ? "rule.test.matched" : "rule.test.notMatched", messageId);
        return new RuleTestResult(matched, summary, List.copyOf(results));
    }

    private Map<String, MessageRef> validateConditions(RuleForm form) {
        Map<String, MessageRef> errors = new LinkedHashMap<>();
        List<RuleForm.ConditionRow> rows = form.getConditions() == null ? List.of() : form.getConditions();
        int filled = 0;
        for (int i = 0; i < rows.size(); i++) {
            RuleForm.ConditionRow row = rows.get(i);
            if (row == null) {
                continue;
            }
            boolean emptyRow = blank(row.getField()) && blank(row.getOperator()) && blank(row.getValue());
            if (emptyRow) {
                continue;
            }
            filled++;
            int position = i + 1;
            RuleCondition.Field field;
            RuleCondition.Operator operator;
            try {
                field = RuleCondition.Field.valueOf(row.getField());
                operator = RuleCondition.Operator.valueOf(row.getOperator());
            } catch (IllegalArgumentException | NullPointerException e) {
                errors.put("conditions", MessageRef.of("field.rule.conditionUnknown", position));
                continue;
            }
            if (field == RuleCondition.Field.FOLDER) {
                // a rule is what files the message, so it cannot ask which folder it was filed into
                errors.put("conditions", MessageRef.of("field.rule.conditionFolder", position));
                continue;
            }
            String value = row.getValue() == null ? "" : row.getValue().trim();
            if (field != RuleCondition.Field.HAS_HTML && value.isEmpty()) {
                errors.put("conditions", MessageRef.of("field.rule.conditionValue", position));
                continue;
            }
            if ((field == RuleCondition.Field.SIZE || field == RuleCondition.Field.ATTACHMENT_COUNT)
                    && !isNumeric(value)) {
                errors.put("conditions", MessageRef.of("field.rule.conditionNumeric", position, value));
                continue;
            }
            if (operator == RuleCondition.Operator.REGEX && !validRegex(value)) {
                errors.put("conditions", MessageRef.of("field.rule.conditionRegex", position));
                continue;
            }
            if (field == RuleCondition.Field.ANY_HEADER && value.indexOf(':') < 0) {
                errors.put("conditions", MessageRef.of("field.rule.conditionHeader", position));
            }
        }
        if (filled == 0) {
            errors.put("conditions", MessageRef.of("field.rule.conditionsMissing"));
        }
        return errors;
    }

    private static List<RuleCondition> toConditions(RuleForm form) {
        List<RuleCondition> conditions = new ArrayList<>();
        List<RuleForm.ConditionRow> rows = form.getConditions() == null ? List.of() : form.getConditions();
        int position = 0;
        for (RuleForm.ConditionRow row : rows) {
            if (row == null || (blank(row.getField()) && blank(row.getOperator()) && blank(row.getValue()))) {
                continue;
            }
            conditions.add(new RuleCondition(
                    null,
                    0L,
                    RuleCondition.Field.valueOf(row.getField()),
                    RuleCondition.Operator.valueOf(row.getOperator()),
                    row.getValue() == null ? "" : row.getValue().trim(),
                    row.isCaseSensitive(),
                    row.isNegate(),
                    position++));
        }
        return conditions;
    }

    private static int priority(RuleForm form) {
        return form.getPriority() == null ? 100 : form.getPriority();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean isNumeric(String value) {
        try {
            Long.parseLong(value);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean validRegex(String value) {
        try {
            Pattern.compile(value);
            return true;
        } catch (PatternSyntaxException e) {
            return false;
        }
    }

    public record ConditionResult(String field, String operator, String value, boolean negate, boolean matched) {
    }

    public record RuleTestResult(boolean matched, String summary, List<ConditionResult> conditions) {
    }
}
