package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.common.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** 같은 이메일로 여럿이 동시에 가입하면 한 명만 되고, 나머지는 500이 아니라 "이미 가입한 이메일"(409)로 답한다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:signuprace;MODE=MySQL")
class SignupRaceTest {
    @Autowired AccountService accounts;

    @Test
    void simultaneousSignupsWithOneEmailGetConflictNotAnError() throws Exception {
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            results.add(pool.submit(() -> {
                go.await();
                try {
                    accounts.signup("race@example.com", "Passw0rdA", null);
                    return "ok";
                } catch (ApiException e) {
                    return "conflict";
                } catch (RuntimeException e) {
                    return e.getClass().getSimpleName();
                }
            }));
        }
        go.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> r : results) {
            outcomes.add(r.get());
        }
        pool.shutdown();

        assertThat(outcomes).containsOnly("ok", "conflict").containsOnlyOnce("ok");
    }
}
