package dev.cogitor.signal;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Path;

/**
 * The application context starts against a throwaway database and storage root.
 */
@SpringBootTest
class SignalBoxApplicationTests {

    private static final Path WORK = TestEnvironment.workDir("context");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TestEnvironment.configure(registry, WORK);
    }

    @Test
    void contextLoads() {
    }
}
