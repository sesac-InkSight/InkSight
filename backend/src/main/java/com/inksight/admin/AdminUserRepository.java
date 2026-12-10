package com.inksight.admin;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AdminUserRepository extends JpaRepository<AdminUser, Long> {
    Optional<AdminUser> findByLoginId(String loginId);

    boolean existsByLoginId(String loginId);

    List<AdminUser> findAllByRoleOrderByIdAsc(String role);

    long countByRole(String role);
}
