package com.inksight.exam;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 기존 JSON 보고서를 DB로 이전한다 (#97). 웹 서버가 요청을 받기 전에 한 번 돈다.
 *
 * <p>옮긴 직후에는 JSON 원본을 지우지 않고 옮겼다는 표시(해시)만 남긴다. 커밋한 뒤 강제 종료되면 H2가 커밋을 잃을 수 있어서다.
 * 다음에 켰을 때 디스크에서 다시 연 DB에 보고서가 있으면 그때 원본을 지우고, 없으면 원본에서 다시 옮긴다.
 * 사용자가 보고서를 지우면 ExamService.save()가 원본도 함께 지우므로, 원본이 남아 있는데 DB에 없으면 지운 것이 아니라 잃은 것이다.
 *
 * <p>그사이 보고서를 고치면 커밋된 뒤 원본도 고친 내용으로 바꾼다. 그래서 되찾는 것은 옮길 때가 아니라 마지막으로 저장한 보고서다.
 *
 * <p>한 검사가 실패해도 나머지와 서버 시작은 계속한다. 실패한 검사는 파일을 그대로 두고, ExamService.save()가 원본을 잃는 저장을 막는다.
 */
@Component
public class ExamReportMigration implements SmartLifecycle {

    private static final Logger log =
            LoggerFactory.getLogger(ExamReportMigration.class);

    private enum Result { NOTHING, MOVED, CLEANED, CONFLICT }

    private final ExamFileRepository exams;
    private final ExamStorage storage;
    private final ExamReportStorage reports;
    private final TransactionTemplate transaction;
    private volatile boolean started;

    public ExamReportMigration(
            ExamFileRepository exams,
            ExamStorage storage,
            ExamReportStorage reports,
            PlatformTransactionManager transactionManager) {
        this.exams = exams;
        this.storage = storage;
        this.reports = reports;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /** 웹 서버(DEFAULT_PHASE 근처)보다 먼저 시작한다. 이 단계가 끝나야 포트가 열린다 */
    @Override
    public int getPhase() {
        return 0;
    }

    @Override
    public void start() {
        if (!started) {
            started = true;
            migrateAll();
        }
    }

    @Override
    public void stop() {
        // 켤 때 한 번 하는 일이라 멈출 것이 없다
    }

    @Override
    public boolean isRunning() {
        return started;
    }

    void migrateAll() {
        int moved = 0;
        int cleaned = 0;
        List<Long> skipped = new ArrayList<>();

        for (ExamFile exam : exams.findAll()) {
            try {
                switch (migrate(exam)) {
                    case MOVED -> moved++;
                    case CLEANED -> cleaned++;
                    case CONFLICT -> {
                        skipped.add(exam.getId());
                        log.error("Legacy report differs from the database report. Kept both. examId={}", exam.getId());
                    }
                    case NOTHING -> { }
                }
            } catch (RuntimeException e) {
                skipped.add(exam.getId());
                // 메시지에는 보고서 내용이나 내담자 이름(파일명)이 들어갈 수 있어 종류만 남긴다
                log.error("Legacy report was not migrated. The file is unchanged. examId={}, error={}",
                        exam.getId(), e.getClass().getSimpleName());
            }
        }

        if (moved + cleaned + skipped.size() > 0) {
            log.info("Legacy reports: moved={}, cleaned={}, skipped={}", moved, cleaned, skipped);
        }
    }

    private Result migrate(ExamFile exam) {
        String file = exam.getFileName();

        if (!storage.exists(file)) {
            return Result.NOTHING;
        }

        ExamDocument doc = storage.read(file);
        ExamDocument.Report legacy = doc.getReport();

        if (legacy == null) {
            return Result.NOTHING;
        }

        String hash = ExamReportStorage.hash(legacy);
        boolean marked = hash.equals(doc.getReportInDb());
        Optional<ExamDocument.Report> saved = reports.find(exam.getId());

        if (saved.isPresent()) {
            // 표시가 없으면 이전 버전으로 되돌린 동안 JSON을 고쳤을 수 있다. 내용이 같을 때만 지운다
            if (!marked && !hash.equals(ExamReportStorage.hash(saved.get()))) {
                return Result.CONFLICT;
            }
            storage.dropMigratedReport(file);
            return Result.CLEANED;
        }

        if (marked) {
            log.warn("Migrated report is missing in the database. Restoring it from the file. examId={}", exam.getId());
        }

        transaction.executeWithoutResult(status ->
                reports.save(exams.findById(exam.getId()).orElseThrow(), legacy));

        // TransactionTemplate returns after successful commit.
        String stored = reports.find(exam.getId()).map(ExamReportStorage::hash).orElse(null);

        if (!hash.equals(stored)) {
            throw new IllegalStateException("Stored report differs from the legacy report.");
        }

        if (!marked) {
            storage.markReportInDb(file, hash);
        }

        return Result.MOVED;
    }
}
