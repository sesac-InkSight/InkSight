package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import java.util.List;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

/** 두 탭에서 서로 다른 반응을 거의 동시에 확정해도 둘 다 남는다(검사 전체를 읽어 통째로 쓰는 일이라 잠금이 필요하다). */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:concurrentconfirm;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER")
class ConcurrentConfirmTest {
    private static final int ROUNDS = 40;

    @Autowired MockMvc mvc;
    @Autowired ExamService exams;
    @Autowired CodingService coding;

    @Test
    void confirmingDifferentResponsesAtTheSameTimeKeepsBoth() throws Exception {
        MockHttpSession here = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"twotabs@hospital.com\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                // MockMvc 요청이 끝나면 인증 정보가 지워지므로 라운드마다 다시 넣는다
                TestSecurityContextHolder.setAuthentication(
                        new TestingAuthenticationToken("twotabs@hospital.com", null, "ROLE_USER"));
                long id = exams.create(new CreateExamRequest("TT-" + System.nanoTime(), null, "2026-12-24")).getId();
                mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"},"
                                + "{\"card\":\"II\",\"response\":\"곰\"}]}"))
                        .andExpect(status().isOk());
                ExamDocument doc = exams.get(id);
                doc.setState(ExamState.ENCODING);
                for (ExamDocument.Response r : doc.getResponses()) {
                    ExamDocument.Coding c = new ExamDocument.Coding();
                    c.setCode("Do Fo A");
                    c.setLocation("D");
                    r.setCoding(c);
                }
                exams.save(doc);
                List<String> rids = doc.getResponses().stream().map(ExamDocument.Response::getId).toList();

                CountDownLatch go = new CountDownLatch(1);
                List<Future<?>> done = rids.stream().map(rid -> pool.submit(() -> {
                    go.await();
                    return coding.accept(id, rid, true, null);
                })).collect(java.util.stream.Collectors.toList());
                go.countDown();
                for (Future<?> f : done) {
                    f.get();
                }

                long confirmed = exams.get(id).getResponses().stream().filter(r -> r.getCoding().isConfirmed()).count();
                assertThat(confirmed).as("라운드 %d: 두 확정이 모두 남아야 한다", round).isEqualTo(2);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
