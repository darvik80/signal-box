package dev.cogitor.signal.web;

import dev.cogitor.signal.config.AppProperties;
import dev.cogitor.signal.config.SecurityConfig;
import dev.cogitor.signal.domain.MailMessage;
import dev.cogitor.signal.i18n.UiText;
import dev.cogitor.signal.mail.EmlStore;
import dev.cogitor.signal.repository.MessageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Effective runtime configuration and storage counters.
 *
 * <p>Extracted from the controller because two renderers read the same numbers: the Settings page and the
 * {@code status_storage} MCP tool. Neither of them may invent its own idea of what the storage holds.
 */
@Service
@RequiredArgsConstructor
public class SettingsService {

    private final AppProperties properties;
    private final Environment environment;
    private final EmlStore emlStore;
    private final MessageRepository messages;
    private final SecurityConfig.AdminCredentials credentials;
    private final UiText text;

    public SettingsView load() {
        Path root = emlStore.root();
        boolean masterKeyConfigured = properties.security() != null && properties.security().masterKey() != null
                && !properties.security().masterKey().isBlank();
        return new SettingsView(
                root.toString(),
                directorySize(root),
                emlStore.listStoredPaths().size(),
                messages.allEmlPaths().stream().filter(path -> path != null && !path.isBlank()).count(),
                environment.getProperty("spring.datasource.url"),
                environment.getProperty("spring.application.name", "signal-box"),
                masterKeyConfigured ? text.of("settings.masterKeyConfigured")
                        : text.of("settings.masterKeyEphemeral"),
                credentials.username(),
                properties.processing().chunkSize(),
                properties.processing().maxBodyChars(),
                String.valueOf(properties.processing().triggerInterval()),
                String.valueOf(properties.mail().pollDefaultInterval()),
                messages.countByState(MailMessage.State.RECEIVED),
                messages.countByState(MailMessage.State.PROCESSED),
                messages.countByState(MailMessage.State.FAILED));
    }

    private static long directorySize(Path root) {
        if (!Files.isDirectory(root)) {
            return 0;
        }
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).mapToLong(path -> {
                try {
                    return Files.size(path);
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
    }

    public record SettingsView(String storageRoot, long storageBytes, long emlOnDisk, long messagesWithEml,
                               String datasourceUrl, String applicationName, String masterKeyStatus,
                               String adminUser, int chunkSize, int maxBodyChars, String triggerInterval,
                               String defaultPollInterval, long received, long processed, long failed) {

        public String storageSize() {
            if (storageBytes < 1024) {
                return storageBytes + " B";
            }
            if (storageBytes < 1024 * 1024) {
                return "%.1f kB".formatted(storageBytes / 1024.0);
            }
            return "%.1f MB".formatted(storageBytes / (1024.0 * 1024.0));
        }
    }
}
