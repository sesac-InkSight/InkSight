package com.inksight.admin;

import static com.inksight.account.AccountDtos.PASSWORD_RULE;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public final class AdminDtos {
    private AdminDtos() {}

    public record LoginRequest(@NotBlank String loginId, @NotBlank String password) {}

    /** 아이디는 영문·숫자·._- 4~45자, 비밀번호 규칙은 임상심리사와 같다 */
    public record SignupRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{4,45}") String loginId,
            @NotBlank @Pattern(regexp = PASSWORD_RULE) String password) {}

    public record ChangePasswordRequest(@NotBlank String currentPassword,
                                        @NotBlank @Pattern(regexp = PASSWORD_RULE) String newPassword) {}

    public record Me(boolean loggedIn, String loginId) {}

    public record AdminItem(Long id, String loginId, String role, String enrollAt) {}
}
