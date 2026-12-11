package com.inksight.record;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:recordtest;MODE=MySQL")
@AutoConfigureMockMvc
class RecordControllerTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService exams;

    private String body(long examId, String text) {
        return "{\"examId\":" + examId + ",\"responses\":[{\"card\":\"I\",\"response\":\"" + text + "\"}]}";
    }

    @Test
    void secondSaveOverwritesFirst() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/record").contentType(MediaType.APPLICATION_JSON).content(body(id, "박쥐")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responses.length()").value(1))
                .andExpect(jsonPath("$.responses[0].response").value("박쥐"));
    }
}
