package com.inksight.exam;

import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 담당자가 확인되기 전에는 보류 테이블을 검사 API에서 조회하지 않는다. */
@Service
@Order(0)
public class PendingExamService implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(PendingExamService.class);
    private final JdbcTemplate jdbc;
    private final ExamStorage storage;
    private final AdminUserRepository users;
    private final String assignments;

    public PendingExamService(JdbcTemplate jdbc, ExamStorage storage, AdminUserRepository users,
                              @Value("${inksight.legacy-exam-owners:}") String assignments) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.users = users;
        this.assignments = assignments;
    }

    private record Pending(long id, String storageName) {}

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        var pending = jdbc.query("select exam_id, storage_name from exam_pending",
                (rs, row) -> new Pending(rs.getLong(1), rs.getString(2)));
        for (Pending exam : pending) {
            try {
                boolean present = storage.migrateLegacy(exam.id(), exam.storageName());
                if (present) {
                    jdbc.update("update exam_pending set storage_name = ? where exam_id = ?",
                            ExamStorage.fileNameOf(exam.id()), exam.id());
                } else {
                    log.warn("보류 검사 {}의 로컬 문서를 찾지 못했습니다.", exam.id());
                }
            } catch (RuntimeException e) {
                log.warn("보류 검사 {}의 문서를 이전하지 못했습니다. 원본 확인이 필요합니다.", exam.id());
            }
        }
        if (!assignments.isBlank()) {
            for (String assignment : assignments.split(",")) {
                String[] pair = assignment.trim().split("=", 2);
                if (pair.length != 2 || !pair[0].trim().matches("[0-9]{1,18}") || pair[1].isBlank()) {
                    throw new IllegalArgumentException("INKSIGHT_LEGACY_EXAM_OWNERS 형식은 검사ID=로그인 계정입니다.");
                }
                long examId = Long.parseLong(pair[0].trim());
                var owner = users.findByLoginId(pair[1].trim().toLowerCase(Locale.ROOT))
                        .filter(u -> AdminUser.ROLE_USER.equals(u.getRole()));
                if (owner.isEmpty() || !assign(examId, owner.get())) {
                    log.warn("보류 검사 {}의 소유권을 적용하지 못했습니다.", examId);
                }
            }
        }
    }

    @Transactional(readOnly = true)
    public List<Long> idsForCode(String clientCode) {
        return jdbc.queryForList("select exam_id from exam_pending where client_code = ? order by exam_id",
                Long.class, clientCode);
    }

    @Transactional
    public boolean assign(long examId, AdminUser owner) {
        if (!AdminUser.ROLE_USER.equals(owner.getRole()) || !storage.exists(ExamStorage.fileNameOf(examId))) {
            return false;
        }
        jdbc.queryForList("select exam_id from exam_pending where exam_id = ? for update", Long.class, examId);
        // 조건부 복사라 반복 실행해도 기존 담당자는 바뀌지 않는다.
        int inserted = jdbc.update("""
                insert into exam (exam_id, user_id, client_code, state, created_at, updated_at, record_version)
                select exam_id, ?, client_code, state, created_at, updated_at, record_version
                from exam_pending where exam_id = ? and storage_name = ?
                """, owner.getId(), examId, ExamStorage.fileNameOf(examId));
        if (inserted == 0) {
            return jdbc.queryForObject("select count(*) from exam where exam_id = ? and user_id = ?",
                    Long.class, examId, owner.getId()) == 1L;
        }
        jdbc.update("""
                insert into exam_coding (coding_id, exam_id, card_no, response_no, response, reason, area, is_wide, rotation)
                select coding_id, exam_id, card_no, response_no, response, reason, area, is_wide, rotation
                from exam_pending_coding where exam_id = ?
                """, examId);
        jdbc.update("""
                insert into ocr_job (ocr_id, exam_id, image_path, status, raw_result, error, model, input_tokens,
                                     output_tokens, created_at, updated_at)
                select ocr_id, exam_id, image_path, status, raw_result, error, model, input_tokens, output_tokens,
                       created_at, updated_at from exam_pending_ocr where exam_id = ?
                """, examId);
        jdbc.update("delete from exam_pending where exam_id = ?", examId);
        return true;
    }
}
