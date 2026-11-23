package dev.cogitor.signal;

import dev.cogitor.signal.config.TemplateRuntimeHints;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The UI is what needs reachability declared for it, so the application that starts it is where the view layer
 * is described to the image builder.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@ImportRuntimeHints(TemplateRuntimeHints.class)
public class SignalBoxApplication {

    public static void main(String[] args) {
        SpringApplication.run(SignalBoxApplication.class, args);
    }

}
