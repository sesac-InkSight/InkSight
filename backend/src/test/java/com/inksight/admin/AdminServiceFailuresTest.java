package com.inksight.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.inksight.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class AdminServiceFailuresTest {
    private AdminService service() {
        // 계정이 하나도 없는 저장소와 빠른 해시로, 없는 아이디를 계속 보내는 상황을 만든다
        return new AdminService(mock(AdminUserRepository.class), new BCryptPasswordEncoder(4));
    }

    private static void fail(AdminService s, String id) {
        assertThatThrownBy(() -> s.authenticate(id, "wrong")).isInstanceOf(ApiException.class);
    }

    @Test
    void trackedFailuresStayUnderTheCapWhenManyUnknownIdsAreTried() {
        AdminService s = service();
        s.maxTracked = 50;

        for (int i = 0; i < 500; i++) {
            fail(s, "ghost" + i);
        }

        assertThat(s.trackedFailures()).isLessThanOrEqualTo(50);
    }

    @Test
    void repeatedFailuresOnTheSameIdStillLockAfterTheCapLogic() {
        AdminService s = service();
        s.maxTracked = 50;
        for (int i = 0; i < 5; i++) {
            fail(s, "target");
        }

        assertThatThrownBy(() -> s.authenticate("target", "wrong"))
                .isInstanceOf(ApiException.class).hasMessageContaining("여러 번 실패");
    }
}
