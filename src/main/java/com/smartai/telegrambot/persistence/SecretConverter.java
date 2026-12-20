package com.smartai.telegrambot.persistence;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;

@Converter
public class SecretConverter implements AttributeConverter<String, byte[]> {
    private static final int NONCE_SIZE = 12;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    public SecretConverter(@Value("${bot.encryption.key}") String encodedKey) {
        byte[] bytes = Base64.getDecoder().decode(encodedKey);
        if (bytes.length != 32)
            throw new IllegalArgumentException("Expected a 256-bit bot encryption key");
        key = new SecretKeySpec(bytes, "AES");
    }

    @Override
    public byte[] convertToDatabaseColumn(String value) {
        if (value == null) return null;
        byte[] nonce = new byte[NONCE_SIZE];
        random.nextBytes(nonce);
        byte[] ciphertext =
                crypt(Cipher.ENCRYPT_MODE, nonce, value.getBytes(StandardCharsets.UTF_8));
        return ByteBuffer.allocate(nonce.length + ciphertext.length)
                .put(nonce)
                .put(ciphertext)
                .array();
    }

    @Override
    public String convertToEntityAttribute(byte[] value) {
        if (value == null) return null;
        ByteBuffer buffer = ByteBuffer.wrap(value);
        byte[] nonce = new byte[NONCE_SIZE];
        buffer.get(nonce);
        byte[] ciphertext = new byte[buffer.remaining()];
        buffer.get(ciphertext);
        return new String(crypt(Cipher.DECRYPT_MODE, nonce, ciphertext), StandardCharsets.UTF_8);
    }

    private byte[] crypt(int mode, byte[] nonce, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(
                    "Bot credential encryption or authentication failed", e);
        }
    }
}
