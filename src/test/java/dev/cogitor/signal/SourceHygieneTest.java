package dev.cogitor.signal;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Enforces the two layering rules this project is built on, so that they cannot rot in review:
 * <ul>
 *   <li>SQL lives in MyBatis XML mappers - never in a Java string, and never in a text block;</li>
 *   <li>every text Java hands to a user is a {@code messages.properties} key referenced by its code.</li>
 * </ul>
 *
 * <p>Wording that stays in Java on purpose: log messages and exception messages. They are read in the console,
 * externalising them would make the log unsearchable, and nothing of them reaches the browser. That boundary is
 * what {@link #wordingOutsideDiagnosticsIsForbidden()} checks: prose is accepted inside a logging call or an
 * exception construction and nowhere else.
 *
 * <p>The scan does not parse Java. It works on a masked copy of each file where comments and literal contents
 * are blanked out, which is enough to locate literals and statement boundaries without a parser, and guarantees a
 * word written in a comment is never reported. Thymeleaf templates are out of scope: they render their own
 * static labels and are not scanned here.
 */
class SourceHygieneTest {

    /** Message code prefixes; a literal that looks like one of these has to resolve to a real text. */
    private static final Pattern MESSAGE_CODE = Pattern.compile(
            "^(flash|field|error|rule|reason|detector|settings|audit|tool)(\\.[A-Za-z][A-Za-z0-9]*)+$");

    /** Two words in a row: a sentence rather than an identifier, a path, or a format token. */
    private static final Pattern PROSE = Pattern.compile("\\p{L}{3,}\\s+\\p{L}{3,}");

    /** The statements that are allowed to carry wording of their own. */
    private static final Pattern DIAGNOSTIC = Pattern.compile(
            "(\\b(log|LOG|logger)\\s*\\.\\s*(trace|debug|info|warn|error)\\s*\\()|(\\bthrow\\s+new\\b)"
                    + "|(new\\s+\\w*Exception\\s*\\()");

    /** SQL shapes that only occur inside a statement; the statements themselves belong to {@code mybatis/}. */
    private static final Pattern SQL = Pattern.compile(
            "(?i)\\b(select\\s+\\S.*\\s+from|insert\\s+into|update\\s+\\w+\\s+set|delete\\s+from"
                    + "|create\\s+table|drop\\s+table|alter\\s+table|truncate\\s+table|order\\s+by|group\\s+by"
                    + "|union\\s+select)\\b");

    /** Direct database access: MyBatis owns the {@code DataSource}, so nothing in here is expected. */
    private static final Pattern JDBC = Pattern.compile(
            "\\b(javax?\\.sql\\.|org\\.springframework\\.jdbc|JdbcClient|JdbcTemplate|NamedParameterJdbcTemplate"
                    + "|SimpleJdbcInsert|DriverManager)");

    /**
     * The MyBatis {@code TypeHandler} bridging {@code Instant} and ISO-8601 TEXT has to implement
     * {@code java.sql} callbacks; it is the single exception to {@link #JDBC}.
     */
    private static final Set<String> JDBC_EXCEPTIONS =
            Set.of("dev/cogitor/signal/config/InstantTextTypeHandler.java");

    private static final Path ROOT = projectRoot();
    private static final Path MAIN_SOURCES = ROOT.resolve("src/main/java");
    private static final Path MESSAGES = ROOT.resolve("src/main/resources/messages.properties");

    private static final List<JavaSource> SOURCES = load();

    @Test
    void javaSourcesContainNoTextBlocks() {
        List<String> offenders = new ArrayList<>();
        for (JavaSource source : SOURCES) {
            for (Literal literal : source.textBlocks()) {
                offenders.add(source.at(literal) + " :: text block, SQL belongs in a MyBatis mapper");
            }
        }
        assertThat(SOURCES).as("scanned sources under src/main/java").isNotEmpty();
        assertThat(offenders).isEmpty();
    }

    @Test
    void javaSourcesContainNoSql() {
        List<String> offenders = new ArrayList<>();
        for (JavaSource source : SOURCES) {
            for (Literal literal : source.literals()) {
                if (SQL.matcher(literal.text()).find()) {
                    offenders.add(source.at(literal) + " :: " + literal.text());
                }
            }
        }
        assertThat(offenders).isEmpty();
    }

    @Test
    void onlyTheTypeHandlerTouchesJdbc() {
        List<String> offenders = new ArrayList<>();
        for (JavaSource source : SOURCES) {
            if (JDBC_EXCEPTIONS.contains(source.relative())) {
                continue;
            }
            Matcher matcher = JDBC.matcher(source.masked());
            while (matcher.find()) {
                offenders.add(source.relative() + ":" + lineAt(source.masked(), matcher.start())
                        + " :: " + matcher.group());
            }
        }
        assertThat(offenders).isEmpty();
    }

    @Test
    void everyMessageCodeUsedInJavaIsDefined() throws IOException {
        Set<String> defined = definedKeys();
        List<String> offenders = new ArrayList<>();
        for (JavaSource source : SOURCES) {
            for (Literal literal : source.literals()) {
                if (MESSAGE_CODE.matcher(literal.text()).matches() && !defined.contains(literal.text())) {
                    offenders.add(source.at(literal) + " :: " + literal.text());
                }
            }
        }
        assertThat(defined).as("keys in messages.properties").isNotEmpty();
        assertThat(offenders).as("codes without a text in messages.properties").isEmpty();
    }

    @Test
    void everyDefinedMessageIsUsedInJava() throws IOException {
        Set<String> used = new TreeSet<>();
        for (JavaSource source : SOURCES) {
            for (Literal literal : source.literals()) {
                if (MESSAGE_CODE.matcher(literal.text()).matches()) {
                    used.add(literal.text());
                }
            }
        }
        Set<String> unused = new TreeSet<>(definedKeys());
        unused.removeAll(used);
        assertThat(unused).as("keys no Java class references any more").isEmpty();
    }

    @Test
    void wordingOutsideDiagnosticsIsForbidden() {
        List<String> offenders = new ArrayList<>();
        for (JavaSource source : SOURCES) {
            for (Literal literal : source.literals()) {
                if (!PROSE.matcher(literal.text()).find()) {
                    continue;
                }
                String statement = statementAt(source.masked(), literal.start());
                if (!DIAGNOSTIC.matcher(statement).find()) {
                    offenders.add(source.at(literal) + " :: " + literal.text());
                }
            }
        }
        assertThat(offenders).as("user facing wording that belongs in messages.properties").isEmpty();
    }

    private static Set<String> definedKeys() throws IOException {
        assertThat(MESSAGES).as("message bundle").exists();
        Properties messages = new Properties();
        try (Reader reader = new InputStreamReader(Files.newInputStream(MESSAGES), StandardCharsets.UTF_8)) {
            messages.load(reader);
        }
        Set<String> keys = new TreeSet<>();
        for (String name : messages.stringPropertyNames()) {
            assertThat(MESSAGE_CODE.matcher(name).matches())
                    .as("key %s follows the <area>.<name> code convention", name).isTrue();
            keys.add(name);
        }
        return keys;
    }

    private static List<JavaSource> load() {
        assertThat(MAIN_SOURCES).as("source root").isDirectory();
        try (Stream<Path> paths = Files.walk(MAIN_SOURCES)) {
            return paths.filter(path -> path.toString().endsWith(".java"))
                    .sorted()
                    .map(path -> {
                        try {
                            return JavaSource.parse(MAIN_SOURCES.relativize(path), Files.readString(path));
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    })
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Walks up from the working directory so the test also runs when Gradle is not started from the project
     * root.
     */
    private static Path projectRoot() {
        for (Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath(); dir != null; dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve("src/main/java"))) {
                return dir;
            }
        }
        return Path.of(System.getProperty("user.dir")).toAbsolutePath();
    }

    /**
     * Everything between the structural markers preceding the literal and its terminating semicolon: the unit a
     * diagnostic is recognised by. Comments and literal contents are blank, so a semicolon inside a string
     * cannot cut the statement short.
     */
    private static String statementAt(String masked, int offset) {
        int from = Math.max(masked.lastIndexOf(';', offset),
                Math.max(masked.lastIndexOf('{', offset), masked.lastIndexOf('}', offset)));
        int end = masked.indexOf(';', offset);
        return masked.substring(from + 1, end < 0 ? Math.min(masked.length(), offset + 400) : end);
    }

    private static int lineAt(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private record Literal(int start, String text, boolean textBlock) {
    }

    private record JavaSource(String relative, String masked, List<Literal> literals) {

        List<Literal> textBlocks() {
            return literals.stream().filter(Literal::textBlock).toList();
        }

        String at(Literal literal) {
            return relative + ":" + lineAt(masked, literal.start());
        }

        /**
         * Collects the literals of a file while blanking comments and literal contents out of a copy used for
         * structural searches. Positions are preserved one to one, so an offset in the masked text addresses
         * the same character in the original.
         */
        static JavaSource parse(Path relative, String src) {
            char[] masked = src.toCharArray();
            List<Literal> literals = new ArrayList<>();
            int length = src.length();
            int i = 0;
            while (i < length) {
                char c = src.charAt(i);
                if (src.startsWith("//", i)) {
                    int end = src.indexOf('\n', i);
                    i = blank(masked, i, end < 0 ? length : end);
                } else if (src.startsWith("/*", i)) {
                    int end = src.indexOf("*/", i + 2);
                    i = blank(masked, i, end < 0 ? length : end + 2);
                } else if (src.startsWith("\"\"\"", i)) {
                    int end = src.indexOf("\"\"\"", i + 3);
                    int stop = end < 0 ? length : end + 3;
                    literals.add(new Literal(i, src.substring(i + 3, end < 0 ? length : end), true));
                    i = blank(masked, i, stop);
                } else if (c == '"') {
                    i = string(masked, src, i, literals);
                } else if (c == '\'') {
                    i = charLiteral(masked, src, i);
                } else {
                    i++;
                }
            }
            return new JavaSource(relative.toString().replace('\\', '/'), String.valueOf(masked), literals);
        }

        /** Reads one string literal, records its value, and returns the index just after the closing quote. */
        private static int string(char[] masked, String src, int open, List<Literal> literals) {
            StringBuilder value = new StringBuilder();
            int i = open + 1;
            while (i < src.length() && src.charAt(i) != '"' && src.charAt(i) != '\n') {
                char c = src.charAt(i);
                if (c == '\\' && i + 1 < src.length()) {
                    masked[i] = 'x';
                    masked[i + 1] = 'x';
                    value.append(escaped(src.charAt(i + 1)));
                    i += 2;
                    continue;
                }
                masked[i] = 'x';
                value.append(c);
                i++;
            }
            if (i < src.length()) {
                masked[i] = '"';
            }
            literals.add(new Literal(open, value.toString(), false));
            return i + 1;
        }

        /** Reads one char literal: its contents are never wording, but they may hold a quote. */
        private static int charLiteral(char[] masked, String src, int open) {
            int i = open + 1;
            while (i < src.length() && src.charAt(i) != '\'' && src.charAt(i) != '\n') {
                if (src.charAt(i) == '\\' && i + 1 < src.length()) {
                    masked[i] = 'x';
                    masked[i + 1] = 'x';
                    i += 2;
                    continue;
                }
                masked[i] = 'x';
                i++;
            }
            if (i < src.length()) {
                masked[i] = '\'';
            }
            return i + 1;
        }

        private static int blank(char[] masked, int from, int to) {
            for (int i = from; i < to; i++) {
                if (masked[i] != '\n') {
                    masked[i] = ' ';
                }
            }
            return to;
        }

        private static char escaped(char c) {
            return switch (c) {
                case 'n', 'r', 't', 'f' -> ' ';
                default -> c;
            };
        }
    }
}
