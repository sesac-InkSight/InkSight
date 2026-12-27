package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inksight.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 예전 JSON 보고서를 DB로 옮기는 ExamReportMigration(#97). 옮긴 원본은 파일에 표시만 하고 남겨 두었다가, 다음에 켰을 때 DB에 있는 것을
 * 확인하고 지운다. 여기서 migrate()를 한 번 더 부르는 것이 "다음에 켰을 때"다(실제 재시작은 ExamReportStartupTest)
 */
abstract class ExamReportMigrationContract extends ExamReportTestSupport {
    @Autowired ExamReportMigration migration;
    @Autowired PlatformTransactionManager transactions;
    /** 이 시험이 만든 내담자 코드 */
    private final List<String> started = new ArrayList<>();

    private static ExamDocument.Report legacyReport() {
        ExamDocument.Report r = new ExamDocument.Report();
        r.setAiDraft(DRAFT);
        r.setText("예전에 수정한 본문");
        r.setBasis(basis());
        r.setConfirmed(true);
        r.setAiModel("gpt-6.1-terra");
        r.setPromptVersion("report-v14");
        return r;
    }

    /** #97 이전 버전이 남긴 모습: 상태와 부호는 DB에, 요약표와 보고서는 JSON 파일에 있다 */
    private long legacy(ExamState state, ExamDocument.Report report) throws Exception {
        long id = summaryExam();
        started.add(files.findById(id).orElseThrow().getClientCode());
        jdbc.update("update exam set state = ? where exam_id = ?", state.name(), id);
        ExamDocument doc = storage.read(fileName(id));
        doc.setState(state);
        doc.getSummary().setNote("요약표 메모");
        doc.setReport(report);
        storage.write(fileName(id), doc);
        Mockito.clearInvocations(storage);
        return id;
    }

    private void migrate() {
        migration.migrateAll();
    }

    private static JsonNode without(JsonNode json, String... names) {
        ObjectNode copy = (ObjectNode) json.deepCopy();
        for (String n : names) {
            copy.remove(n);
        }
        return copy;
    }

    // ---------- 옮기기 ----------

    @ParameterizedTest
    @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
    void movesEveryFieldAndKeepsTheRest(ExamState state) throws Exception {
        long id = legacy(state, legacyReport());
        JsonNode before = fileJson(id);
        Map<String, Object> exam = jdbc.queryForMap("select * from exam where exam_id = ?", id);
        List<Map<String, Object>> codings = jdbc.queryForList("select * from exam_coding where exam_id = ?", id);
        List<Map<String, Object>> summary = jdbc.queryForList("select * from exam_summary where exam_id = ?", id);

        migrate();

        assertThat(reports.find(id).orElseThrow()).usingRecursiveComparison().isEqualTo(legacyReport());
        assertThat(reports.find(id).orElseThrow().getBasis()).containsExactlyEntriesOf(basis());
        assertThat(raw(id)).startsWith("enc:v1:");
        assertThat(without(fileJson(id), "reportInDb")).isEqualTo(before); // 원본과 수정 시각이 그대로 남는다
        assertThat(fileJson(id).has("reportInDb")).isTrue();
        assertThat(jdbc.queryForMap("select * from exam where exam_id = ?", id)).isEqualTo(exam);
        assertThat(jdbc.queryForList("select * from exam_coding where exam_id = ?", id)).isEqualTo(codings);
        assertThat(jdbc.queryForList("select * from exam_summary where exam_id = ?", id)).isEqualTo(summary);
        JsonNode api = analysis(id);
        assertThat(api.get("report").get("text").asString()).isEqualTo("예전에 수정한 본문");
        assertThat(api.get("summary").get("note").asString()).isEqualTo("요약표 메모");
        assertThat(api.has("reportInDb") || api.has("loadedReportId")).isFalse();

        migrate();
        assertThat(fileJson(id).get("report").isNull()).isTrue();
        assertThat(without(fileJson(id), "report")).isEqualTo(without(before, "report"));
        assertThat(reports.find(id).orElseThrow()).usingRecursiveComparison().isEqualTo(legacyReport());
    }

    @Test
    void migratedReportCanBeUsedLikeANewOne() throws Exception {
        long id = legacy(ExamState.COMPLETE, legacyReport());
        migrate();
        ok("POST", "/api/exams/" + id + "/report/reopen", null);
        ok("PUT", "/api/exams/" + id + "/report", Map.of("text", "이전 뒤 수정"));
        ok("POST", "/api/exams/" + id + "/report/confirm", null);
        assertThat(reports.find(id).orElseThrow().getText()).isEqualTo("이전 뒤 수정");
        assertThat(reports.find(id).orElseThrow().getAiDraft()).isEqualTo(DRAFT);
    }

    @Test
    void sparseAndPlainTextLegacyFilesAreMoved() throws Exception {
        ExamDocument.Report sparse = new ExamDocument.Report(); // 모델·버전·근거가 없던 시절
        sparse.setText("본문만 있음");
        sparse.setBasis(null);
        long id = legacy(ExamState.REPORT, sparse);
        Files.writeString(storage.pathOf(fileName(id)), crypto.decrypt(raw(id)), StandardCharsets.UTF_8); // 암호화 전 파일
        migrate();
        ExamDocument.Report r = reports.find(id).orElseThrow();
        assertThat(r.getText()).isEqualTo("본문만 있음");
        assertThat(r.getAiDraft()).isNull();
        assertThat(r.getBasis()).isEmpty();
        assertThat(raw(id)).startsWith("enc:v1:");
    }

    @Test
    void examsWithoutAReportOrAFileAreLeftAlone() throws Exception {
        long none = summaryExam();
        String before = raw(none);
        long missing = legacy(ExamState.REPORT, legacyReport());
        Files.delete(storage.pathOf(fileName(missing)));
        Mockito.clearInvocations(storage);
        migrate();
        assertThat(raw(none)).isEqualTo(before);
        assertThat(count(none) + count(missing)).isZero();
        Mockito.verify(storage, Mockito.never()).write(Mockito.anyString(), Mockito.any());
    }

    // ---------- 다시 실행 ----------

    @Test
    void runningAgainDoesNothing() throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        migrate();
        Map<String, Object> row = row(id);
        migrate(); // 원본 정리
        assertThat(row(id)).isEqualTo(row);
        String file = raw(id);
        migrate();
        migrate();
        assertThat(count(id)).isEqualTo(1);
        assertThat(row(id)).isEqualTo(row);
        assertThat(raw(id)).isEqualTo(file);
    }

    @Test
    void anExistingDatabaseReportIsNotOverwritten() throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        ExamDocument.Report newer = legacyReport();
        newer.setText("DB의 새 본문");
        newer.setConfirmed(false);
        reports.save(files.findById(id).orElseThrow(), newer);
        Map<String, Object> row = row(id);
        String file = raw(id);
        migrate();
        assertThat(row(id)).isEqualTo(row);
        assertThat(reports.find(id).orElseThrow().getText()).isEqualTo("DB의 새 본문");
        assertThat(raw(id)).as("어느 쪽이 맞는지 모르므로 둘 다 남긴다").isEqualTo(file);
        assertThat(status("PUT", "/api/exams/" + id + "/report", Map.of("text", "덮어쓰기"))).isEqualTo(409);
        assertThat(status("POST", "/api/exams/" + id + "/summary/reopen", null)).isEqualTo(409);
        assertThat(row(id)).isEqualTo(row);
        assertThat(raw(id)).isEqualTo(file);
    }

    // ---------- 실패 ----------

    @Test
    void theFileIsMarkedOnlyAfterTheCommit() throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        boolean[] seen = new boolean[1];
        Mockito.doAnswer(inv -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(count(id)).isEqualTo(1); // 다른 연결에서도 보인다 = 이미 커밋됨
            seen[0] = true;
            return inv.callRealMethod();
        }).when(storage).markReportInDb(Mockito.anyString(), Mockito.anyString());
        migrate();
        assertThat(seen[0]).isTrue();
    }

    @Test
    void databaseErrorKeepsTheJsonReport() throws Exception {
        ExamDocument.Report bad = legacyReport();
        bad.setAiModel("m".repeat(61)); // 실제 DB 길이 오류
        long id = legacy(ExamState.REPORT, bad);
        String before = raw(id);
        migrate();
        assertThat(raw(id)).isEqualTo(before);
        assertThat(count(id)).isZero();
        Mockito.verify(storage, Mockito.never()).write(Mockito.anyString(), Mockito.any());
    }

    @Test
    void commitFailureKeepsTheJsonReportAndTheNextRunFinishes() throws Exception {
        long id = legacy(ExamState.COMPLETE, legacyReport());
        String before = raw(id);
        PlatformTransactionManager broken = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition d) {
                return transactions.getTransaction(d);
            }

            @Override
            public void commit(TransactionStatus s) {
                transactions.rollback(s);
                throw new TransactionSystemException("시험용 커밋 실패");
            }

            @Override
            public void rollback(TransactionStatus s) {
                transactions.rollback(s);
            }
        };
        new ExamReportMigration(files, storage, reports, broken).migrateAll();
        assertThat(raw(id)).isEqualTo(before);
        assertThat(count(id)).isZero();
        migrate();
        assertThat(reports.find(id).orElseThrow()).usingRecursiveComparison().isEqualTo(legacyReport());
    }

    @Test
    void failedMarkingIsFinishedByTheNextRun() throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        String before = raw(id);
        Mockito.doThrow(new java.io.UncheckedIOException(new java.io.IOException("시험용 쓰기 실패")))
                .when(storage).markReportInDb(Mockito.anyString(), Mockito.anyString());
        migrate();
        healStorage();
        assertThat(raw(id)).isEqualTo(before); // JSON 원본도 DB 행도 있다
        Map<String, Object> row = row(id);
        Files.writeString(storage.pathOf(fileName(id) + ".tmp"), "쓰다 만 파일");

        migrate();
        assertThat(count(id)).isEqualTo(1);
        assertThat(row(id)).isEqualTo(row);
        assertThat(fileJson(id).get("report").isNull()).isTrue();
        assertThat(storage.exists(fileName(id) + ".tmp")).isFalse();
    }

    @Test
    void failedCleanupKeepsTheOriginalAndIsFinishedLater() throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        migrate();
        String marked = raw(id);
        Mockito.doThrow(new java.io.UncheckedIOException(new java.io.IOException("시험용 쓰기 실패")))
                .when(storage).dropMigratedReport(Mockito.anyString());
        migrate();
        healStorage();
        assertThat(raw(id)).isEqualTo(marked);
        migrate();
        assertThat(fileJson(id).get("report").isNull()).isTrue();
        assertThat(count(id)).isEqualTo(1);
    }

    @Test
    void examsMovedBeforeAFailureStayMoved() throws Exception {
        long first = legacy(ExamState.REPORT, legacyReport());
        ExamDocument.Report bad = legacyReport();
        bad.setPromptVersion("v".repeat(46));
        long second = legacy(ExamState.REPORT, bad);
        long third = legacy(ExamState.REPORT, legacyReport());
        migrate();
        assertThat(count(first)).isEqualTo(1);
        assertThat(fileJson(second).get("report").get("text").asString()).isEqualTo("예전에 수정한 본문");
        assertThat(count(second)).isZero();
        assertThat(count(third)).isEqualTo(1);
    }

    /** 보고서가 있는 채로 부호를 다시 고치던 검사(ENCODING)는 정상이다. 그 밖의 어긋난 상태에서도 보고서는 옮긴다 */
    @ParameterizedTest
    @EnumSource(value = ExamState.class, names = {"WRITING", "EXAMINATION", "ENCODING", "SUMMARY"})
    void reportsInEarlierStatesAreMovedToo(ExamState state) throws Exception {
        long id = legacy(state, legacyReport());
        JsonNode before = fileJson(id);
        migrate();
        assertThat(reports.find(id).orElseThrow()).usingRecursiveComparison().isEqualTo(legacyReport());
        assertThat(without(fileJson(id), "reportInDb")).isEqualTo(before);
        assertThat(state(id)).isEqualTo(state);
    }

    @ParameterizedTest
    @ValueSource(strings = {"enc:v1:AAAA", "enc:v1:%%%", "", "{\"report\":", "[]", "\u0000\u0000"})
    void aBrokenFileDoesNotStopTheOthers(String content) throws Exception {
        long broken = legacy(ExamState.REPORT, legacyReport());
        long good = legacy(ExamState.REPORT, legacyReport());
        Files.writeString(storage.pathOf(fileName(broken)), content, StandardCharsets.UTF_8);
        migrate();
        assertThat(count(good)).isEqualTo(1);
        assertThat(count(broken)).isZero();
        assertThat(raw(broken)).isEqualTo(content);
    }

    @Test
    void unknownFieldsSurvive() throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        ObjectNode json = (ObjectNode) fileJson(id);
        ((ObjectNode) json.get("summary")).putObject("values").put("R", 17).put("Lambda", 0.57);
        json.put("oldMemo", "옛 필드").put("updatedAt", "2026-12-01T09:00:00");
        Files.writeString(storage.pathOf(fileName(id)), crypto.encrypt(JSON.writeValueAsString(json)), StandardCharsets.UTF_8);
        migrate();
        migrate();
        assertThat(without(fileJson(id), "report")).isEqualTo(without(json, "report"));
    }

    // ---------- 커밋한 뒤 DB가 보고서를 잃었을 때(H2 강제 종료) ----------

    @Test
    void aReportLostByTheDatabaseIsRestored() throws Exception {
        long id = legacy(ExamState.COMPLETE, legacyReport());
        migrate();
        jdbc.update("delete from exam_report where exam_id = ?", id); // 커밋이 사라진 모습
        migrate();
        assertThat(reports.find(id).orElseThrow()).usingRecursiveComparison().isEqualTo(legacyReport());
        migrate();
        assertThat(fileJson(id).get("report").isNull()).isTrue();
    }

    /** 다시 켜기 전에 고친 보고서: DB가 온전하든 잃었든 마지막으로 저장한 것이 남는다 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void editsBeforeTheRestartAreHandled(boolean lost) throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        migrate();
        ok("PUT", "/api/exams/" + id + "/report", Map.of("text", "옮긴 뒤 고친 본문"));
        ok("PATCH", "/api/exams/" + id + "/client-name", Map.of("clientName", "새이름"));
        assertThat(fileJson(id).get("report").get("text").asString()).isEqualTo("옮긴 뒤 고친 본문");
        if (lost) {
            jdbc.update("delete from exam_report where exam_id = ?", id);
        }
        migrate();
        assertThat(reports.find(id).orElseThrow().getText()).isEqualTo("옮긴 뒤 고친 본문");
        migrate();
        assertThat(fileJson(id).get("report").isNull()).isTrue();
        assertThat(count(id)).isEqualTo(1);
    }

    // ---------- 지운 보고서는 되살아나지 않는다 ----------

    @ParameterizedTest
    @ValueSource(strings = {"/summary/reopen", "/record/reopen"})
    void aDeletedReportDoesNotComeBack(String action) throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        migrate();
        ok("POST", "/api/exams/" + id + action, null);
        assertThat(fileJson(id).get("report").isNull()).isTrue();
        assertThat(fileJson(id).has("reportInDb")).isFalse();
        migrate();
        migrate();
        assertThat(count(id)).isZero();
        assertThat(analysis(id).get("report").isNull()).isTrue();
    }

    @Test
    void aFailedDeleteKeepsTheReportAndTheOriginal() throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        migrate();
        String file = raw(id);
        failCommitAfterFileWrite();
        assertThat(status("POST", "/api/exams/" + id + "/summary/reopen", null)).isEqualTo(500);
        healStorage();
        assertThat(raw(id)).isEqualTo(file);
        assertThat(count(id)).isEqualTo(1);
        failFileWrites();
        assertThat(status("POST", "/api/exams/" + id + "/summary/reopen", null)).isEqualTo(500);
        healStorage();
        assertThat(raw(id)).isEqualTo(file);
        assertThat(count(id)).isEqualTo(1);
    }

    /** 다른 탭이 보고서를 지운 뒤 도착한 저장이 보고서를 되살리면 안 된다 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aStaleSaveDoesNotBringTheReportBack(boolean migrated) throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        if (migrated) {
            migrate();
        }
        ExamDocument stale = exams.get(id);
        migrate();
        ok("POST", "/api/exams/" + id + "/summary/reopen", null);
        assertThatThrownBy(() -> exams.save(stale)).isInstanceOf(ApiException.class);
        assertThat(count(id)).isZero();
        assertThat(state(id)).isEqualTo(ExamState.SUMMARY);
        assertThat(fileJson(id).get("report").isNull()).isTrue();
    }

    // ---------- 파일을 바꾼 뒤 커밋 전에 꺼지거나, 되돌리기가 실행되지 않거나 실패할 때 ----------

    /** 파일은 이미 바뀌었는데 DB는 커밋되지 않고, 파일을 되돌리지도 못한다. 커밋 전 강제 종료와 같은 상태가 남는다 */
    private void failCommitAndRestore(boolean restoreThrows) {
        failCommitAfterFileWrite();
        if (restoreThrows) {
            Mockito.doThrow(new java.io.UncheckedIOException(new java.io.IOException("시험용 되돌리기 실패")))
                    .when(storage).restore(Mockito.anyString(), Mockito.anyString(), Mockito.anyString());
        } else {
            Mockito.doNothing().when(storage).restore(Mockito.anyString(), Mockito.anyString(), Mockito.anyString());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "true,false,PUT /report", "true,true,PUT /report", "false,false,PUT /report", "false,true,PUT /report",
            "true,false,POST /report/confirm", "false,false,POST /report/confirm",
            "true,false,POST /summary/reopen", "true,true,POST /summary/reopen", "true,false,POST /record/reopen",
            "true,false,POST /coding/reopen", "false,false,POST /coding/reopen"})
    void theReportSurvivesWhenTheFileIsNotRolledBack(boolean migrated, boolean restoreThrows, String action) throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        if (migrated) {
            migrate();
        }
        String[] a = action.split(" ");
        Object body = a[0].equals("PUT") ? Map.of("text", "커밋되지 않은 수정") : null;
        failCommitAndRestore(restoreThrows);
        assertThat(status(a[0], "/api/exams/" + id + a[1], body)).isEqualTo(500);
        healStorage();
        for (int restart = 0; restart < 2; restart++) {
            migrate();
            assertThat(reports.find(id).orElseThrow()).usingRecursiveComparison().isEqualTo(legacyReport());
            assertThat(state(id)).isEqualTo(ExamState.REPORT);
            assertThat(analysis(id).get("report").get("text").asString()).isEqualTo("예전에 수정한 본문");
        }
        assertThat(fileJson(id).get("report").isNull()).isTrue();
        assertThat(status(a[0], "/api/exams/" + id + a[1], body)).as("다시 시도하면 된다").isEqualTo(200);
    }

    /** 옮긴 뒤 고친 보고서까지 DB가 잃으면, 옮길 때의 옛 보고서가 아니라 마지막으로 저장한 보고서가 돌아와야 한다 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theLatestSavedReportIsRestoredWhenTheDatabaseLosesIt(boolean migrated) throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        if (migrated) {
            migrate();
        }
        ok("PUT", "/api/exams/" + id + "/report", Map.of("text", "첫 번째 수정"));
        ok("PUT", "/api/exams/" + id + "/report", Map.of("text", "마지막 수정"));
        assertThat(raw(id)).startsWith("enc:v1:");
        jdbc.update("delete from exam_report where exam_id = ?", id);
        migrate();
        assertThat(reports.find(id).orElseThrow().getText()).isEqualTo("마지막 수정");
        assertThat(reports.find(id).orElseThrow().getAiDraft()).isEqualTo(DRAFT);
        migrate();
        assertThat(fileJson(id).get("report").isNull()).isTrue();
        assertThat(reports.find(id).orElseThrow().getText()).isEqualTo("마지막 수정");
    }

    /** 한 트랜잭션에서 여러 번 저장한 뒤 롤백되면 파일은 중간이 아니라 맨 처음으로 돌아간다 */
    @ParameterizedTest
    @CsvSource({"true,false", "true,true", "false,false"})
    void rollingBackSeveralSavesRestoresTheFirstFile(boolean migrated, boolean deleteLast) throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        if (migrated) {
            migrate();
        }
        String file = raw(id);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            for (int i = 1; i <= 3; i++) {
                ExamDocument doc = exams.get(id);
                doc.getSummary().setNote("롤백될 메모 " + i);
                doc.getReport().setText("롤백될 본문 " + i);
                if (deleteLast && i == 3) {
                    doc.setReport(null);
                }
                exams.save(doc);
            }
            tx.setRollbackOnly();
        });
        assertThat(raw(id)).isEqualTo(file);
        migrate();
        assertThat(reports.find(id).orElseThrow()).usingRecursiveComparison().isEqualTo(legacyReport());
        assertThat(analysis(id).get("summary").get("note").asString()).isEqualTo("요약표 메모");
    }

    /** 옮기지 못한 보고서를 읽어 둔 오래된 요청이, 그사이 저장되거나 새로 만들어진 보고서를 덮어쓰면 안 된다 */
    @ParameterizedTest
    @ValueSource(strings = {"edited", "recreated"})
    void aStaleRequestReadBeforeTheMoveDoesNotOverwrite(String change) throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        ExamDocument stale = exams.get(id);
        stale.getReport().setText("오래된 요청의 본문");
        ok("PUT", "/api/exams/" + id + "/report", Map.of("text", "먼저 저장한 본문"));
        if (change.equals("recreated")) {
            ok("POST", "/api/exams/" + id + "/summary/reopen", null);
            ok("POST", "/api/exams/" + id + "/summary/confirm", null);
        }
        ExamDocument.Report before = reports.find(id).orElseThrow();
        assertThatThrownBy(() -> exams.save(stale)).isInstanceOf(ApiException.class);
        assertThat(reports.find(id).orElseThrow()).usingRecursiveComparison().isEqualTo(before);
        migrate();
        migrate();
        assertThat(reports.find(id).orElseThrow()).usingRecursiveComparison().isEqualTo(before);
    }

    /** 지우고 다시 만든 뒤에는, 오래된 저장이 오거나 DB가 새 보고서를 잃어도 예전 보고서가 돌아오지 않는다 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anOldReportDoesNotComeBackAfterRecreation(boolean lost) throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        migrate();
        ExamDocument stale = exams.get(id);
        ok("POST", "/api/exams/" + id + "/summary/reopen", null);
        ok("POST", "/api/exams/" + id + "/summary/confirm", null);
        assertThatThrownBy(() -> exams.save(stale)).isInstanceOf(ApiException.class);
        if (lost) {
            jdbc.update("delete from exam_report where exam_id = ?", id);
        }
        migrate();
        migrate();
        assertThat(count(id)).isEqualTo(lost ? 0 : 1);
        if (!lost) {
            assertThat(reports.find(id).orElseThrow().getText()).isEqualTo(DRAFT);
        }
        assertThat(fileJson(id).get("report").isNull()).isTrue();
    }

    // ---------- 옮기지 못한 검사 ----------

    @Test
    void anExamThatCannotBeMovedIsReadableButNotChangeable() throws Exception {
        ExamDocument.Report bad = legacyReport();
        bad.setAiModel("m".repeat(61));
        bad.setConfirmed(false);
        long id = legacy(ExamState.REPORT, bad);
        String file = raw(id);
        migrate();
        assertThat(analysis(id).get("report").get("text").asString()).isEqualTo("예전에 수정한 본문");
        assertThat(status("PUT", "/api/exams/" + id + "/report", Map.of("text", "고침"))).isEqualTo(409);
        assertThat(status("POST", "/api/exams/" + id + "/report/confirm", null)).isEqualTo(409);
        assertThat(status("POST", "/api/exams/" + id + "/summary/reopen", null)).isEqualTo(409);
        assertThat(status("POST", "/api/exams/" + id + "/record/reopen", null)).isEqualTo(409);
        assertThat(raw(id)).isEqualTo(file);
        assertThat(state(id)).isEqualTo(ExamState.REPORT);
        String name = fileName(id);
        assertThat(status("DELETE", "/api/exams/" + id, null)).as("검사 자체는 지울 수 있다").isBetween(200, 204);
        assertThat(status("DELETE", "/api/trash/" + id, null)).isEqualTo(204);
        assertThat(storage.exists(name)).isFalse();
    }

    /** 이전 작업이 이 검사에 닿기 전에 저장이 와도 보고서를 잃지 않는다 */
    @Test
    void aSaveBeforeTheMigrationKeepsTheReport() throws Exception {
        long id = legacy(ExamState.COMPLETE, legacyReport());
        ok("POST", "/api/exams/" + id + "/coding/reopen", null);
        assertThat(reports.find(id).orElseThrow().getText()).isEqualTo("예전에 수정한 본문");
        migrate();
        migrate();
        assertThat(reports.find(id).orElseThrow().getText()).isEqualTo("예전에 수정한 본문");
        assertThat(fileJson(id).get("report").isNull()).isTrue();
    }

    // ---------- 이름 변경·삭제·탈퇴 ----------

    @Test
    void renameRollbackKeepsTheOriginalFile() throws Exception {
        long id = legacy(ExamState.REPORT, legacyReport());
        migrate();
        String name = fileName(id);
        String file = raw(id);
        failCommitAfterFileWrite();
        assertThat(status("PATCH", "/api/exams/" + id + "/client-name", Map.of("clientName", "바뀐이름"))).isEqualTo(500);
        healStorage();
        assertThat(fileName(id)).isEqualTo(name);
        assertThat(raw(id)).isEqualTo(file);
        assertThat(filesOf(id)).containsExactly(name);
    }

    @Test
    void deletingOrWithdrawingLeavesNoCopyOfTheReport() throws Exception {
        long deleted = legacy(ExamState.REPORT, legacyReport());
        long renamed = legacy(ExamState.REPORT, legacyReport());
        long unmoved = legacy(ExamState.REPORT, legacyReport());
        migrate();
        ok("PATCH", "/api/exams/" + renamed + "/client-name", Map.of("clientName", "바뀐이름"));
        Files.writeString(storage.pathOf(fileName(unmoved) + ".tmp"), "쓰다 만 파일");
        assertThat(status("DELETE", "/api/exams/" + deleted, null)).isBetween(200, 204);
        assertThat(status("DELETE", "/api/trash/" + deleted, null)).isEqualTo(204);
        assertThat(filesOf(deleted)).isEmpty();
        assertThat(call(owner, "DELETE", "/api/account/withdraw", Map.of("password", "test1234")).getStatus()).isEqualTo(200);
        assertThat(filesOf(renamed)).isEmpty();
        assertThat(filesOf(unmoved)).isEmpty();
        assertThat(count(deleted) + count(renamed) + count(unmoved)).isZero();
        migrate();
        assertThat(jdbc.queryForObject("select count(*) from exam_report", Integer.class)).isZero();
    }

    /** 저장·되돌리기·이름 변경·삭제(또는 탈퇴)가 한꺼번에 와도 파일이 깨지거나 주인 없는 파일이 남지 않는다 */
    @ParameterizedTest
    @ValueSource(strings = {"none", "delete", "withdraw"})
    void concurrentRequestsStayConsistent(String end) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            for (int i = 0; i < 8; i++) {
                if (end.equals("withdraw")) {
                    owner = signUp();
                }
                String who = owner;
                long id = legacy(ExamState.REPORT, legacyReport());
                migrate();
                String path = "/api/exams/" + id;
                List<Callable<Integer>> jobs = new ArrayList<>(List.of(
                        () -> call(who, "PUT", path + "/report", Map.of("text", "동시 저장")).getStatus(),
                        () -> call(who, "PUT", path + "/report", Map.of("text", "동시 저장 2")).getStatus(),
                        () -> call(who, "PATCH", path + "/client-name", Map.of("clientName", "이름")).getStatus(),
                        () -> call(who, "POST", path + "/summary/reopen", null).getStatus()));
                if (end.equals("delete")) {
                    jobs.add(() -> call(who, "DELETE", path, null).getStatus());
                } else if (end.equals("withdraw")) {
                    jobs.add(() -> call(who, "DELETE", "/api/account/withdraw", Map.of("password", "test1234")).getStatus());
                }
                List<Integer> codes = new ArrayList<>();
                for (Future<Integer> f : pool.invokeAll(jobs)) {
                    codes.add(f.get());
                }
                if (end.equals("delete")) {
                    assertThat(call(who, "DELETE", "/api/trash/" + id, null).getStatus()).isEqualTo(204);
                }
                if (files.existsById(id)) {
                    assertThat(filesOf(id)).as("응답 " + codes).containsExactly(fileName(id));
                    ExamDocument doc = exams.get(id);
                    assertThat(doc.getReport() == null).as("응답 " + codes).isEqualTo(doc.getState() == ExamState.SUMMARY);
                    if (codes.get(3) == 200) {
                        assertThat(doc.getState()).as("지운 보고서가 되살아났다 " + codes).isEqualTo(ExamState.SUMMARY);
                    }
                } else {
                    assertThat(filesOf(id)).as("응답 " + codes).isEmpty();
                }
                if (!end.equals("none")) {
                    assertThat(codes.getLast()).isBetween(200, 204);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** 검사 폴더에 있는 이 검사의 모든 파일(임시 파일 포함) */
    private List<String> filesOf(long id) throws Exception {
        try (var all = Files.list(storage.pathOf("x").getParent())) {
            // 저장 폴더는 다른 시험과 같이 쓰므로 이 시험이 만든 내담자 코드(IT-)만 본다
            return all.map(f -> f.getFileName().toString())
                    .filter(n -> n.contains("IT-") && (n.endsWith("-" + id + ".json") || n.endsWith("-" + id + ".json.tmp")))
                    .filter(n -> started.stream().anyMatch(n::contains)).sorted().toList();
        }
    }
}
