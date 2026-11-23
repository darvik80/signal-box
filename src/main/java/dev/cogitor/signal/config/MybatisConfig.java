package dev.cogitor.signal.config;

import org.mybatis.spring.annotation.MapperScan;
import org.mybatis.spring.boot.autoconfigure.ConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;

import java.time.Instant;

/**
 * Wiring of the MyBatis data access layer: the repository interfaces in {@code dev.cogitor.signal.repository}
 * are registered as mappers and each of them is answered by the XML statement file beside it, so no SQL text
 * ever appears in Java. Naming and automapping rules are declared in {@code application.yml}.
 *
 * <p>The factory is named rather than left to be found: a scanned mapper gets its session factory by
 * autowiring, and the ahead-of-time context that a native image runs on freezes the scanned definitions with
 * that step dropped, so every mapper would start with an empty factory and refuse to open a session.
 *
 * <p>The statements are read by the exact classpath name of their interface, which is what lets a closed-world
 * image reach them without listing a directory it cannot list; {@link DataLayerRuntimeHints} declares the
 * proxies, row types and scripts that same reading needs.
 */
@Configuration
@ImportRuntimeHints(DataLayerRuntimeHints.class)
@MapperScan(value = "dev.cogitor.signal.repository", sqlSessionFactoryRef = "sqlSessionFactory")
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
