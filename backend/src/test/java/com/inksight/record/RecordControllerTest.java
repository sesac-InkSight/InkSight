package com.inksight.record;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import com.inksight.exam.ExamCodingRepository;
import com.inksight.account.AccountService;
import com.inksight.admin.AdminUserRepository;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Objects;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:recordtest;MODE=MySQL")
@WithMockUser(username = "clinician@inksight.test")
@AutoConfigureMockMvc
class RecordControllerTest {
    private static final String LOGIN = "clinician@inksight.test";
    @Autowired AccountService accounts;
    @Autowired AdminUserRepository users;

    @BeforeEach
    void createClinician() {
        if (users.findByLoginId(LOGIN).isEmpty()) {
            accounts.signup(LOGIN, "test-password-123", null);
        }
    }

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
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(id, "박쥐")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responses.length()").value(1))
                .andExpect(jsonPath("$.responses[0].response").value("박쥐"));
    }

    @Test
    void responsesAreStoredInDatabase() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(1, codings.countByExamId(id));
        mvc.perform(get("/api/record").param("examId", String.valueOf(id)))
                .andExpect(jsonPath("$.responses[0].response").value("나비"));
    }

    @Test
    void marksUseCenterAndRadiusNames() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        String marks = "[{\"order\":1,\"center_x\":0.5,\"center_y\":0.4,\"radius_x\":0.2,\"radius_y\":0.1}]";
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\",\"marks\":" + marks + "}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responses[0].marks[0].center_x").value(0.5))
                .andExpect(jsonPath("$.responses[0].marks[0].radius_y").value(0.1));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/record").param("examId", String.valueOf(id)))
                .andExpect(jsonPath("$.responses[0].marks[0].center_y").value(0.4));
    }

    @Test
    void submitSavesAndCompletesInOneRequest() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        mvc.perform(post("/api/record/submit").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("EXAMINATION"))
                .andExpect(jsonPath("$.responses[0].response").value("나비"));
        // 검사 완료 뒤에도 같은 요청으로 다시 보내면 상태는 그대로 두고 내용만 덮어쓴다
        mvc.perform(post("/api/record/submit").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(id, "박쥐")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("EXAMINATION"))
                .andExpect(jsonPath("$.responses[0].response").value("박쥐"));
    }

    @Test
    void patchWordsReplacesInResponseAndReason() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"examId\":" + id
                        + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비 나비\",\"inquiry\":\"날개가 나비 같다\"}]}"))
                .andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/record/words").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"examId\":" + id + ",\"words\":[{\"from\":\"나비\",\"to\":\"곤충\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replaced").value(1));
        mvc.perform(get("/api/record").param("examId", String.valueOf(id)))
                .andExpect(jsonPath("$.responses[0].response").value("곤충 곤충"))
                .andExpect(jsonPath("$.responses[0].inquiry").value("날개가 곤충 같다"));
    }

    @Test
    void getRecordAndAnalysisTakeExamIdQuery() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        for (String path : new String[]{"/api/record", "/api/analysis"}) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path).param("examId", String.valueOf(id)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.responses[0].response").value("나비"));
        }
    }

    @Test
    void sensitiveColumnsAreEncryptedInDatabase() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"examId\":" + id
                        + ",\"responses\":[{\"card\":\"I\",\"response\":\"비밀나비\",\"inquiry\":\"비밀이유\"}]}"))
                .andExpect(status().isOk());
        var raw = jdbc.queryForMap("select response, reason, area from exam_coding where exam_id = ?", id);
        for (Object v : raw.values()) {
            org.junit.jupiter.api.Assertions.assertTrue(Objects.requireNonNull(v).toString().startsWith("enc:v1:"), "평문이 저장됨: " + v);
            org.junit.jupiter.api.Assertions.assertFalse(v.toString().contains("비밀"));
        }
        mvc.perform(get("/api/record").param("examId", String.valueOf(id)))
                .andExpect(jsonPath("$.responses[0].response").value("비밀나비"))
                .andExpect(jsonPath("$.responses[0].inquiry").value("비밀이유"));
    }

    // ---- 낙관적 잠금: 두 탭이 같은 검사를 열어 나중에 저장한 쪽이 조용히 덮어쓰지 못하게 한다 ----
    private String bodyAt(long examId, String text, Object baseVersion) {
        return "{\"examId\":" + examId + ",\"baseVersion\":" + baseVersion
                + ",\"responses\":[{\"card\":\"I\",\"response\":\"" + text + "\"}]}";
    }

    private long versionOf(long id) throws Exception {
        String json = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/record")
                        .param("examId", String.valueOf(id)))
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.parse(json).read("$.recordVersion", Long.class);
    }

    @Test
    void saveWithCurrentVersionSucceedsAndReturnsNextVersion() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        long v0 = versionOf(id);
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "나비", v0)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordVersion").value(v0 + 1));
        // 돌려받은 번호로 이어서 저장할 수 있다
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "박쥐", v0 + 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordVersion").value(v0 + 2));
    }

    @Test
    void staleVersionIsRejectedAndNothingIsOverwritten() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        long v0 = versionOf(id);
        // 탭 A가 먼저 저장
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "탭A", v0)))
                .andExpect(status().isOk());
        // 탭 B는 아직 v0을 들고 있다 → 거절
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "탭B", v0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECORD_CONFLICT"));
        mvc.perform(get("/api/record").param("examId", String.valueOf(id))).andExpect(jsonPath("$.responses[0].response").value("탭A"));
        org.junit.jupiter.api.Assertions.assertEquals(v0 + 1, versionOf(id)); // 거절된 요청은 번호도 올리지 않는다
    }

    @Test
    void submitAlsoChecksVersion() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        long v0 = versionOf(id);
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "탭A", v0)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/record/submit").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "탭B", v0)))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/record").param("examId", String.valueOf(id))).andExpect(jsonPath("$.state").value("WRITING")); // 검사 완료로도 넘어가지 않는다
    }

    @Test
    void requestWithoutVersionStillOverwrites() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        long v0 = versionOf(id);
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(id, "박쥐")))
                .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(v0 + 2, versionOf(id)); // 번호를 안 보내도 번호는 오른다
    }

    @Test
    void otherRecordChangesInvalidateOpenTabs() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime())).getId();
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        long v = versionOf(id);
        org.springframework.security.core.context.SecurityContextHolder.setContext(org.springframework.security.test.context.TestSecurityContextHolder.getContext());
        exams.appendResponses(id, java.util.Map.of(2, java.util.List.<String[]>of(new String[] {"사진 반응", ""}))); // 사진 읽기 추가
        mvc.perform(post("/api/record").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "낡은 탭", v)))
                .andExpect(status().isConflict());
        long v2 = versionOf(id);
        org.springframework.security.core.context.SecurityContextHolder.setContext(org.springframework.security.test.context.TestSecurityContextHolder.getContext());
        exams.replaceWords(id, java.util.List.<String[]>of(new String[] {"사진", "그림"})); // 단어 대체
        org.junit.jupiter.api.Assertions.assertEquals(v2 + 1, versionOf(id));
    }
}
