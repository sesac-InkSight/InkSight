package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@EnabledIfEnvironmentVariable(named = "INKSIGHT_TEST_MYSQL_PORT", matches = "\\d+")
@SpringBootTest(properties = {
        "spring.datasource.hikari.connection-init-sql=set session innodb_lock_wait_timeout = 3",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class ReportSaveConfirmMysqlTest extends ReportSaveConfirmContract {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        ExamReportStorageMysqlTest.database(registry);
    }

    @Test
    @DisplayName("T1 저장·확정 동시 40회: 유실 0, 허용된 응답 조합만")
    void t1() throws Exception {
        long id = reportExam();
        String base = DRAFT;
        for (int n = 0; n < 40; n++) {
            String next = "동시 " + n;
            CyclicBarrier gate = new CyclicBarrier(2);
            CompletableFuture<Res> a = gated(gate, id, new Req("PUT", "/report", Map.of("text", next, "baseText", base)));
            CompletableFuture<Res> b = gated(gate, id, CONFIRM);
            int s = a.get(20, TimeUnit.SECONDS).status();
            int c = b.get(20, TimeUnit.SECONDS).status();
            assertThat(c).as("확정 " + n).isEqualTo(200);
            assertThat(s).as("저장 " + n).isIn(200, 409);
            base = s == 200 ? next : base;
            assertFinal(id, ExamState.COMPLETE, base, true);
            assertThat(send(id, post("/report/reopen")).status()).isEqualTo(200);
        }
    }

    private CompletableFuture<Res> gated(CyclicBarrier gate, long id, Req r) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                gate.await(20, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return send(id, r);
        }, t -> new Thread(t).start());
    }
}
