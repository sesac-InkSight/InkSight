package com.inksight.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class AdminDtos {
    private AdminDtos() {}

    /** 틀린 아이디는 잠금을 위해 메모리에 기억하므로 길이를 막는다 */
    public record LoginRequest(@NotBlank @Size(max = 255) String loginId, @NotBlank @Size(max = 255) String password) {}

    /** 아이디는 영문·숫자·._- 4~45자, 비밀번호는 8~72자(bcrypt 한도) */
    public record SignupRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{4,45}") String loginId,
            @NotBlank @Size(min = 8, max = 72) String password) {}

    public record ChangePasswordRequest(@NotBlank String currentPassword,
                                        @NotBlank @Size(min = 8, max = 72) String newPassword) {}

    public record Me(boolean loggedIn, String loginId) {}

    public record AdminItem(Long id, String loginId, String role, String enrollAt) {}
}
