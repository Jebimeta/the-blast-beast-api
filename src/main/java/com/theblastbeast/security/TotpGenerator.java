package com.theblastbeast.security;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Locale;
import java.util.OptionalLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * TOTP estándar RFC 6238 (HMAC-SHA1, 6 dígitos, periodo de 30 segundos),
 * compatible con Ente Auth y cualquier aplicación de autenticación TOTP.
 */
@Component
public class TotpGenerator {

    public static final int DIGITS = 6;
    public static final int PERIOD_SECONDS = 30;
    public static final int ALLOWED_STEP_OFFSET = 1;

    private static final int SECRET_BYTES = 20;
    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int MODULO = 1_000_000;
    private static final String HMAC_ALGORITHM = "HmacSHA1";

    private final SecureRandom secureRandom = new SecureRandom();

    /** Genera un secreto aleatorio de 160 bits codificado en Base32 sin relleno. */
    public String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        secureRandom.nextBytes(bytes);
        return base32Encode(bytes);
    }

    /** Calcula el código TOTP de 6 dígitos para un paso concreto. */
    public String generateCode(String base32Secret, long step) {
        byte[] key = base32Decode(base32Secret);
        byte[] counter = ByteBuffer.allocate(8).putLong(step).array();
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(key, HMAC_ALGORITHM));
            byte[] hash = mac.doFinal(counter);
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            return String.format(Locale.ROOT, "%0" + DIGITS + "d", binary % MODULO);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HmacSHA1 no disponible", exception);
        }
    }

    /**
     * Busca el paso cuyo código coincide con el recibido dentro de la ventana
     * de tolerancia (±1 paso). Devuelve el paso más alto que coincide para que
     * la protección anti-replay avance siempre que sea posible.
     */
    public OptionalLong findMatchingStep(String base32Secret, String code, Instant now) {
        if (code == null || !code.matches("\\d{" + DIGITS + "}")) {
            return OptionalLong.empty();
        }
        long currentStep = currentStep(now);
        byte[] provided = code.getBytes(StandardCharsets.US_ASCII);
        for (int offset = ALLOWED_STEP_OFFSET; offset >= -ALLOWED_STEP_OFFSET; offset--) {
            long step = currentStep + offset;
            if (step < 0) {
                continue;
            }
            byte[] expected = generateCode(base32Secret, step)
                    .getBytes(StandardCharsets.US_ASCII);
            if (MessageDigest.isEqual(expected, provided)) {
                return OptionalLong.of(step);
            }
        }
        return OptionalLong.empty();
    }

    public long currentStep(Instant now) {
        return Math.floorDiv(now.getEpochSecond(), PERIOD_SECONDS);
    }

    public static String base32Encode(byte[] data) {
        StringBuilder result = new StringBuilder((data.length * 8 + 4) / 5);
        int buffer = 0;
        int bitsLeft = 0;
        for (byte value : data) {
            buffer = (buffer << 8) | (value & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                result.append(BASE32_ALPHABET.charAt((buffer >> (bitsLeft - 5)) & 0x1F));
                bitsLeft -= 5;
            }
            buffer &= (1 << bitsLeft) - 1;
        }
        if (bitsLeft > 0) {
            result.append(BASE32_ALPHABET.charAt((buffer << (5 - bitsLeft)) & 0x1F));
        }
        return result.toString();
    }

    public static byte[] base32Decode(String encoded) {
        if (encoded == null) {
            throw new IllegalArgumentException("Secreto Base32 vacío");
        }
        String normalized = encoded.replace("=", "")
                .replace(" ", "")
                .toUpperCase(Locale.ROOT);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int buffer = 0;
        int bitsLeft = 0;
        for (char character : normalized.toCharArray()) {
            int value = BASE32_ALPHABET.indexOf(character);
            if (value < 0) {
                throw new IllegalArgumentException("Secreto Base32 no válido");
            }
            buffer = (buffer << 5) | value;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                output.write((buffer >> (bitsLeft - 8)) & 0xFF);
                bitsLeft -= 8;
            }
            buffer &= (1 << bitsLeft) - 1;
        }
        byte[] bytes = output.toByteArray();
        if (bytes.length == 0) {
            throw new IllegalArgumentException("Secreto Base32 vacío");
        }
        return bytes;
    }
}
