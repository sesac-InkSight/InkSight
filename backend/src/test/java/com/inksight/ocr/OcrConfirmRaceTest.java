package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamService;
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
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

/** 같은 사진을 동시에 두 번 "기록에 추가"해도 반응은 한 번만 들어간다 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ocrconfirmrace;MODE=MySQL")
@AutoConfigureMockMvc
class OcrConfirmRaceTest {
    @Autowired OcrService service;
    @Autowired OcrJobRepository jobs;
    @Autowired ExamService exams;
    @Autowired ExamFileRepository files;
    @Autowired MockMvc mvc;
    @Autowired com.inksight.exam.ExamCodingRepository codings;

    @Test
    void samePhotoConfirmedTwiceAtOnceAddsResponsesOnce() throws Exception {
        // 검사의 주인은 가입한 계정이어야 하고, 스레드마다 그 로그인 상태를 걸어 준다
        String email = java.util.UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        mvc.perform(post("/api/account/signup").with(csrf()).session(new MockHttpSession())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        var me = new TestingAuthenticationToken(email, null, "ROLE_USER");
        TestSecurityContextHolder.setAuthentication(me);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 20; round++) {
                long examId = exams.create(new CreateExamRequest("R-" + System.nanoTime(), null, "2026-12-23")).getId();
                OcrJob j = new OcrJob();
                j.setExam(files.findById(examId).orElseThrow());
                j.setImagePath("none.jpg");
                j.setStatus(OcrStatus.DONE);
                long jobId = jobs.save(j).getId();
                var rows = java.util.Map.of(1, List.<String[]>of(new String[] {"박쥐", ""}));

                CyclicBarrier go = new CyclicBarrier(2);
                Callable<Boolean> confirm = () -> {
                    SecurityContextHolder.getContext().setAuthentication(me);
                    go.await();
                    try {
                        service.confirm(List.of(jobId), rows);
                        return true;
                    } catch (ApiException e) {
                        return false; // 먼저 온 쪽이 이미 추가했다
                    }
                };
                int ok = 0;
                for (Future<Boolean> f : pool.invokeAll(List.of(confirm, confirm))) {
                    ok += f.get() ? 1 : 0;
                }
                assertThat(ok).isEqualTo(1);
                SecurityContextHolder.getContext().setAuthentication(me);
                assertThat(codings.countByExamId(examId)).isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
