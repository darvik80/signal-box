package dev.cogitor.signal.domain;

/**
 * One column of a report: a name a reader sees, and the pattern that produces its value.
 *
 * <p>A column is a question asked of a message rather than a field of the domain, which is why the definition is
 * three parts - where to look ({@link Source}), what to look for (a regular expression with a capture group), and
 * what to do when several answers appear ({@link Pick}). {@link #fieldKey()} is the stable identity of the column:
 * the extracted values are stored under it, so renaming {@link #label()} never orphans the rows already written.
 */
public record ReportField(
        Long id,
        long reportId,
        String fieldKey,
        String label,
        Source source,
        String headerName,
        String pattern,
        int groupNo,
        Pick pick,
        String separator,
        boolean required,
        int position) {

    /**
     * The part of a message a pattern is applied to.
     *
     * <p>{@link #LINK} exists because a newsletter rarely writes its address as text: the target of a tracker URL
     * is what the sender meant, and only {@link MailContext#linkUrls()} unfolds it.
     */
    public enum Source {
        SUBJECT("field.report.source.subject"),
        BODY("field.report.source.body"),
        HTML("field.report.source.html"),
        LINK("field.report.source.link"),
        HEADER("field.report.source.header"),
        FROM("field.report.source.from"),
        LIST_ID("field.report.source.listId");

        private final String labelCode;

        Source(String labelCode) {
            this.labelCode = labelCode;
        }

        public String labelCode() {
            return labelCode;
        }

        /** Whether the source needs a name in addition to a pattern. */
        public boolean needsHeaderName() {
            return this == HEADER;
        }
    }

    /** What to do with more than one hit of the same pattern. */
    public enum Pick {FIRST, LAST, ALL}

    /**
     * Technical one-line rendering of the column, in the shape an operator reads it back while editing a
     * template: {@code position <- SUBJECT group 1 FIRST}. Enum names are used so the text stays stable while
     * the wording of the UI changes.
     */
    public String describe() {
        StringBuilder line = new StringBuilder(fieldKey).append(" <- ").append(source);
        if (source.needsHeaderName()) {
            line.append('(').append(headerName).append(')');
        }
        return line.append(" group ").append(groupNo).append(' ').append(pick).toString();
    }
}
