package dev.cogitor.signal.mail;

import dev.cogitor.signal.config.AppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * AES-256-GCM envelope for mail passwords. Ciphertext format: {@code v1:base64(nonce || ciphertext || tag)}.
 */
@Slf4j
@Component
public class PasswordCipher {

    private static final String PREFIX = "v1:";
    private static final int NONCE_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKey key;

    public PasswordCipher(AppProperties properties, Environment environment) {
        this.key = new SecretKeySpec(resolveKey(properties, environment), "AES");
    }

    private static byte[] resolveKey(AppProperties properties, Environment environment) {
        String raw = properties.security() == null ? null : properties.security().masterKey();
        if (raw == null || raw.isBlank()) {
            if (Arrays.asList(environment.getActiveProfiles()).contains("prod")) {
                throw new IllegalStateException(
                        "signalbox.security.master-key (SIGNALBOX_MASTER_KEY) is required in the 'prod' profile");
            }
            byte[] ephemeral = new byte[32];
            RANDOM.nextBytes(ephemeral);
            log.warn("SIGNALBOX_MASTER_KEY is not set: using an ephemeral key. "
                    + "Stored mail passwords will not survive an application restart.");
            return ephemeral;
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("signalbox.security.master-key must be Base64 encoded", e);
        }
        if (decoded.length != 32) {
            throw new IllegalStateException(
                    "signalbox.security.master-key must decode to 32 bytes, got " + decoded.length);
        }
        return decoded;
    }

    public String encrypt(String plain) {
        if (plain == null) {
            return "";
        }
        try {
            byte[] nonce = new byte[NONCE_LENGTH];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[nonce.length + encrypted.length];
            System.arraycopy(nonce, 0, payload, 0, nonce.length);
            System.arraycopy(encrypted, 0, payload, nonce.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to encrypt secret", e);
        }
    }

    public String decrypt(String stored) {
        if (stored == null || stored.isBlank()) {
            return "";
        }
        if (!stored.startsWith(PREFIX)) {
            throw new IllegalArgumentException("Unsupported secret format");
        }
        try {
            byte[] payload = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, payload, 0, NONCE_LENGTH));
            byte[] plain = cipher.doFinal(payload, NONCE_LENGTH, payload.length - NONCE_LENGTH);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Unable to decrypt secret (wrong master key?)", e);
        }
    }
}
