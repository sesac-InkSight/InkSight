package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.InksightApplication;
import com.inksight.coding.CodingService;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.report.ReportService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** 앱을 실제로 껐다 켜서 보고서가 DB에서 다시 살아나는지, 켤 때 예전 JSON 보고서가 옮겨지는지 본다(#97) */
class ExamReportRestartTest {
    @TempDir Path dir;

    @Test
    void reportsSurviveARestartOnH2() {
        survives("--spring.datasource.url=jdbc:h2:file:" + dir.resolve("db/app").toString().replace('\\', '/') + ";MODE=MySQL");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "INKSIGHT_TEST_MYSQL_PORT", matches = "\\d+")
    void reportsSurviveARestartOnMysql() {
        survives(ExamReportStorageMysqlTest.appArguments());
    }

    private void survives(String... database) {
        long[] ids = new long[2];
        ExamDocument[] before = new ExamDocument[1];
        app(database, c -> {
            ExamService exams = c.getBean(ExamService.class);
            ReportService reports = c.getBean(ReportService.class);
            for (int i = 0; i < 2; i++) {
                ids[i] = exams.create(new CreateExamRequest("RS-" + System.nanoTime(), null, "2026-12-24")).getId();
                CodedExams.save(exams, ids[i], new ArrayList<>(List.of(
                        ExamReportTestSupport.response("I", "Wo Fo A P 1.0"),
                        ExamReportTestSupport.response("II", "Do Fu Bt"))));
                c.getBean(CodingService.class).confirmAll(ids[i]);
                reports.confirmSummary(ids[i]);
                reports.saveText(ids[i], "재시작 전에 수정한 본문");
                reports.confirm(ids[i]);
            }
            before[0] = exams.get(ids[0]);
            // 두 번째 검사는 #97 이전 모습으로 되돌린다: DB 행 없이 JSON에만 보고서가 있다
            ExamStorage storage = c.getBean(ExamStorage.class);
            ExamFile f = c.getBean(ExamFileRepository.class).findById(ids[1]).orElseThrow();
            ExamDocument doc = storage.read(f.getFileName());
            doc.setReport(exams.get(ids[1]).getReport());
            storage.write(f.getFileName(), doc);
            c.getBean(ExamReportStorage.class).save(f, null);
        });
        Object[] row = new Object[1];
        for (int start = 0; start < 2; start++) {
            boolean first = start == 0;
            app(database, c -> {
                ExamService exams = c.getBean(ExamService.class);
                assertThat(exams.get(ids[0])).isEqualTo(before[0]);
                ExamDocument moved = exams.get(ids[1]);
                assertThat(moved.getState()).isEqualTo(ExamState.COMPLETE);
                assertThat(moved.getReport()).isEqualTo(before[0].getReport());
                ExamFile f = c.getBean(ExamFileRepository.class).findById(ids[1]).orElseThrow();
                // 처음 켰을 때는 원본을 남기고, 다시 켜서 DB에 있는 것을 확인하면 지운다
                assertThat(c.getBean(ExamStorage.class).read(f.getFileName()).getReport() != null).isEqualTo(first);
                ExamReport r = c.getBean(ExamReportRepository.class).findByExamId(ids[1]).orElseThrow();
                assertThat(c.getBean(ExamReportRepository.class).count()).isEqualTo(2);
                if (first) {
                    row[0] = List.of(r.getId(), r.getUpdatedAt());
                } else {
                    assertThat(List.of(r.getId(), r.getUpdatedAt())).isEqualTo(row[0]);
                }
            });
        }
    }

    private void app(String[] database, Consumer<ConfigurableApplicationContext> work) {
        List<String> args = new ArrayList<>(List.of(database));
        args.add("--server.port=0");
        args.add("--inksight.storage-path=" + dir.resolve("store"));
        args.add("--inksight.ai.report-provider=dummy");
        try (ConfigurableApplicationContext c = new SpringApplicationBuilder(InksightApplication.class)
                .run(args.toArray(String[]::new))) {
            work.accept(c);
        }
    }
}
