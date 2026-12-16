package com.inksight.common;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 민감한 컬럼(EXAM_CODING의 반응·질문 답변·선택 영역)을 AES-256-GCM으로 암호화해 DB에 저장한다.
 * 저장 형식은 "enc:v1:" + Base64(IV 12바이트 + 암호문). 값마다 IV가 달라 같은 글도 매번 다르게 저장된다.
 * 접두어가 없는 값은 암호화 도입 전에 저장된 평문으로 보고 그대로 읽는다.
 * 키는 inksight.crypto-key(환경 변수 INKSIGHT_CRYPTO_KEY)의 Base64 32바이트 값이다.
 */
@Converter
@Component
public class CryptoConverter implements AttributeConverter<String, String> {
    public static final String PREFIX = "enc:v1:";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKey key;

    public CryptoConverter(@Value("${inksight.crypto-key:}") String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalStateException(
                    "암호화 키가 없습니다. 환경 변수 INKSIGHT_CRYPTO_KEY에 Base64로 인코딩한 32바이트 키를 넣어 주세요. "
                            + "(만들기: openssl rand -base64 32)");
        }
        byte[] raw = Base64.getDecoder().decode(base64Key.trim());
        if (raw.length != 32) {
            throw new IllegalStateException("암호화 키는 32바이트(Base64)여야 합니다.");
        }
        this.key = new SecretKeySpec(raw, "AES");
    }

    @Override
    public String convertToDatabaseColumn(String plain) {
        return plain == null ? null : encrypt(plain);
    }

    @Override
    public String convertToEntityAttribute(String stored) {
        return stored == null ? null : decrypt(stored);
    }

    public boolean isEncrypted(String stored) {
        return stored != null && stored.startsWith(PREFIX);
    }

    public String encrypt(String plain) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("암호화하지 못했습니다.", e);
        }
    }

    /** 암호화한 파일(사진)의 맨 앞 표시. 이 표시가 없으면 암호화 도입 전의 평문 파일로 본다. */
    private static final byte[] FILE_MAGIC = {'I', 'N', 'K', 'E', 'N', 'C', '1', 0};

    public boolean isEncryptedBytes(byte[] data) {
        return data != null && data.length > FILE_MAGIC.length + 12 && java.util.Arrays.equals(data, 0, FILE_MAGIC.length, FILE_MAGIC, 0, FILE_MAGIC.length);
    }

    /** 파일 내용 암호화: 표시(8) + IV(12) + 암호문. */
    public byte[] encryptBytes(byte[] plain) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain);
            return ByteBuffer.allocate(FILE_MAGIC.length + iv.length + ct.length).put(FILE_MAGIC).put(iv).put(ct).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("암호화하지 못했습니다.", e);
        }
    }

    /** 표시가 없으면 암호화 도입 전의 평문이라 그대로 돌려준다. */
    public byte[] decryptBytes(byte[] stored) {
        if (!isEncryptedBytes(stored)) {
            return stored;
        }
        try {
            int off = FILE_MAGIC.length;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, stored, off, 12));
            return c.doFinal(stored, off + 12, stored.length - off - 12);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("복호화하지 못했습니다. 암호화 키가 바뀌었는지 확인해 주세요.", e);
        }
    }

    public String decrypt(String stored) {
        if (!isEncrypted(stored)) {
            return stored; // 암호화 도입 전의 평문
        }
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("복호화하지 못했습니다. 암호화 키가 바뀌었는지 확인해 주세요.", e);
        }
    }
}
