package com.inksight.admin;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** 지금 요청을 보낸 이용자의 번호(users.user_id). 담당자·작성자를 저장할 때 쓴다. */
@Component
public class CurrentUser {
    private final AdminUserRepository users;

    public CurrentUser(AdminUserRepository users) {
        this.users = users;
    }

    /** 로그인하지 않았거나 계정을 찾을 수 없으면 null */
    public Long id() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null) {
            return null;
        }
        return users.findByEmail(auth.getName()).map(AdminUser::getId).orElse(null);
    }
}
