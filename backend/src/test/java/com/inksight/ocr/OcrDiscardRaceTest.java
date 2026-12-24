package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

/** 화면이 열리며 정리를 두 번 부르거나(개발 모드) 정리와 개별 삭제가 겹쳐도 500이 나면 안 된다 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ocrdiscardrace;MODE=MySQL")
@AutoConfigureMockMvc
class OcrDiscardRaceTest {
    @Autowired OcrService service;
    @Autowired OcrJobRepository jobs;
    @Autowired ExamService exams;
    @Autowired ExamFileRepository files;
    @Autowired MockMvc mvc;

    private static String email;

    /** 정리 요청은 로그인한 계정의 검사만 다루므로, 스레드마다 로그인 상태를 만들어 준다 */
    private static void asOwner() {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
    }

    @Test
    void concurrentDiscardsNeverFailAndLeaveNothingBehind() throws Exception {
        OcrTestAccounts.signUp(mvc, "ROLE_USER");
        email = TestSecurityContextHolder.getContext().getAuthentication().getName();
        asOwner();
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            for (int round = 0; round < 40; round++) {
                long examId = exams.create(new CreateExamRequest("D-" + System.nanoTime(), null, "2026-12-18")).getId();
                List<Long> ids = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    OcrJob j = new OcrJob();
                    j.setExam(files.findById(examId).orElseThrow());
                    j.setImagePath("none.jpg");
                    j.setStatus(OcrStatus.FAILED);
                    ids.add(jobs.save(j).getId());
                }
                CyclicBarrier go = new CyclicBarrier(3);
                List<Callable<Object>> calls = List.of(
                        () -> { asOwner(); go.await(); return service.discardOpen(examId); },
                        () -> { asOwner(); go.await(); return service.discardOpen(examId); },
                        () -> { asOwner(); go.await(); try { service.discard(ids.get(0)); } catch (com.inksight.common.ApiException e) { /* 이미 지워짐(404)은 정상 */ } return 0; });
                for (Future<Object> f : pool.invokeAll(calls)) {
                    f.get(); // 예외가 있으면 여기서 던져진다
                }
                assertThat(jobs.findByExam_IdAndStatusNot(examId, OcrStatus.CONFIRMED)).isEmpty();
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
