package com.inksight.usage;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** V25가 이미 저장된 금액을 총금액으로 바꿔도 화면의 남은 금액은 그대로인지 확인한다. */
class AiBudgetMigrationTest {
    @Test
    void addsWhatWasSpentBeforeTheAmountWasEntered() {
        DriverManagerDataSource db = new DriverManagerDataSource("jdbc:h2:mem:budgetv25;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(db).target("24").load().migrate(); // V18이 2026-12-28 14:00에 11.25를 넣는다
        JdbcTemplate jdbc = new JdbcTemplate(db);
        String insert = "insert into ai_usage (feature, status, total_count, failed_count, ai_model, cost_usd, elapsed_ms, created_at) "
                + "values ('CODING', 'SUCCEEDED', 1, 0, ?, ?, 0, ?)";
        jdbc.update(insert, "gpt-6.1-terra", "2.00", "2026-12-28 13:00:00"); // 입력하기 전
        jdbc.update(insert, null, "0.50", "2026-12-28 13:30:00");
        jdbc.update(insert, "gpt-6.1-terra (시연용)", "9.00", "2026-12-28 13:00:00");
        jdbc.update(insert, "gpt-6.1-terra", "1.00", "2026-12-28 15:00:00"); // 입력한 뒤

        Flyway.configure().dataSource(db).load().migrate();

        // 바꾸기 전 남은 금액 11.25 - 1.00 = 바꾼 뒤 13.75 - (2.00 + 0.50 + 1.00)
        assertThat(jdbc.queryForObject("select available_usd from ai_budget", BigDecimal.class))
                .isEqualByComparingTo("13.75");
    }
}
