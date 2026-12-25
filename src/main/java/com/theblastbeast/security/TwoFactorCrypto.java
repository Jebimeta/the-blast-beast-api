package com.theblastbeast.security;

import com.theblastbeast.properties.TwoFactorProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Cifrado de los secretos TOTP (AES-256-GCM) y hash con clave de los códigos
 * de recuperación (HMAC-SHA256). La clave se deriva de
 * {@code blastbeast.two-factor.encryption-key}.
 */
@Component
public class TwoFactorCrypto {

    private static final String AES_ALGORITHM = "AES";
    private static final String AES_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final byte[] RECOVERY_KEY_CONTEXT =
            "the-blast-beast:recovery-codes:".getBytes(StandardCharsets.UTF_8);

    private final SecretKey aesKey;
    private final SecretKey recoveryKey;
    private final SecureRandom secureRandom = new SecureRandom();

    public TwoFactorCrypto(TwoFactorProperties properties) {
        byte[] rawKey = properties.encryptionKey().getBytes(StandardCharsets.UTF_8);
        this.aesKey = new SecretKeySpec(sha256(rawKey), AES_ALGORITHM);
        byte[] context = RECOVERY_KEY_CONTEXT;
        byte[] recoveryMaterial = new byte[context.length + rawKey.length];
        System.arraycopy(context, 0, recoveryMaterial, 0, context.length);
        System.arraycopy(rawKey, 0, recoveryMaterial, context.length, rawKey.length);
        this.recoveryKey = new SecretKeySpec(sha256(recoveryMaterial), HMAC_ALGORITHM);
    }

    public String encrypt(String plaintext) {
        try {
            byte[] iv = new byte[IV_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(AES_TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("No se pudo cifrar el secreto TOTP", exception);
        }
    }

    public String decrypt(String encoded) {
        try {
            byte[] combined = Base64.getDecoder().decode(encoded);
            if (combined.length <= IV_BYTES) {
                throw new IllegalArgumentException("Secreto cifrado incompleto");
            }
            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_BYTES);
            byte[] ciphertext = new byte[combined.length - IV_BYTES];
            System.arraycopy(combined, IV_BYTES, ciphertext, 0, ciphertext.length);
            Cipher cipher = Cipher.getInstance(AES_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw new IllegalStateException("No se pudo descifrar el secreto TOTP", exception);
        }
    }

    public String hashRecoveryCode(String rawCode) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(recoveryKey);
            byte[] digest = mac.doFinal(normalizeRecoveryCode(rawCode)
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HmacSHA256 no disponible", exception);
        }
    }

    /** El usuario puede escribir el código con guiones, espacios o minúsculas. */
    public static String normalizeRecoveryCode(String rawCode) {
        if (rawCode == null) {
            return "";
        }
        return rawCode.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    private byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 no disponible", exception);
        }
    }
}
