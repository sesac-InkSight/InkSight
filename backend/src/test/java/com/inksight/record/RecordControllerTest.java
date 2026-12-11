package com.inksight.record;

import com.inksight.exam.ExamCodingRepository;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Objects;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:recordtest;MODE=MySQL")
@AutoConfigureMockMvc
class RecordControllerTest {
    @Autowired
    MockMvc mvc;
    @Autowired
    ExamService exams;
    @Autowired
    ExamCodingRepository codings;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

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

    @Test
    void responsesAreStoredInDatabase() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(1, codings.countByExamId(id));
        org.junit.jupiter.api.Assertions.assertEquals("나비", exams.get(id).getResponses().getFirst().getResponse());
    }

    @Test
    void marksUseCenterAndRadiusNames() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        String marks = "[{\"order\":1,\"center_x\":0.5,\"center_y\":0.4,\"radius_x\":0.2,\"radius_y\":0.1}]";
        mvc.perform(post("/api/record").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\",\"marks\":" + marks + "}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responses[0].marks[0].center_x").value(0.5))
                .andExpect(jsonPath("$.responses[0].marks[0].radius_y").value(0.1));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/record").param("examId", String.valueOf(id)))
                .andExpect(jsonPath("$.responses[0].marks[0].center_y").value(0.4));
    }

    @Test
    void submitSavesAndCompletesInOneRequest() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record/submit").contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("EXAMINATION"))
                .andExpect(jsonPath("$.responses[0].response").value("나비"));
        // 검사 완료 뒤에도 같은 요청으로 다시 보내면 상태는 그대로 두고 내용만 덮어쓴다
        mvc.perform(post("/api/record/submit").contentType(MediaType.APPLICATION_JSON).content(body(id, "박쥐")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("EXAMINATION"))
                .andExpect(jsonPath("$.responses[0].response").value("박쥐"));
    }

    @Test
    void patchWordsReplacesInResponseAndReason() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").contentType(MediaType.APPLICATION_JSON).content("{\"examId\":" + id
                        + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비 나비\",\"inquiry\":\"날개가 나비 같다\"}]}"))
                .andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/record/words")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"examId\":" + id + ",\"words\":[{\"from\":\"나비\",\"to\":\"곤충\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replaced").value(1));
        var r = exams.get(id).getResponses().getFirst();
        org.junit.jupiter.api.Assertions.assertEquals("곤충 곤충", r.getResponse());
        org.junit.jupiter.api.Assertions.assertEquals("날개가 곤충 같다", r.getInquiry());
    }

    @Test
    void getRecordAndAnalysisTakeExamIdQuery() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        for (String path : new String[]{"/api/record", "/api/analysis"}) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path).param("examId", String.valueOf(id)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.responses[0].response").value("나비"));
        }
    }

    @Test
    void sensitiveColumnsAreEncryptedInDatabase() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").contentType(MediaType.APPLICATION_JSON).content("{\"examId\":" + id
                        + ",\"responses\":[{\"card\":\"I\",\"response\":\"비밀나비\",\"inquiry\":\"비밀이유\"}]}"))
                .andExpect(status().isOk());
        var raw = jdbc.queryForMap("select response, reason, area from exam_coding where exam_id = ?", id);
        for (Object v : raw.values()) {
            org.junit.jupiter.api.Assertions.assertTrue(Objects.requireNonNull(v).toString().startsWith("enc:v1:"), "평문이 저장됨: " + v);
            org.junit.jupiter.api.Assertions.assertFalse(v.toString().contains("비밀"));
        }
        var r = exams.get(id).getResponses().getFirst();
        org.junit.jupiter.api.Assertions.assertEquals("비밀나비", r.getResponse());
        org.junit.jupiter.api.Assertions.assertEquals("비밀이유", r.getInquiry());
    }
}
