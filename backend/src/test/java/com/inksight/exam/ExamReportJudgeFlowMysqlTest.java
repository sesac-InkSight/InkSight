package com.inksight.exam;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 같은 시험을 시험 전용 MySQL 8에서 돌린다. 실행 조건은 {@link ExamReportStorageMysqlTest}와 같다 */
@EnabledIfEnvironmentVariable(named = "INKSIGHT_TEST_MYSQL_PORT", matches = "\\d+")
@SpringBootTest(properties = {
        "spring.datasource.hikari.connection-init-sql=select 1",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class ExamReportJudgeFlowMysqlTest extends ExamReportJudgeFlowContract {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        ExamReportStorageMysqlTest.database(registry);
    }
}
