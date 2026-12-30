package com.inksight.account;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 임상심리사 계정 요청·응답. 이메일이 곧 로그인 아이디다. */
public final class AccountDtos {
    private AccountDtos() {}

    /** 영문과 숫자를 모두 넣은 8~72자(72자는 bcrypt 한도) */
    public static final String PASSWORD_RULE = "^(?=.*[A-Za-z])(?=.*\\d).{8,72}$";
    static final String PASSWORD_MESSAGE = "비밀번호는 영문과 숫자를 모두 넣어 8~72자로 입력해 주세요.";
    static final String EMAIL_MESSAGE = "올바른 이메일 주소를 입력해 주세요.";

    static final String TERMS_MESSAGE = "이용약관에 동의해 주세요.";
    static final String PRIVACY_MESSAGE = "개인정보 수집·이용에 동의해 주세요.";

    public record SignupRequest(
            @NotBlank(message = EMAIL_MESSAGE) @Email(message = EMAIL_MESSAGE)
            @Size(max = 255, message = "이메일은 255자 이하로 입력해 주세요.") String email,
            @NotBlank(message = PASSWORD_MESSAGE) @Pattern(regexp = PASSWORD_RULE, message = PASSWORD_MESSAGE)
            String password,
            @Size(max = 100, message = "소속 병원은 100자 이하로 입력해 주세요.") String work,
            @NotNull(message = TERMS_MESSAGE) @AssertTrue(message = TERMS_MESSAGE) Boolean agreeTerms,
            @NotNull(message = PRIVACY_MESSAGE) @AssertTrue(message = PRIVACY_MESSAGE) Boolean agreePrivacy) {}

    public record LoginRequest(
            @NotBlank(message = EMAIL_MESSAGE) @Size(max = 255) String email,
            @NotBlank(message = "비밀번호를 입력해 주세요.") @Size(max = 255) String password,
            Boolean rememberMe,
            @Size(max = 500) String verifyToken) {} // 가입 인증 메일의 링크로 들어왔을 때만 있다

    public record ResetRequest(
            @NotBlank(message = EMAIL_MESSAGE) @Email(message = EMAIL_MESSAGE) String email) {}

    /** 메일의 재설정 링크에 든 token과 새 비밀번호 */
    public record ConfirmResetRequest(
            @NotBlank(message = "재설정 링크가 올바르지 않습니다.") @Size(max = 500) String token,
            @NotBlank(message = PASSWORD_MESSAGE) @Pattern(regexp = PASSWORD_RULE, message = PASSWORD_MESSAGE)
            String newPassword) {}

    public record ChangePasswordRequest(
            @NotBlank(message = "지금 비밀번호를 입력해 주세요.") String currentPassword,
            @NotBlank(message = PASSWORD_MESSAGE) @Pattern(regexp = PASSWORD_RULE, message = PASSWORD_MESSAGE)
            String newPassword) {}

    /** 마이페이지에서 소속 병원을 바꾼다. 비우면 소속 없음 */
    public record WorkRequest(@Size(max = 100, message = "소속 병원은 100자 이하로 입력해 주세요.") String work) {}

    public record WithdrawRequest(@NotBlank(message = "확인용 비밀번호를 입력해 주세요.") String password) {}

    public record Me(boolean loggedIn, String email, String work) {
        static Me out() {
            return new Me(false, null, null);
        }
    }

    public record Message(String message) {}
}
