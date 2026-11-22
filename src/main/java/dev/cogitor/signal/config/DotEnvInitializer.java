package dev.cogitor.signal.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Applies the {@code .env} file of the working directory to the environment of whatever starts the
 * application.
 *
 * <p>Gradle parses the same file for {@code bootRun} only, so an IDE run configuration, {@code java -jar} or a
 * container without an {@code env_file} saw none of it: the administrator password was regenerated on every
 * launch and the master key became ephemeral. Reading the file here makes one definition work everywhere.
 *
 * <p>The entries are added as the <em>last</em> property source, so a real environment variable and a command
 * line argument keep winning over the file. Values left empty are skipped on purpose: a placeholder in
 * {@code application.yml} falls back to its documented default only when the name is absent, so an empty
 * assignment would override that default.
 */
@Slf4j
public class DotEnvInitializer implements EnvironmentPostProcessor, Ordered {

    static final String FILE_NAME = ".env";
    static final String SOURCE_NAME = "dotenv";

    private static final String USER_DIR = "user.dir";
    private static final char SEPARATOR = '=';
    private static final char COMMENT = '#';

    private final Path file;

    public DotEnvInitializer() {
        this(Path.of(System.getProperty(USER_DIR)).resolve(FILE_NAME));
    }

    /**
     * Test seam: an explicit file keeps the parsing and the precedence provable without touching the project
     * directory.
     */
    DotEnvInitializer(Path file) {
        this.file = file;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> values = read(file);
        if (values.isEmpty()) {
            return;
        }
        environment.getPropertySources().addLast(new MapPropertySource(SOURCE_NAME, values));
        log.info("Applied {} entries of {}", values.size(), FILE_NAME);
    }

    /**
     * The assignments of one {@code .env} file; an unreadable or missing file yields no entries because the
     * documented defaults of {@code application.yml} are then simply in charge.
     */
    static Map<String, Object> read(Path path) {
        Map<String, Object> values = new LinkedHashMap<>();
        if (!Files.isReadable(path)) {
            return values;
        }
        try {
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                assign(values, line);
            }
        } catch (IOException e) {
            log.warn("Ignoring {} because it could not be read: {}", path, e.toString());
            return Map.of();
        }
        return values;
    }

    private static void assign(Map<String, Object> values, String rawLine) {
        String line = rawLine.trim();
        // an editor that saves UTF-8 with a signature leaves it on the very first name
        if (line.startsWith("\uFEFF")) {
            line = line.substring(1).trim();
        }
        if (line.isEmpty() || line.charAt(0) == COMMENT) {
            return;
        }
        int separator = line.indexOf(SEPARATOR);
        if (separator <= 0) {
            return;
        }
        String key = line.substring(0, separator).trim();
        String value = unquote(line.substring(separator + 1).trim());
        if (!key.isEmpty() && !value.isEmpty()) {
            values.put(key, value);
        }
    }

    /**
     * Surrounding quotes are optional and carry no meaning beyond protecting spaces.
     */
    private static String unquote(String value) {
        if (value.length() < 2) {
            return value;
        }
        char edge = value.charAt(0);
        if ((edge == '"' || edge == '\'') && value.charAt(value.length() - 1) == edge) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    @Override
    public int getOrder() {
        // after the config data (so profiles are known) and before the database directory is derived
        return Ordered.LOWEST_PRECEDENCE - 1;
    }
}
