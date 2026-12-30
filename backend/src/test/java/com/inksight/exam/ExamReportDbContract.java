package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** exam_report(#97)가 H2와 MySQL에서 똑같이 지켜야 하는 것. DB마다 다른 자료형 이름만 하위 클래스가 정한다 */
abstract class ExamReportDbContract {
    private static final String INSERT = "insert into exam_report (exam_id) values (?)";

    @Autowired ExamTrashService trash;
    @Autowired ExamService exams;
    @Autowired ExamFileRepository files;
    @Autowired ExamReportStorage reports;
    @Autowired ExamReportRepository repository;
    @Autowired JdbcTemplate jdbc;
    @Autowired Flyway flyway;
    @Autowired PlatformTransactionManager transactions;

    /** "칸 이름 | 자료형(길이) | null 허용 | 기본값 | 자동 증가" */
    abstract List<String> expectedColumns();

    /** 마이그레이션 비교에 쓸 빈 DB */
    abstract DriverManagerDataSource emptyDatabase();

    // ---------- 마이그레이션과 표 구조 ----------

    @Test
    void v11IsAppliedSuccessfully() {
        assertThat(flyway.info().applied()).filteredOn(m -> m.getVersion() != null)
                .allMatch(m -> m.getState().isApplied() && !m.getState().isFailed())
                .extracting(m -> m.getVersion().getVersion()).containsSubsequence("9", "11");
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
    }

    @Test
    void columnsMatchTheDefinition() throws Exception {
        List<String> actual = columns(jdbc.getDataSource(), "exam_report");
        actual.forEach(c -> System.out.println("[exam_report] " + c));
        assertThat(actual).containsExactlyElementsOf(expectedColumns());
    }

    @Test
    void keysMatchTheDefinition() throws Exception {
        List<String> actual = keys(jdbc.getDataSource(), "exam_report");
        actual.forEach(c -> System.out.println("[exam_report] " + c));
        assertThat(actual).contains(
                "PK report_id",
                "FK exam_id -> exam.exam_id on delete CASCADE (fk_exam_report_exam)");
        assertThat(actual).anyMatch(k -> k.startsWith("UNIQUE INDEX exam_id"));
        assertThat(actual.stream().filter(k -> k.startsWith("FK"))).hasSize(1);
    }

    @Test
    void v11LeavesExistingTablesAndRowsAlone() throws Exception {
        DriverManagerDataSource db = emptyDatabase();
        migrate(db, "10?"); // V10은 다른 작업의 것이라 아직 없을 수 있다. 없으면 V9까지만 적용된다
        JdbcTemplate old = new JdbcTemplate(db);
        old.update("insert into exam (client_code, exam_date) values ('V11-1', '2026-12-24')");
        Long id = old.queryForObject("select exam_id from exam", Long.class);
        old.update("insert into exam_coding (exam_id, card_no, response_no, response) values (?, 1, 1, '합성')", id);
        List<String> before = schema(db);
        Map<String, Object> examRow = old.queryForMap("select * from exam");
        assertThat(before).anyMatch(l -> l.startsWith("exam_coding")).noneMatch(l -> l.startsWith("exam_report"));

        migrate(db, "11");

        List<String> after = schema(db);
        assertThat(after.stream().filter(l -> !l.startsWith("exam_report")).toList()).containsExactlyElementsOf(before);
        assertThat(after).anyMatch(l -> l.startsWith("exam_report"));
        assertThat(old.queryForMap("select * from exam")).isEqualTo(examRow);
        assertThat(old.queryForObject("select count(*) from exam_coding", Integer.class)).isEqualTo(1);
        assertThat(old.queryForObject("select count(*) from exam_report", Integer.class)).isZero();
    }

    // ---------- 제약조건이 실제로 막는지 ----------

    @Test
    void defaultsAreFilledByTheDatabase() {
        long id = exam().getId();
        jdbc.update(INSERT, id);
        Map<String, Object> row = row(id);
        assertThat(jdbc.queryForObject("select count(*) from exam_report where exam_id = ? and confirmed = false", Integer.class, id)).isEqualTo(1);
        assertThat(row.get("created_at")).isNotNull();
        assertThat(row.get("updated_at")).isNotNull();
        for (String c : List.of("ai_draft", "text", "basis", "ai_model", "prompt_version")) {
            assertThat(row.get(c)).as(c).isNull();
        }
    }

    @Test
    void notNullColumnsRejectNull() {
        long id = exam().getId();
        assertThatThrownBy(() -> jdbc.update("insert into exam_report (exam_id) values (null)")).isInstanceOf(DataIntegrityViolationException.class);
        for (String c : List.of("confirmed", "created_at", "updated_at")) {
            assertThatThrownBy(() -> jdbc.update("insert into exam_report (exam_id, " + c + ") values (?, null)", id))
                    .as(c).isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(count(id)).isZero();
    }

    @Test
    void duplicatePrimaryKeyIsRejected() {
        long first = exam().getId();
        long second = exam().getId();
        jdbc.update(INSERT, first);
        Object reportId = row(first).get("report_id");
        assertThatThrownBy(() -> jdbc.update("insert into exam_report (report_id, exam_id) values (?, ?)", reportId, second))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void secondReportForTheSameExamIsRejected() {
        long id = exam().getId();
        jdbc.update(INSERT, id);
        assertThatThrownBy(() -> jdbc.update(INSERT, id)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(count(id)).isEqualTo(1);
    }

    @Test
    void reportWithoutAnExamIsRejected() {
        assertThatThrownBy(() -> jdbc.update(INSERT, 987_654_321L)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingTheExamRowDeletesOnlyItsReport() {
        ExamFile gone = exam();
        ExamFile kept = exam();
        reports.save(gone, full());
        reports.save(kept, full());
        jdbc.update("delete from exam where exam_id = ?", gone.getId());
        assertThat(count(gone.getId())).isZero();
        assertThat(count(kept.getId())).isEqualTo(1);
    }

    @Test
    void deletingTheExamThroughTheServiceDeletesTheReport() {
        ExamFile exam = exam();
        reports.save(exam, full());
        exams.delete(exam.getId());
        jdbc.update("update exam set deleted_at = ? where exam_id = ?", LocalDateTime.now().minusDays(31), exam.getId()); // 주인 없는 검사라 30일이 지난 것으로 한다
        trash.purgeExpired();
        assertThat(files.existsById(exam.getId())).isFalse();
        assertThat(count(exam.getId())).isZero();
    }

    // ---------- 저장, 조회, 수정, 삭제 ----------

    @Test
    void noReportIsEmpty() {
        assertThat(reports.find(exam().getId())).isEmpty();
    }

    @Test
    void everyFieldComesBack() {
        ExamFile exam = exam();
        reports.save(exam, full());
        ExamDocument.Report read = reports.find(exam.getId()).orElseThrow();
        assertThat(read).usingRecursiveComparison().isEqualTo(full());
        assertThat(read.getBasis().keySet()).containsExactlyElementsOf(full().getBasis().keySet()); // 근거 순서도 그대로
    }

    @Test
    void updateKeepsTheSameRowAndTheAiDraft() {
        ExamFile exam = exam();
        reports.save(exam, full());
        Object reportId = row(exam.getId()).get("report_id");

        ExamDocument.Report edited = reports.find(exam.getId()).orElseThrow();
        edited.setText("다시 고친 본문");
        edited.setConfirmed(false);
        reports.save(exam, edited);

        ExamDocument.Report read = reports.find(exam.getId()).orElseThrow();
        assertThat(read.getText()).isEqualTo("다시 고친 본문");
        assertThat(read.isConfirmed()).isFalse();
        assertThat(read.getAiDraft()).isEqualTo(full().getAiDraft());
        assertThat(read.getBasis()).isEqualTo(full().getBasis());
        assertThat(read.getAiModel()).isEqualTo(full().getAiModel());
        assertThat(read.getPromptVersion()).isEqualTo(full().getPromptVersion());
        assertThat(count(exam.getId())).isEqualTo(1);
        assertThat(row(exam.getId()).get("report_id")).isEqualTo(reportId);
    }

    @Test
    void savingNullDeletesOnlyThatReport() {
        ExamFile exam = exam();
        ExamFile other = exam();
        reports.save(exam, full());
        reports.save(other, full());
        reports.save(exam, null);
        reports.save(exam, null); // 없는 보고서를 지워도 오류가 아니다
        assertThat(reports.find(exam.getId())).isEmpty();
        assertThat(files.existsById(exam.getId())).isTrue();
        assertThat(reports.find(other.getId())).isPresent();
    }

    @Test
    void deleteAndSaveInOneTransactionLeavesTheNewReport() {
        ExamFile exam = exam();
        reports.save(exam, full());
        ExamDocument.Report next = full();
        next.setText("새 보고서");
        new TransactionTemplate(transactions).executeWithoutResult(s -> {
            reports.save(exam, null);
            reports.save(exam, next);
        });
        assertThat(count(exam.getId())).isEqualTo(1);
        assertThat(reports.find(exam.getId()).orElseThrow().getText()).isEqualTo("새 보고서");
    }

    @Test
    void rollbackKeepsThePreviousReport() {
        ExamFile exam = exam();
        reports.save(exam, full());
        ExamDocument.Report edited = full();
        edited.setText("취소될 본문");
        new TransactionTemplate(transactions).executeWithoutResult(s -> {
            reports.save(exam, edited);
            repository.flush();
            s.setRollbackOnly();
        });
        assertThat(reports.find(exam.getId()).orElseThrow().getText()).isEqualTo(full().getText());
    }

    @Test
    void concurrentFirstSavesLeaveOneReport() throws Exception {
        ExamFile exam = exam();
        ExamDocument.Report first = full();
        first.setText("먼저");
        ExamDocument.Report second = full();
        second.setText("나중");
        CountDownLatch inserted = new CountDownLatch(1);
        CompletableFuture<Void> a = CompletableFuture.runAsync(() ->
                new TransactionTemplate(transactions).executeWithoutResult(s -> {
                    reports.save(exam, first);
                    repository.flush();
                    inserted.countDown();
                    pause(400); // 커밋 전에 두 번째 저장이 들어오게 한다
                }));
        assertThat(inserted.await(20, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Void> b = CompletableFuture.runAsync(() -> reports.save(exam, second));
        a.get(20, TimeUnit.SECONDS);
        assertThatThrownBy(() -> b.get(20, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .cause().isInstanceOf(DataAccessException.class);
        assertThat(count(exam.getId())).isEqualTo(1);
        assertThat(reports.find(exam.getId()).orElseThrow().getText()).isEqualTo("먼저");
    }

    // ---------- 암호화 ----------

    @Test
    void clientTextIsEncryptedInTheDatabase() {
        ExamFile exam = exam();
        reports.save(exam, full());
        Map<String, Object> row = row(exam.getId());
        for (String c : List.of("ai_draft", "text", "basis")) {
            assertThat((String) row.get(c)).as(c).startsWith("enc:v1:")
                    .doesNotContain("초안").doesNotContain("수정").doesNotContain("Lambda");
        }
        assertThat(row.get("ai_model")).isEqualTo("gpt-6.1-terra");
        assertThat(row.get("prompt_version")).isEqualTo("report-v16");
    }

    @Test
    void sameTextIsEncryptedDifferentlyEachTime() {
        ExamFile a = exam();
        ExamFile b = exam();
        reports.save(a, full());
        reports.save(b, full());
        assertThat(row(a.getId()).get("text")).isNotEqualTo(row(b.getId()).get("text"));
    }

    @Test
    void tamperedTextIsNotReturned() {
        ExamFile exam = exam();
        reports.save(exam, full());
        String stored = (String) row(exam.getId()).get("text");
        int at = stored.length() / 2;
        String tampered = stored.substring(0, at) + (stored.charAt(at) == 'A' ? 'B' : 'A') + stored.substring(at + 1);
        jdbc.update("update exam_report set text = ? where exam_id = ?", tampered, exam.getId());
        assertThatThrownBy(() -> reports.find(exam.getId())).isInstanceOf(RuntimeException.class);
    }

    // ---------- 값의 경계 ----------

    @Test
    void longTextBeyondTheTextTypeLimitSurvives() {
        ExamFile exam = exam();
        ExamDocument.Report r = full();
        r.setAiDraft("가나다라마바사 😀\n".repeat(20_000)); // 암호문이 TEXT 한도(64KB)를 훨씬 넘는다
        r.setText(r.getAiDraft() + "끝");
        reports.save(exam, r);
        assertThat(reports.find(exam.getId()).orElseThrow()).usingRecursiveComparison().isEqualTo(r);
    }

    @Test
    void emptyAndNullValuesAreKeptApart() {
        ExamFile exam = exam();
        ExamDocument.Report r = new ExamDocument.Report();
        r.setText("");
        reports.save(exam, r);
        ExamDocument.Report read = reports.find(exam.getId()).orElseThrow();
        assertThat(read.getText()).isEmpty();
        assertThat(read.getAiDraft()).isNull();
        assertThat(read.getBasis()).isEmpty();
        assertThat(read.isConfirmed()).isFalse();
        assertThat(read.getAiModel()).isNull();
        assertThat(read.getPromptVersion()).isNull();
    }

    @Test
    void modelAndVersionLengthLimits() {
        ExamFile exam = exam();
        ExamDocument.Report r = full();
        r.setAiModel("m".repeat(60));
        r.setPromptVersion("v".repeat(45));
        reports.save(exam, r);
        assertThat(reports.find(exam.getId()).orElseThrow()).usingRecursiveComparison().isEqualTo(r);
        r.setAiModel("m".repeat(61));
        assertThatThrownBy(() -> reports.save(exam, r)).isInstanceOf(DataIntegrityViolationException.class);
        r.setAiModel("m");
        r.setPromptVersion("v".repeat(46));
        assertThatThrownBy(() -> reports.save(exam, r)).isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---------- 생성, 수정 시각 ----------

    @Test
    void updatedAtMovesAndCreatedAtStays() {
        ExamFile exam = exam();
        LocalDateTime start = LocalDateTime.now().minus(1, ChronoUnit.MILLIS);
        reports.save(exam, full());
        ExamReport created = repository.findByExamId(exam.getId()).orElseThrow();
        assertThat(created.getCreatedAt()).isBetween(start, LocalDateTime.now().plus(1, ChronoUnit.MILLIS));
        assertThat(created.getUpdatedAt()).isEqualTo(created.getCreatedAt());

        pause(20);
        ExamDocument.Report edited = full();
        edited.setText("고침");
        reports.save(exam, edited);
        ExamReport updated = repository.findByExamId(exam.getId()).orElseThrow();
        assertThat(updated.getCreatedAt()).isEqualTo(created.getCreatedAt());
        assertThat(updated.getUpdatedAt()).isAfter(created.getUpdatedAt());

        pause(20);
        reports.save(exam, edited); // 바뀐 것이 없으면 수정 시각도 그대로다
        assertThat(repository.findByExamId(exam.getId()).orElseThrow().getUpdatedAt()).isEqualTo(updated.getUpdatedAt());
    }

    // ---------- 도구 ----------

    private ExamFile exam() {
        long id = exams.create(new CreateExamRequest("ER-" + System.nanoTime(), null, "2026-12-24")).getId();
        return files.findById(id).orElseThrow();
    }

    private static ExamDocument.Report full() {
        ExamDocument.Report r = new ExamDocument.Report();
        r.setAiDraft("AI 초안 원본입니다.\n둘째 줄");
        r.setText("임상심리사가 수정한 본문입니다.");
        Map<String, String> basis = new LinkedHashMap<>();
        basis.put("core / Lambda", "0.57");
        basis.put("core / EB", "3 : 3.5");
        basis.put("affect / Afr", "\"따옴표\" \\ 역슬래시");
        r.setBasis(basis);
        r.setConfirmed(true);
        r.setAiModel("gpt-6.1-terra");
        r.setPromptVersion("report-v16");
        return r;
    }

    private int count(long examId) {
        return jdbc.queryForObject("select count(*) from exam_report where exam_id = ?", Integer.class, examId);
    }

    private Map<String, Object> row(long examId) {
        return jdbc.queryForMap("select * from exam_report where exam_id = ?", examId);
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void migrate(DataSource db, String target) {
        Flyway.configure().dataSource(db).locations("classpath:db/migration").target(target).load().migrate();
    }

    /** 모든 표의 칸, 키, 인덱스 */
    private static List<String> schema(DataSource db) throws SQLException {
        TreeSet<String> tables = new TreeSet<>();
        try (Connection c = db.getConnection();
                ResultSet rs = c.getMetaData().getTables(c.getCatalog(), c.getSchema(), "%", new String[] {"TABLE", "BASE TABLE"})) {
            while (rs.next()) {
                tables.add(rs.getString("TABLE_NAME"));
            }
        }
        tables.removeIf(t -> t.equalsIgnoreCase("flyway_schema_history"));
        List<String> lines = new ArrayList<>();
        for (String t : tables) {
            for (String l : columns(db, t)) lines.add(t.toLowerCase() + " " + l);
            for (String l : keys(db, t)) lines.add(t.toLowerCase() + " " + l);
        }
        return lines;
    }

    /** H2는 표 이름을 대문자로 보관한다 */
    private static String stored(Connection c, String table) throws SQLException {
        return c.getMetaData().storesUpperCaseIdentifiers() ? table.toUpperCase() : table;
    }

    private static List<String> columns(DataSource db, String table) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = db.getConnection();
                ResultSet rs = c.getMetaData().getColumns(c.getCatalog(), c.getSchema(), stored(c, table), "%")) {
            while (rs.next()) {
                String type = rs.getString("TYPE_NAME").toUpperCase();
                String size = type.contains("VARYING") || type.equals("VARCHAR") ? "(" + rs.getInt("COLUMN_SIZE") + ")"
                        : type.equals("DATETIME") || type.equals("TIMESTAMP") ? "(" + Math.max(0, rs.getInt("COLUMN_SIZE") - 20) + ")" : ""; // 초 아래 자릿수
                out.add(String.join(" | ", rs.getString("COLUMN_NAME").toLowerCase(), type + size,
                        rs.getInt("NULLABLE") == DatabaseMetaData.columnNullable ? "NULL" : "NOT NULL",
                        "default " + rs.getString("COLUMN_DEF"), "auto " + rs.getString("IS_AUTOINCREMENT")));
            }
        }
        return out;
    }

    private static List<String> keys(DataSource db, String table) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = db.getConnection()) {
            DatabaseMetaData m = c.getMetaData();
            try (ResultSet rs = m.getPrimaryKeys(c.getCatalog(), c.getSchema(), stored(c, table))) {
                while (rs.next()) out.add("PK " + rs.getString("COLUMN_NAME").toLowerCase());
            }
            try (ResultSet rs = m.getImportedKeys(c.getCatalog(), c.getSchema(), stored(c, table))) {
                while (rs.next()) {
                    out.add("FK " + rs.getString("FKCOLUMN_NAME").toLowerCase() + " -> " + rs.getString("PKTABLE_NAME").toLowerCase()
                            + "." + rs.getString("PKCOLUMN_NAME").toLowerCase() + " on delete "
                            + (rs.getInt("DELETE_RULE") == DatabaseMetaData.importedKeyCascade ? "CASCADE" : "rule " + rs.getInt("DELETE_RULE"))
                            + " (" + rs.getString("FK_NAME").toLowerCase() + ")");
                }
            }
            try (ResultSet rs = m.getIndexInfo(c.getCatalog(), c.getSchema(), stored(c, table), false, false)) {
                while (rs.next()) {
                    if (rs.getString("COLUMN_NAME") == null) continue;
                    out.add((rs.getBoolean("NON_UNIQUE") ? "INDEX " : "UNIQUE INDEX ") + rs.getString("COLUMN_NAME").toLowerCase()
                            + " (" + rs.getString("INDEX_NAME").toLowerCase() + ")");
                }
            }
        }
        out.sort(null);
        return out;
    }
}
