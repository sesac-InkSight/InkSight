package com.inksight.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** 관리자가 한 명도 없을 때 여럿이 동시에 가입해도 첫 관리자는 한 명만 생긴다. 이 시험만 쓰는 DB라 따로 둔다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:adminrace;MODE=MySQL")
class AdminSignupRaceTest {
    @Autowired AdminService admins;
    @Autowired AdminUserRepository users;

    @Test
    void onlyOneOfManySimultaneousFirstSignupsSucceeds() throws Exception {
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String id = "first" + i;
            results.add(pool.submit(() -> {
                go.await();
                try {
                    admins.signupFirst(id, "test1234", null, "127.0.0.1");
                    return true;
                } catch (RuntimeException e) {
                    return false;
                }
            }));
        }
        go.countDown();
        long ok = 0;
        for (Future<Boolean> r : results) {
            ok += r.get() ? 1 : 0;
        }
        pool.shutdown();

        assertThat(ok).isEqualTo(1);
        assertThat(users.countByRole(AdminUser.ROLE_ADMIN)).isEqualTo(1);
    }
}
