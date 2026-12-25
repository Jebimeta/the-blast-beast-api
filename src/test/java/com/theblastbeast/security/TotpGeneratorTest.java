package com.theblastbeast.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.OptionalLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("TotpGenerator")
class TotpGeneratorTest {

    private static final String RFC_SECRET = TotpGenerator.base32Encode(
            "12345678901234567890".getBytes(StandardCharsets.US_ASCII));

    private final TotpGenerator generator = new TotpGenerator();

    @Test
    @DisplayName("genera los códigos de los vectores de prueba RFC 6238 (SHA1, 6 dígitos)")
    void vectoresRfc6238() {
        assertThat(RFC_SECRET).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        assertThat(generator.generateCode(RFC_SECRET, 1)).isEqualTo("287082");
        assertThat(generator.generateCode(RFC_SECRET, 37_037_036)).isEqualTo("081804");
        assertThat(generator.generateCode(RFC_SECRET, 37_037_037)).isEqualTo("050471");
        assertThat(generator.generateCode(RFC_SECRET, 41_152_263)).isEqualTo("005924");
        assertThat(generator.generateCode(RFC_SECRET, 66_666_666)).isEqualTo("279037");
        assertThat(generator.generateCode(RFC_SECRET, 666_666_666)).isEqualTo("353130");
    }

    @Test
    @DisplayName("codifica y decodifica Base32 sin relleno")
    void base32RoundTrip() {
        byte[] bytes = "Hola Blast Beast!".getBytes(StandardCharsets.UTF_8);
        String encoded = TotpGenerator.base32Encode(bytes);
        assertThat(encoded).doesNotContain("=").matches("[A-Z2-7]+");
        assertThat(TotpGenerator.base32Decode(encoded)).isEqualTo(bytes);
        assertThat(TotpGenerator.base32Decode(encoded.toLowerCase() + "==")).isEqualTo(bytes);
        assertThatThrownBy(() -> TotpGenerator.base32Decode(""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("rechaza secretos Base32 inválidos")
    void base32Invalido() {
        assertThatThrownBy(() -> TotpGenerator.base32Decode("NO-VALIDO1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TotpGenerator.base32Decode(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("genera secretos aleatorios de 160 bits en Base32")
    void generaSecretos() {
        String first = generator.generateSecret();
        String second = generator.generateSecret();

        assertThat(first).hasSize(32).matches("[A-Z2-7]{32}");
        assertThat(second).hasSize(32);
        assertThat(first).isNotEqualTo(second);
        assertThat(TotpGenerator.base32Decode(first)).hasSize(20);
    }

    @Test
    @DisplayName("encuentra el código dentro de la ventana ±1 paso y rechaza fuera")
    void ventanaDeTolerancia() {
        Instant now = Instant.ofEpochSecond(59); // paso 1
        String current = generator.generateCode(RFC_SECRET, 1);
        String previous = generator.generateCode(RFC_SECRET, 0);
        String next = generator.generateCode(RFC_SECRET, 2);
        String tooFar = generator.generateCode(RFC_SECRET, 3);

        assertThat(generator.findMatchingStep(RFC_SECRET, current, now))
                .hasValue(1);
        assertThat(generator.findMatchingStep(RFC_SECRET, previous, now))
                .hasValue(0);
        assertThat(generator.findMatchingStep(RFC_SECRET, next, now))
                .hasValue(2);
        assertThat(generator.findMatchingStep(RFC_SECRET, tooFar, now))
                .isEqualTo(OptionalLong.empty());
    }

    @Test
    @DisplayName("rechaza códigos con formato incorrecto")
    void formatoIncorrecto() {
        Instant now = Instant.ofEpochSecond(59);

        assertThat(generator.findMatchingStep(RFC_SECRET, null, now)).isEmpty();
        assertThat(generator.findMatchingStep(RFC_SECRET, "12345", now)).isEmpty();
        assertThat(generator.findMatchingStep(RFC_SECRET, "abcdef", now)).isEmpty();
        assertThat(generator.findMatchingStep(RFC_SECRET, "1234567", now)).isEmpty();
    }

    @Test
    @DisplayName("calcula el paso actual de 30 segundos")
    void pasoActual() {
        assertThat(generator.currentStep(Instant.ofEpochSecond(0))).isZero();
        assertThat(generator.currentStep(Instant.ofEpochSecond(29))).isZero();
        assertThat(generator.currentStep(Instant.ofEpochSecond(30))).isOne();
        assertThat(generator.currentStep(Instant.ofEpochSecond(59))).isOne();
    }
}
