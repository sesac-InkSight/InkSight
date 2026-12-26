package com.inksight.account;

import com.inksight.admin.AdminUser;
import com.inksight.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 비밀번호 재설정 링크용 서명 토큰. 서버에 저장하지 않는다.
 * 형식: Base64URL("이메일|만료시각") + "." + Base64URL(HMAC-SHA256(이메일|만료시각|현재 비밀번호 해시)).
 * 서명에 현재 비밀번호 해시가 들어가므로 비밀번호를 바꾸면 같은 링크는 바로 쓸 수 없게 된다(한 번만 쓸 수 있다).
 * 서명 키는 암호화 키(INKSIGHT_CRYPTO_KEY)에서 용도별로 따로 만든다.
 */
@Component
public class ResetToken {
    static final Duration TTL = Duration.ofMinutes(30);
    private static final String INVALID = "재설정 링크가 만료되었거나 올바르지 않습니다. 비밀번호 찾기를 다시 해 주세요.";

    /** 이메일에도 |를 쓸 수 있어 마지막 |에서 자른다 */
    private static final String LAST_BAR = "\\|(?=[^|]*$)";

    private final byte[] key;

    public ResetToken(@Value("${inksight.crypto-key:}") String base64Key) {
        this.key = hmac(Base64.getDecoder().decode(base64Key.trim()), "inksight-password-reset");
    }

    public String issue(AdminUser u) {
        return issue(u, TTL);
    }

    String issue(AdminUser u, Duration ttl) {
        String payload = u.getEmail() + "|" + Instant.now().plus(ttl).getEpochSecond();
        return b64(payload.getBytes(StandardCharsets.UTF_8)) + "." + b64(sign(payload, u.getPassword()));
    }

    /** 토큰에 적힌 이메일. 서명 확인은 그 계정의 현재 비밀번호 해시로 {@link #verify}에서 한다. */
    public String emailOf(String token) {
        return parts(token).payload().split(LAST_BAR)[0];
    }

    public void verify(String token, AdminUser u) {
        Parts p = parts(token);
        String[] fields = p.payload().split(LAST_BAR);
        boolean ok = fields.length == 2 && fields[0].equals(u.getEmail())
                && MessageDigest.isEqual(sign(p.payload(), u.getPassword()), p.signature());
        if (!ok || Instant.now().getEpochSecond() > Long.parseLong(fields[1])) {
            throw invalid();
        }
    }

    private record Parts(String payload, byte[] signature) {}

    /** 토큰을 풀어 둔다. 모양이 깨졌으면(잘린 링크 등) 여기서 거절한다 */
    private static Parts parts(String token) {
        try {
            String[] t = token.split("\\.", 2);
            return new Parts(new String(Base64.getUrlDecoder().decode(t[0]), StandardCharsets.UTF_8),
                    Base64.getUrlDecoder().decode(t[1]));
        } catch (RuntimeException e) {
            throw invalid();
        }
    }

    private byte[] sign(String payload, String passwordHash) {
        return hmac(key, payload + "|" + passwordHash);
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, INVALID);
    }
}
