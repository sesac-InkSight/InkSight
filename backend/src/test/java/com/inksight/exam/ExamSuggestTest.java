package com.inksight.exam;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import org.junit.jupiter.api.Test;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:suggesttest;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER") // 검사 기록 API는 로그인한 사람만 쓴다
class ExamSuggestTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService exams;

    @Test
    void suggestsCodesAndNames() throws Exception {
        exams.create(new CreateExamRequest("ZQ-001", "홍길동", "2026-12-11"));
        exams.create(new CreateExamRequest("ZQ-002", "김길동", "2026-12-11"));
        mvc.perform(get("/api/exams/suggest").param("q", "zq-"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].kind").value("code"));
        mvc.perform(get("/api/exams/suggest").param("q", "길동"))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].kind").value("name"));
        mvc.perform(get("/api/exams/suggest").param("q", "   "))
                .andExpect(jsonPath("$.length()").value(0));
    }
}
