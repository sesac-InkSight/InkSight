package com.inksight.admin;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class AdminDtos {
    private AdminDtos() {}

    public record LoginRequest(@NotBlank String loginId, @NotBlank String password) {}

    /** 아이디는 영문·숫자·._- 4~45자, 비밀번호는 8~72자(bcrypt 한도) */
    public record SignupRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{4,45}") String loginId,
            @NotBlank @Size(min = 8, max = 72) String password) {}

    public record ChangePasswordRequest(@NotBlank String currentPassword,
                                        @NotBlank @Size(min = 8, max = 72) String newPassword) {}

    public record Me(boolean loggedIn, String loginId) {}

    public record AdminItem(Long id, String loginId, String role, String enrollAt) {}

    /** 관리자 화면의 임상심리사 목록 한 줄 */
    public record ClinicianItem(Long id, String email, String work, String enrollAt, boolean tempPassword) {}

    /** 발급한 임시 비밀번호. 이 응답에서만 볼 수 있다 */
    public record TempPassword(String email, String password) {}
}
