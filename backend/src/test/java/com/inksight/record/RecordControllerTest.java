package com.inksight.record;

import com.inksight.exam.ExamCodingRepository;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import org.junit.jupiter.api.BeforeEach;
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

import java.util.Objects;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:recordtest;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER") // 검사 기록 API는 로그인한 사람만 쓴다
class RecordControllerTest {
    @Autowired
    MockMvc mvc;
    @Autowired
    ExamService exams;
    @Autowired
    ExamCodingRepository codings;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    private MockHttpSession here;

    private String body(long examId, String text) {
        return "{\"examId\":" + examId + ",\"responses\":[{\"card\":\"I\",\"response\":\"" + text + "\"}]}";
    }

    @BeforeEach
    private void signUp() throws Exception {
        String email = UUID.randomUUID().toString().substring(0, 5) + "@hospital.com";
        here = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"password\":\"" + "test1234" + "\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());

        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
    }

    @Test
    void secondSaveOverwritesFirst() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(body(id, "박쥐")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responses.length()").value(1))
                .andExpect(jsonPath("$.responses[0].response").value("박쥐"));
    }

    @Test
    void responsesAreStoredInDatabase() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(1, codings.countByExamId(id));
        org.junit.jupiter.api.Assertions.assertEquals("나비", exams.get(id).getResponses().getFirst().getResponse());
    }

    @Test
    void marksUseCenterAndRadiusNames() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        String marks = "[{\"order\":1,\"center_x\":0.5,\"center_y\":0.4,\"radius_x\":0.2,\"radius_y\":0.1}]";
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\",\"marks\":" + marks + "}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responses[0].marks[0].center_x").value(0.5))
                .andExpect(jsonPath("$.responses[0].marks[0].radius_y").value(0.1));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/record").session(here).param("examId", String.valueOf(id)))
                .andExpect(jsonPath("$.responses[0].marks[0].center_y").value(0.4));
    }

    @Test
    void submitSavesAndCompletesInOneRequest() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("EXAMINATION"))
                .andExpect(jsonPath("$.responses[0].response").value("나비"));
        // 검사 완료 뒤에도 같은 요청으로 다시 보내면 상태는 그대로 두고 내용만 덮어쓴다
        mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(body(id, "박쥐")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("EXAMINATION"))
                .andExpect(jsonPath("$.responses[0].response").value("박쥐"));
    }

    @Test
    void patchWordsReplacesInResponseAndReason() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content("{\"examId\":" + id
                        + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비 나비\",\"inquiry\":\"날개가 나비 같다\"}]}"))
                .andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/record/words").with(csrf()).session(here)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"examId\":" + id + ",\"words\":[{\"from\":\"나비\",\"to\":\"곤충\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replaced").value(1));
        var r = exams.get(id).getResponses().getFirst();
        org.junit.jupiter.api.Assertions.assertEquals("곤충 곤충", r.getResponse());
        org.junit.jupiter.api.Assertions.assertEquals("날개가 곤충 같다", r.getInquiry());
    }

    @Test
    void longTextsAreRejected() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        save(id, 200, 1000).andExpect(status().isOk());
        save(id, 201, 0).andExpect(status().isBadRequest());
        save(id, 1, 1001).andExpect(status().isBadRequest());
        words(id, "다", "다다").andExpect(status().isBadRequest()); // 단어를 바꿔 1,000자를 넘겨도 거절한다
    }

    private org.springframework.test.web.servlet.ResultActions save(long id, int response, int inquiry) throws Exception {
        return mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"" + "가".repeat(response)
                        + "\",\"inquiry\":\"" + "다".repeat(inquiry) + "\"}]}"));
    }

    /** 한도를 두기 전에 저장한 200자 넘는 반응이 있어도 단어 대체는 돼야 한다(더 길어지지만 않으면) */
    @Test
    void patchWordsWorksWithAlreadyLongResponses() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        String untouched = "가".repeat(201);
        String named = "홍길동" + "나".repeat(200);
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"가\"},{\"card\":\"II\",\"response\":\"나\"}]}"))
                .andExpect(status().isOk());
        var rows = codings.findByExamIdOrderByCardNoAscResponseNoAsc(id);
        rows.get(0).setResponse(untouched);
        rows.get(1).setResponse(named);
        codings.saveAll(rows);

        words(id, "홍길동", "A씨").andExpect(status().isOk()).andExpect(jsonPath("$.replaced").value(1));
        org.junit.jupiter.api.Assertions.assertEquals("A씨" + "나".repeat(200),
                exams.get(id).getResponses().get(1).getResponse());

        // 200자를 넘는 쪽으로 더 늘리는 대체는 그대로 거절한다
        words(id, "A씨", "어떤 사람").andExpect(status().isBadRequest());
    }

    private org.springframework.test.web.servlet.ResultActions words(long id, String from, String to) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/record/words")
                .with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"words\":[{\"from\":\"" + from + "\",\"to\":\"" + to + "\"}]}"));
    }

    @Test
    void getRecordAndAnalysisTakeExamIdQuery() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        for (String path : new String[]{"/api/record", "/api/analysis"}) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path).session(here).param("examId", String.valueOf(id)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.responses[0].response").value("나비"));
        }
    }

    @Test
    void sensitiveColumnsAreEncryptedInDatabase() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content("{\"examId\":" + id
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

    // ---- 낙관적 잠금: 두 탭이 같은 검사를 열어 나중에 저장한 쪽이 조용히 덮어쓰지 못하게 한다 ----
    private String bodyAt(long examId, String text, Object baseVersion) {
        return "{\"examId\":" + examId + ",\"baseVersion\":" + baseVersion
                + ",\"responses\":[{\"card\":\"I\",\"response\":\"" + text + "\"}]}";
    }

    private long versionOf(long id) throws Exception {
        String json = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/record").session(here)
                        .param("examId", String.valueOf(id)))
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.parse(json).read("$.recordVersion", Long.class);
    }

    @Test
    void saveWithCurrentVersionSucceedsAndReturnsNextVersion() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        long v0 = versionOf(id);
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "나비", v0)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordVersion").value(v0 + 1));
        // 돌려받은 번호로 이어서 저장할 수 있다
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "박쥐", v0 + 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordVersion").value(v0 + 2));
    }

    @Test
    void staleVersionIsRejectedAndNothingIsOverwritten() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        long v0 = versionOf(id);
        // 탭 A가 먼저 저장
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "탭A", v0)))
                .andExpect(status().isOk());
        // 탭 B는 아직 v0을 들고 있다 → 거절
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "탭B", v0)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECORD_CONFLICT"));
        org.junit.jupiter.api.Assertions.assertEquals("탭A", exams.get(id).getResponses().getFirst().getResponse());
        org.junit.jupiter.api.Assertions.assertEquals(v0 + 1, versionOf(id)); // 거절된 요청은 번호도 올리지 않는다
    }

    @Test
    void submitAlsoChecksVersion() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        long v0 = versionOf(id);
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "탭A", v0)))
                .andExpect(status().isOk());
        mvc.perform(post("/api/record/submit").session(here).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "탭B", v0)))
                .andExpect(status().isConflict());
        org.junit.jupiter.api.Assertions.assertEquals(com.inksight.exam.ExamState.WRITING, exams.get(id).getState()); // 검사 완료로도 넘어가지 않는다
    }

    @Test
    void requestWithoutVersionStillOverwrites() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        long v0 = versionOf(id);
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(body(id, "박쥐")))
                .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(v0 + 2, versionOf(id)); // 번호를 안 보내도 번호는 오른다
    }

    @Test
    void otherRecordChangesInvalidateOpenTabs() throws Exception {
        long id = exams.create(new CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(body(id, "나비")))
                .andExpect(status().isOk());
        long v = versionOf(id);
        exams.appendResponses(id, java.util.Map.of(2, java.util.List.<String[]>of(new String[] {"사진 반응", ""}))); // 사진 읽기 추가
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(bodyAt(id, "낡은 탭", v)))
                .andExpect(status().isConflict());
        long v2 = versionOf(id);
        exams.replaceWords(id, java.util.List.<String[]>of(new String[] {"사진", "그림"})); // 단어 대체
        org.junit.jupiter.api.Assertions.assertEquals(v2 + 1, versionOf(id));
    }
}
