package com.inksight.exam;

import org.springframework.boot.test.context.SpringBootTest;

/** 보고서 API 흐름(#97)을 메모리 H2에서 시험한다 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:examreportflow;MODE=MySQL;DB_CLOSE_DELAY=-1")
class ExamReportFlowTest extends ExamReportFlowContract {
}
