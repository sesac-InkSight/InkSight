package com.inksight.admin;

import static com.inksight.account.AccountDtos.PASSWORD_RULE;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Instant;

public final class AdminDtos {
    private AdminDtos() {}

    /** 틀린 아이디는 잠금을 위해 메모리에 기억하므로 길이를 막는다 */
    public record LoginRequest(@NotBlank @Size(max = 255) String loginId, @NotBlank @Size(max = 255) String password) {}

    /** 아이디는 영문·숫자·._- 4~45자, 비밀번호 규칙은 임상심리사와 같다. adminKey는 첫 관리자를 만들 때만 본다 */
    public record SignupRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{4,45}") String loginId,
            @NotBlank @Pattern(regexp = PASSWORD_RULE) String password,
            @Size(max = 255) String adminKey) {}

    public record ChangePasswordRequest(@NotBlank String currentPassword,
                                        @NotBlank @Pattern(regexp = PASSWORD_RULE) String newPassword) {}

    public record Me(boolean loggedIn, String loginId) {}

    public record AdminItem(Long id, String loginId, String role, String enrollAt, boolean loggedIn, boolean guarded) {}

    /** 로그인을 막을 시간(분). 최대 48시간 */
    public record GuardRequest(@Min(1) @Max(2880) int minutes) {}

    public record GuardResult(String loginId, Instant guardedUntil) {}

    public record GuardAllResult(int count, Instant guardedUntil) {}
}
