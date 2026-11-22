package dev.cogitor.signal.config;

import org.mybatis.spring.annotation.MapperScan;
import org.mybatis.spring.boot.autoconfigure.ConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Instant;

/**
 * Wiring of the MyBatis data access layer: the repository interfaces in {@code dev.cogitor.signal.repository}
 * are registered as mappers and their statements live in {@code src/main/resources/mybatis}, so no SQL text
 * ever appears in Java. Naming and automapping rules are declared in {@code application.yml}.
 */
@Configuration
@MapperScan("dev.cogitor.signal.repository")
public class MybatisConfig {

    /**
     * Overrides the built-in {@code Instant} handler, which expects a JDBC TIMESTAMP column.
     */
    @Bean
    ConfigurationCustomizer instantStoredAsIsoText() {
        return configuration -> configuration.getTypeHandlerRegistry()
                .register(Instant.class, new InstantTextTypeHandler());
    }
}
