package com.inksight.exam;

import java.util.List;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 보고서 DB 저장(#97)을 메모리 H2에서 시험한다 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:examreport;MODE=MySQL")
class ExamReportStorageTest extends ExamReportDbContract {

    @Override
    List<String> expectedColumns() {
        // H2는 LONGTEXT를 길이가 아주 긴 VARCHAR로 만든다
        return List.of(
                "report_id | BIGINT | NOT NULL | default null | auto YES",
                "exam_id | BIGINT | NOT NULL | default null | auto NO",
                "ai_draft | CHARACTER VARYING(1000000000) | NULL | default null | auto NO",
                "text | CHARACTER VARYING(1000000000) | NULL | default null | auto NO",
                "basis | CHARACTER VARYING(1000000000) | NULL | default null | auto NO",
                "confirmed | BOOLEAN | NOT NULL | default 0 | auto NO",
                "ai_model | CHARACTER VARYING(60) | NULL | default null | auto NO",
                "prompt_version | CHARACTER VARYING(45) | NULL | default null | auto NO",
                "created_at | TIMESTAMP(6) | NOT NULL | default CURRENT_TIMESTAMP(6) | auto NO",
                "updated_at | TIMESTAMP(6) | NOT NULL | default CURRENT_TIMESTAMP(6) | auto NO");
    }

    @Override
    DriverManagerDataSource emptyDatabase() {
        return new DriverManagerDataSource(
                "jdbc:h2:mem:v11-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=USER", "sa", "");
    }
}
