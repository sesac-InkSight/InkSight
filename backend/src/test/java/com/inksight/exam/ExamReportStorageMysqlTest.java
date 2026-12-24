package com.inksight.exam;

import java.util.List;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 같은 시험을 실제 MySQL 8에서 돌린다. 버려도 되는 시험 전용 서버의 포트를 INKSIGHT_TEST_MYSQL_PORT로 줄 때만 실행한다
 * (root, 비밀번호 없음). 시험마다 새 DB를 만들며, 개발 DB가 있는 3306은 거부한다.
 */
@EnabledIfEnvironmentVariable(named = "INKSIGHT_TEST_MYSQL_PORT", matches = "\\d+")
@SpringBootTest(properties = {
        "spring.datasource.hikari.connection-init-sql=select 1", // test 프로필의 H2 전용 문장을 바꾼다
        "spring.jpa.hibernate.ddl-auto=validate" // 운영처럼 엔티티와 표가 맞는지 확인한다
})
class ExamReportStorageMysqlTest extends ExamReportDbContract {

    private static String newDatabase() {
        String port = System.getenv("INKSIGHT_TEST_MYSQL_PORT");
        if ("3306".equals(port)) {
            throw new IllegalStateException("3306은 개발 DB라 시험에 쓰지 않습니다.");
        }
        return "jdbc:mysql://127.0.0.1:" + port + "/exam_report_test_" + System.nanoTime()
                + "?createDatabaseIfNotExist=true&serverTimezone=Asia/Seoul&characterEncoding=UTF-8&allowPublicKeyRetrieval=true&useSSL=false";
    }

    /** 앱을 직접 켜는 시험용 실행 인자. 부를 때마다 새 DB를 가리킨다 */
    static String[] appArguments() {
        return new String[] {
                "--spring.datasource.url=" + newDatabase(), "--spring.datasource.username=root", "--spring.datasource.password=",
                "--spring.datasource.hikari.connection-init-sql=select 1", "--spring.jpa.hibernate.ddl-auto=validate"};
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        String url = newDatabase();
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> "root");
        registry.add("spring.datasource.password", () -> "");
    }

    @Override
    List<String> expectedColumns() {
        return List.of(
                "report_id | BIGINT | NOT NULL | default null | auto YES",
                "exam_id | BIGINT | NOT NULL | default null | auto NO",
                "ai_draft | LONGTEXT | NULL | default null | auto NO",
                "text | LONGTEXT | NULL | default null | auto NO",
                "basis | LONGTEXT | NULL | default null | auto NO",
                "confirmed | BIT | NOT NULL | default b'0' | auto NO",
                "ai_model | VARCHAR(60) | NULL | default null | auto NO",
                "prompt_version | VARCHAR(45) | NULL | default null | auto NO",
                "created_at | DATETIME(6) | NOT NULL | default CURRENT_TIMESTAMP(6) | auto NO",
                "updated_at | DATETIME(6) | NOT NULL | default CURRENT_TIMESTAMP(6) | auto NO");
    }

    @Override
    DriverManagerDataSource emptyDatabase() {
        return new DriverManagerDataSource(newDatabase(), "root", "");
    }
}
