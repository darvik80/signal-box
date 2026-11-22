package dev.cogitor.signal.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The contract the runtime configuration depends on: the file reaches the environment whatever started the
 * JVM, a real variable still beats it, and an assignment left empty keeps the documented default in charge.
 */
class DotEnvInitializerTest {

    @TempDir
    Path work;

    @Test
    void parsesTheConventionsOfAnEnvFile() throws IOException {
        Map<String, Object> values = DotEnvInitializer.read(sample());

        // the signature of a Windows editor must not eat the first name
        assertThat(values).containsEntry("SIGNALBOX_STORAGE", "./mail-store");
        assertThat(values).containsEntry("SIGNALBOX_ADMIN_USER", "from-the-file");
        assertThat(values).containsEntry("UNQUOTED", "two words");
        // trim happens before the quotes are removed, so the quoted text keeps its own spacing
        assertThat(values).containsEntry("DOUBLE", " quoted ");
        assertThat(values).containsEntry("SINGLE", "kept='verbatim'");
        // blank lines, comments, a line without '=' and an empty value contribute nothing
        assertThat(values).doesNotContainKey("SIGNALBOX_MASTER_KEY")
                .doesNotContainKey("NOT_AN_ASSIGNMENT")
                .doesNotContainKey("");
        assertThat(values).hasSize(5);
    }

    @Test
    void contributesTheFileWithoutOutrankingTheEnvironment() throws IOException {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("SIGNALBOX_ADMIN_USER", "from-the-os");

        new DotEnvInitializer(sample()).postProcessEnvironment(environment, null);

        assertThat(environment.getPropertySources().contains(DotEnvInitializer.SOURCE_NAME)).isTrue();
        assertThat(environment.getProperty("SIGNALBOX_ADMIN_USER")).isEqualTo("from-the-os");
        assertThat(environment.getProperty("SIGNALBOX_STORAGE")).isEqualTo("./mail-store");
        // the skipped empty assignment leaves the placeholder default in charge
        assertThat(environment.getProperty("SIGNALBOX_MASTER_KEY")).isNull();
    }

    @Test
    void anAbsentFileContributesNothing() {
        MockEnvironment environment = new MockEnvironment();

        new DotEnvInitializer(work.resolve("no-such-file")).postProcessEnvironment(environment, null);

        assertThat(environment.getPropertySources().contains(DotEnvInitializer.SOURCE_NAME)).isFalse();
    }

    @Test
    void runsBeforeTheDatabaseDirectoryIsDerived() {
        assertThat(new DotEnvInitializer(work.resolve(".env")).getOrder())
                .isLessThan(new DatabaseDirectoryInitializer().getOrder());
    }

    /**
     * A file whose first line carries a UTF-8 signature, as saved by Windows tools.
     */
    private Path sample() throws IOException {
        return Files.writeString(work.resolve(DotEnvInitializer.FILE_NAME), """
                \uFEFFSIGNALBOX_STORAGE=./mail-store
                # a comment line

                SIGNALBOX_ADMIN_USER=from-the-file
                SIGNALBOX_MASTER_KEY=
                NOT_AN_ASSIGNMENT
                =value-without-a-name
                UNQUOTED=  two words
                DOUBLE=" quoted "
                SINGLE=kept='verbatim'
                """);
    }
}
