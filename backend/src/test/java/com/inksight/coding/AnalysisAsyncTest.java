package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import org.junit.jupiter.api.Test;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:analysisasync;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER") // 검사 기록 API는 로그인한 사람만 쓴다
class AnalysisAsyncTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService exams;

    private long submittedExam() throws Exception {
        long id = exams.create(new CreateExamRequest("AA-" + System.nanoTime(), null, "2026-12-17")).getId();
        mvc.perform(post("/api/record/submit").contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"}]}"))
                .andExpect(status().isOk());
        return id;
    }

    private String statusOf(long id) throws Exception {
        String body = mvc.perform(get("/api/exams/" + id + "/analysis/status")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonMapper.builder().build().readTree(body).path("status").asString();
    }

    @Test
    void startReturnsImmediatelyAndTheResultIsFetchedAfterItFinishes() throws Exception {
        long id = submittedExam();
        assertThat(statusOf(id)).isEqualTo("NONE");

        mvc.perform(post("/api/exams/" + id + "/analysis")).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("RUNNING"));
        // 버튼을 두 번 눌러도 오류 없이 같은 분석을 가리킨다(이미 끝났다면 처음 분석 결과를 덮어쓸 수 없어 409)
        int second = mvc.perform(post("/api/exams/" + id + "/analysis")).andReturn().getResponse().getStatus();
        assertThat(second).isIn(202, 409);

        String state = "RUNNING";
        for (int i = 0; i < 300 && state.equals("RUNNING"); i++) {
            Thread.sleep(100);
            state = statusOf(id);
        }
        assertThat(state).isEqualTo("DONE");
        mvc.perform(get("/api/analysis").param("examId", String.valueOf(id)))
                .andExpect(jsonPath("$.state").value("ENCODING"))
                .andExpect(jsonPath("$.responses[0].coding").isNotEmpty());
    }

    @Test
    void examNotYetSubmittedIsRejectedRightAway() throws Exception {
        long id = exams.create(new CreateExamRequest("AB-" + System.nanoTime(), null, "2026-12-17")).getId();

        mvc.perform(post("/api/exams/" + id + "/analysis")).andExpect(status().isConflict());
        assertThat(statusOf(id)).isEqualTo("NONE");
    }

    @Test
    void unknownExamIsNotFound() throws Exception {
        mvc.perform(get("/api/exams/999999/analysis/status")).andExpect(status().isNotFound());
        mvc.perform(post("/api/exams/999999/analysis")).andExpect(status().isNotFound());
    }
}
