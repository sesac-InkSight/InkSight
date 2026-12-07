package com.inksight.admin;

import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 계정 목록과 추가(로그인한 관리자만) */
@RestController
@RequestMapping("/api/admin/users")
public class AdminUserController {
    private final AdminService admins;

    public AdminUserController(AdminService admins) {
        this.admins = admins;
    }

    @GetMapping
    public List<AdminDtos.AdminItem> list() {
        return admins.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public List<AdminDtos.AdminItem> add(@Valid @RequestBody AdminDtos.SignupRequest body) {
        admins.add(body.loginId(), body.password());
        return admins.list();
    }
}
