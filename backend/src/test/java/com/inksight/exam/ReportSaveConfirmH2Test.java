package com.inksight.exam;

import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:reportsaveconfirm;MODE=MySQL;DB_CLOSE_DELAY=-1")
class ReportSaveConfirmH2Test extends ReportSaveConfirmContract {}
