package com.theblastbeast.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theblastbeast.properties.TwoFactorProperties;
import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("TwoFactorCrypto")
class TwoFactorCryptoTest {

    private static final TwoFactorProperties PROPERTIES = new TwoFactorProperties(
            "clave-de-pruebas-para-dos-factores-32-caracteres", Duration.ofMinutes(5), 10);

    private final TwoFactorCrypto crypto = new TwoFactorCrypto(PROPERTIES);

    @Test
    @DisplayName("cifra y descifra el secreto TOTP con AES-GCM y IV aleatorio")
    void cifraYDescifra() {
        String secret = "JBSWY3DPEHPK3PXP";

        String first = crypto.encrypt(secret);
        String second = crypto.encrypt(secret);

        assertThat(first).isNotEqualTo(secret).isNotEqualTo(second);
        assertThat(crypto.decrypt(first)).isEqualTo(secret);
        assertThat(crypto.decrypt(second)).isEqualTo(secret);
    }

    @Test
    @DisplayName("rechaza textos cifrados manipulados o de otra clave")
    void rechazaManipulacion() {
        String encrypted = crypto.encrypt("JBSWY3DPEHPK3PXP");
        byte[] raw = Base64.getDecoder().decode(encrypted);
        raw[raw.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(raw);

        assertThatThrownBy(() -> crypto.decrypt(tampered))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.decrypt("no-es-base64-valido!!"))
                .isInstanceOf(IllegalStateException.class);

        TwoFactorCrypto other = new TwoFactorCrypto(new TwoFactorProperties(
                "otra-clave-de-pruebas-para-dos-factores-32", Duration.ofMinutes(5), 10));
        assertThatThrownBy(() -> other.decrypt(encrypted))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("hashea los códigos de recuperación normalizando guiones, espacios y mayúsculas")
    void hashRecuperacion() {
        String hash = crypto.hashRecoveryCode("ABCDE-FGHJK");

        assertThat(hash).hasSize(64).matches("[0-9a-f]{64}").isNotEqualTo("ABCDE-FGHJK");
        assertThat(crypto.hashRecoveryCode("abcde fghjk")).isEqualTo(hash);
        assertThat(crypto.hashRecoveryCode("abcde-fghjk")).isEqualTo(hash);
        assertThat(crypto.hashRecoveryCode("ABCDE-FGHJL")).isNotEqualTo(hash);
    }

    @Test
    @DisplayName("normaliza el código de recuperación")
    void normalizaCodigo() {
        assertThat(TwoFactorCrypto.normalizeRecoveryCode(" ab-cd e ")).isEqualTo("ABCDE");
        assertThat(TwoFactorCrypto.normalizeRecoveryCode(null)).isEmpty();
    }
}
