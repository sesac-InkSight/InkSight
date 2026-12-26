package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.InksightApplication;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 실제로 앱을 켜서 보는 보고서 이전(#97): 손상된 파일이 있어도 켜지고, 이전이 끝난 뒤에야 요청을 받고, 잃은 보고서를 복구한다 */
class ExamReportStartupTest {
    @TempDir Path dir;

    @Test
    void startsAndRecoversOnH2() throws Exception {
        startsAndRecovers("--spring.datasource.url=jdbc:h2:file:" + dir.resolve("db/app").toString().replace('\\', '/')
                + ";MODE=MySQL;WRITE_DELAY=0");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "INKSIGHT_TEST_MYSQL_PORT", matches = "\\d+")
    void startsAndRecoversOnMysql() throws Exception {
        startsAndRecovers(ExamReportStorageMysqlTest.appArguments());
    }

    private void startsAndRecovers(String... database) throws Exception {
        long[] ids = new long[4];
        app(database, null, c -> {
            for (int i = 0; i < ids.length; i++) {
                ids[i] = legacy(c, i);
            }
        });
        Files.write(dir.resolve("store/exams/ST0-" + ids[0] + ".json"), new byte[] {(byte) 0xff, 0, 1}); // 글자로 읽을 수 없는 파일
        Files.writeString(dir.resolve("store/exams/ST1-" + ids[1] + ".json"), "enc:v1:AAAA"); // 풀 수 없는 파일

        Probe probe = new Probe(ids[2]);
        app(database, probe, c -> {
            assertThat(probe.portClosed).as("이전 작업 전에는 포트가 열리지 않는다").isTrue();
            assertThat(probe.movedBeforePort).as("포트가 열리기 전에 이전이 끝난다").isTrue();
            assertThat(rows(c)).isEqualTo(2);
            c.getBean(JdbcTemplate.class).update("delete from exam_report where exam_id = ?", ids[2]); // H2가 커밋을 잃은 모습
        });
        app(database, null, c -> {
            assertThat(rows(c)).isEqualTo(2);
            assertThat(c.getBean(ExamReportStorage.class).find(ids[2]).orElseThrow().getText()).isEqualTo("합성 본문");
            ExamService exams = c.getBean(ExamService.class);
            for (int i : new int[] {2, 3}) { // 지운 보고서는 다시 켜도 돌아오지 않는다
                ExamDocument doc = exams.get(ids[i]);
                doc.setReport(null);
                exams.save(doc);
            }
        });
        app(database, null, c -> assertThat(rows(c)).isZero());
    }

    private static int rows(ConfigurableApplicationContext c) {
        return (int) c.getBean(ExamReportRepository.class).count();
    }

    private static long legacy(ConfigurableApplicationContext c, int i) {
        long id = c.getBean(ExamService.class).create(new ExamDtos.CreateExamRequest("ST" + i, null, "2026-12-24")).getId();
        c.getBean(JdbcTemplate.class).update("update exam set state = 'ENCODING' where exam_id = ?", id);
        String file = c.getBean(ExamFileRepository.class).findById(id).orElseThrow().getFileName();
        ExamDocument doc = c.getBean(ExamStorage.class).read(file);
        ExamDocument.Report r = new ExamDocument.Report();
        r.setText("합성 본문");
        doc.setReport(r);
        c.getBean(ExamStorage.class).write(file, doc);
        return id;
    }

    private void app(String[] database, Probe probe, Consumer<ConfigurableApplicationContext> work) throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        List<String> args = new ArrayList<>(List.of(database));
        args.add("--server.port=" + port);
        args.add("--inksight.storage-path=" + dir.resolve("store"));
        SpringApplicationBuilder app = new SpringApplicationBuilder(InksightApplication.class);
        if (probe != null) {
            app.initializers(c -> {
                probe.port = port;
                GenericApplicationContext g = (GenericApplicationContext) c;
                g.registerBean("before", SmartLifecycle.class, () -> probe.at(-1, () -> probe.portClosed = !open(port)));
                g.registerBean("after", SmartLifecycle.class, () -> probe.at(1, () -> probe.movedBeforePort = !open(port)
                        && c.getBean(ExamReportStorage.class).find(probe.examId).isPresent()));
            });
        }
        try (ConfigurableApplicationContext c = app.run(args.toArray(String[]::new))) {
            assertThat(open(port)).isTrue();
            work.accept(c);
        }
    }

    private static boolean open(int port) {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
            return true;
        } catch (ConnectException e) {
            return false;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** 이전 작업(phase 0) 바로 앞뒤에서 포트와 DB를 본다 */
    private static class Probe {
        final long examId;
        int port;
        boolean portClosed;
        boolean movedBeforePort;

        Probe(long examId) {
            this.examId = examId;
        }

        SmartLifecycle at(int phase, Runnable check) {
            return new SmartLifecycle() {
                private boolean running;

                @Override
                public int getPhase() {
                    return phase;
                }

                @Override
                public void start() {
                    running = true;
                    check.run();
                }

                @Override
                public void stop() {
                    running = false;
                }

                @Override
                public boolean isRunning() {
                    return running;
                }
            };
        }
    }

    /** 이 옵션이 없으면 강제 종료 때 H2가 커밋한 보고서를 잃거나 DB 파일이 열리지 않을 수 있다 */
    @Test
    void theDevelopmentDatabaseWritesEveryCommitAtOnce() throws Exception {
        assertThat(new YamlPropertySourceLoader().load("app", new ClassPathResource("application.yml")).stream()
                .map(p -> p.getProperty("spring.datasource.url")).filter(u -> u != null && u.toString().startsWith("jdbc:h2:file:")))
                .isNotEmpty().allSatisfy(u -> assertThat(u.toString()).contains("WRITE_DELAY=0"));
    }

    @Test
    void migrationsApplyInOrderOnH2() {
        appliesInOrder(new DriverManagerDataSource("jdbc:h2:mem:order" + System.nanoTime()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=USER", "sa", ""));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "INKSIGHT_TEST_MYSQL_PORT", matches = "\\d+")
    void migrationsApplyInOrderOnMysql() {
        appliesInOrder(new DriverManagerDataSource(
                ExamReportStorageMysqlTest.appArguments()[0].substring("--spring.datasource.url=".length()), "root", ""));
    }

    /** 기존 DB(V10까지)에 V11, V12를 차례로 적용하고, 회원을 지우면 보고서와 평가까지 함께 지워지는지 본다 */
    private static void appliesInOrder(DriverManagerDataSource db) {
        JdbcTemplate jdbc = new JdbcTemplate(db);
        Flyway.configure().dataSource(db).locations("classpath:db/migration").target("10").load().migrate();
        jdbc.update("insert into user (email, password) values ('a@example.test', 'x')");
        jdbc.update("insert into exam (user_id, client_code, exam_date) select user_id, 'C', '2026-12-24' from user");
        for (String v : new String[] {"11", "12"}) {
            Flyway.configure().dataSource(db).locations("classpath:db/migration").target(v).load().migrate();
            assertThat(jdbc.queryForObject("select count(*) from exam", Integer.class)).isEqualTo(1);
        }
        assertThat(java.util.Arrays.stream(Flyway.configure().dataSource(db).locations("classpath:db/migration").load().info().applied())
                .map(m -> m.getVersion().getVersion()).toList()).endsWith("10", "11", "12");
        jdbc.update("insert into exam_report (exam_id) select exam_id from exam");
        jdbc.update("insert into exam_report_judge (report_id, evaluated_content, content_hash, status)"
                + " select report_id, 'x', 'h', 'FAILED' from exam_report");
        jdbc.update("delete from user");
        assertThat(jdbc.queryForObject("select (select count(*) from exam) + (select count(*) from exam_report)"
                + " + (select count(*) from exam_report_judge)", Integer.class)).isZero();
    }
}
