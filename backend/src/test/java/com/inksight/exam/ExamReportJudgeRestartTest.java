package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.InksightApplication;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** 앱을 껐다 켜도 평가 이력(#97)이 그대로 읽히는지 본다 */
class ExamReportJudgeRestartTest {
    @TempDir Path dir;

    @Test
    void historySurvivesARestartOnH2() {
        survives("--spring.datasource.url=jdbc:h2:file:" + dir.resolve("db/app").toString().replace('\\', '/')
                + ";MODE=MySQL;WRITE_DELAY=0");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "INKSIGHT_TEST_MYSQL_PORT", matches = "\\d+")
    void historySurvivesARestartOnMysql() {
        survives(ExamReportStorageMysqlTest.appArguments());
    }

    private void survives(String... database) {
        long[] reportId = new long[1];
        app(database, c -> {
            long id = c.getBean(ExamService.class)
                    .create(new ExamDtos.CreateExamRequest("JR-1", null, "2026-12-24")).getId();
            ExamDocument.Report report = new ExamDocument.Report();
            report.setAiDraft("합성 초안");
            report.setBasis(Map.of("core / EA", "null"));
            report.setPromptVersion("v16");
            c.getBean(ExamReportStorage.class).save(c.getBean(ExamFileRepository.class).findById(id).orElseThrow(), report);
            reportId[0] = c.getBean(ExamReportRepository.class).findByExamId(id).orElseThrow().getId();
            for (ExamReportJudge.Status status : ExamReportJudge.Status.values()) {
                ExamReportJudge row = new ExamReportJudge();
                row.setReport(c.getBean(ExamReportRepository.class).findById(reportId[0]).orElseThrow());
                row.setEvaluatedContent("합성 초안");
                row.setContentHash("0".repeat(64));
                row.setStatus(status);
                row.setResult("{\"결과\":\"" + status + "\"}");
                row.setErrorMessage(status == ExamReportJudge.Status.FAILED ? "합성 오류" : null);
                c.getBean(ExamReportJudgeRepository.class).saveAndFlush(row);
            }
        });
        app(database, c -> {
            List<ExamReportJudge> rows = c.getBean(ExamReportJudgeRepository.class)
                    .findByReportIdOrderByCreatedAtDescIdDesc(reportId[0]);
            assertThat(rows).extracting(ExamReportJudge::getStatus)
                    .containsExactly(ExamReportJudge.Status.FAILED, ExamReportJudge.Status.SUCCEEDED);
            assertThat(rows).extracting(ExamReportJudge::getEvaluatedContent).containsOnly("합성 초안");
            assertThat(rows.get(0).getErrorMessage()).isEqualTo("합성 오류");
            assertThat(rows.get(1).getResult()).isEqualTo("{\"결과\":\"SUCCEEDED\"}");
        });
    }

    private void app(String[] database, Consumer<ConfigurableApplicationContext> work) {
        List<String> args = new ArrayList<>(List.of(database));
        args.add("--server.port=0");
        args.add("--inksight.storage-path=" + dir.resolve("store"));
        try (ConfigurableApplicationContext c = new SpringApplicationBuilder(InksightApplication.class)
                .run(args.toArray(String[]::new))) {
            work.accept(c);
        }
    }
}
