package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.account.AccountService;
import com.inksight.admin.AdminUserRepository;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamRepository;
import com.inksight.exam.ExamService;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ocrrecover;MODE=MySQL")
@WithMockUser(username = "recovery@inksight.test")
class OcrJobRecoveryTest {
    private static final String LOGIN = "recovery@inksight.test";

    @Autowired
    OcrService service;
    @Autowired
    OcrJobRepository jobs;
    @Autowired
    ExamService exams;
    @Autowired
    ExamRepository records;
    @Autowired
    AccountService accounts;
    @Autowired
    AdminUserRepository users;

    @BeforeEach
    void createClinician() {
        if (users.findByLoginId(LOGIN).isEmpty()) {
            accounts.signup(LOGIN, "test-password-123", null);
        }
    }

    private OcrJob job(OcrStatus status, LocalDateTime createdAt) {
        long examId = exams.create(new CreateExamRequest("R-" + System.nanoTime())).getId();
        OcrJob j = new OcrJob();
        j.setExam(records.findById(examId).orElseThrow());
        j.setImagePath("none.jpg");
        j.setStatus(status);
        j.setCreatedAt(createdAt);
        return jobs.save(j);
    }

    private OcrStatus statusOf(OcrJob j) {
        return jobs.findById(j.getId()).orElseThrow().getStatus();
    }

    @Test
    void jobsLeftRunningByPreviousServerBecomeFailedAtStartup() {
        OcrJob running = job(OcrStatus.RUNNING, LocalDateTime.now().minusMinutes(1));
        OcrJob pending = job(OcrStatus.PENDING, LocalDateTime.now().minusMinutes(1));
        OcrJob done = job(OcrStatus.DONE, LocalDateTime.now().minusMinutes(1));
        OcrJob confirmed = job(OcrStatus.CONFIRMED, LocalDateTime.now().minusMinutes(1));

        // 이 서버가 시작된 뒤에 만든 작업은 건드리면 안 된다
        OcrJob fresh = job(OcrStatus.PENDING, LocalDateTime.now().plusMinutes(1));

        assertThat(service.failOrphanedJobs()).isGreaterThanOrEqualTo(2);
        assertThat(statusOf(running)).isEqualTo(OcrStatus.FAILED);
        assertThat(statusOf(pending)).isEqualTo(OcrStatus.FAILED);
        assertThat(jobs.findById(running.getId()).orElseThrow().getError()).contains("다시 시작");
        assertThat(statusOf(done)).isEqualTo(OcrStatus.DONE);
        assertThat(statusOf(confirmed)).isEqualTo(OcrStatus.CONFIRMED);
        assertThat(statusOf(fresh)).isEqualTo(OcrStatus.PENDING);
    }

    @Test
    void jobsStuckForTooLongAreFailedButRecentOnesAreNot() {
        OcrJob stuck = job(OcrStatus.RUNNING, LocalDateTime.now().minus(OcrService.STUCK_AFTER).minusMinutes(1));
        OcrJob recent = job(OcrStatus.RUNNING, LocalDateTime.now().minusSeconds(30));

        assertThat(service.failStuckJobs()).isGreaterThanOrEqualTo(1);
        assertThat(statusOf(stuck)).isEqualTo(OcrStatus.FAILED);
        assertThat(jobs.findById(stuck.getId()).orElseThrow().getError()).contains("너무 오래");
        assertThat(statusOf(recent)).isEqualTo(OcrStatus.RUNNING);
    }
}
