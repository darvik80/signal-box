package dev.cogitor.signal.mail;

import dev.cogitor.signal.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AES-GCM envelope: the format is {@code v1:base64(nonce || ciphertext || tag)} and the key comes from
 * {@code signalbox.security.master-key}.
 */
class PasswordCipherTest {

    private static final String KEY_A = key((byte) 0x11);
    private static final String KEY_B = key((byte) 0x22);

    @Test
    void roundTripsTheSameSecret() {
        PasswordCipher cipher = cipher(KEY_A, environment());

        String stored = cipher.encrypt("app-password-123");

        assertThat(stored).startsWith("v1:");
        assertThat(cipher.decrypt(stored)).isEqualTo("app-password-123");
    }

    @Test
    void usesAFreshNoncePerEncryption() {
        PasswordCipher cipher = cipher(KEY_A, environment());

        assertThat(cipher.encrypt("same")).isNotEqualTo(cipher.encrypt("same"));
    }

    @Test
    void roundTripsNonAsciiAndEmptyValues() {
        PasswordCipher cipher = cipher(KEY_A, environment());

        assertThat(cipher.decrypt(cipher.encrypt("пароль-Кириллица-✓"))).isEqualTo("пароль-Кириллица-✓");
        assertThat(cipher.decrypt(cipher.encrypt(""))).isEmpty();
    }

    @Test
    void treatsNullAndBlankAsEmpty() {
        PasswordCipher cipher = cipher(KEY_A, environment());

        assertThat(cipher.encrypt(null)).isEmpty();
        assertThat(cipher.decrypt(null)).isEmpty();
        assertThat(cipher.decrypt("   ")).isEmpty();
    }

    @Test
    void refusesToDecryptWithAnotherKey() {
        String stored = cipher(KEY_A, environment()).encrypt("secret");

        assertThatThrownBy(() -> cipher(KEY_B, environment()).decrypt(stored))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("wrong master key");
    }

    @Test
    void detectsTamperedCiphertext() {
        PasswordCipher cipher = cipher(KEY_A, environment());
        String stored = cipher.encrypt("secret");
        byte[] payload = Base64.getDecoder().decode(stored.substring("v1:".length()));
        // flip a bit inside the ciphertext, leaving the GCM tag inconsistent with the payload
        payload[payload.length - 1] ^= 0x01;
        String tampered = "v1:" + Base64.getEncoder().encodeToString(payload);

        assertThatThrownBy(() -> cipher.decrypt(tampered)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsUnknownFormat() {
        PasswordCipher cipher = cipher(KEY_A, environment());

        assertThatThrownBy(() -> cipher.decrypt("plain-text-password"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported secret format");
    }

    @Test
    void rejectsKeysOfTheWrongLength() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);

        assertThatThrownBy(() -> cipher(shortKey, environment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
    }

    @Test
    void rejectsNonBase64Keys() {
        assertThatThrownBy(() -> cipher("not base64 at all!", environment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Base64");
    }

    @Test
    void generatesAnEphemeralKeyOutsideProd() {
        PasswordCipher cipher = cipher("", environment());

        assertThat(cipher.decrypt(cipher.encrypt("secret"))).isEqualTo("secret");
    }

    @Test
    void requiresAKeyInTheProdProfile() {
        MockEnvironment prod = new MockEnvironment();
        prod.addActiveProfile("prod");

        assertThatThrownBy(() -> cipher("  ", prod))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("required in the 'prod' profile");
    }

    private static PasswordCipher cipher(String masterKey, MockEnvironment environment) {
        AppProperties properties = new AppProperties("./build/test-storage",
                new AppProperties.Security(masterKey, null, null), null, null, null, null);
        return new PasswordCipher(properties, environment);
    }

    private static MockEnvironment environment() {
        return new MockEnvironment();
    }

    private static String key(byte seed) {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (seed + i);
        }
        return Base64.getEncoder().encodeToString(bytes);
    }
}
