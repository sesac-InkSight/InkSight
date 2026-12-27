package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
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

    private MockHttpSession here = new MockHttpSession();

    private MockHttpSession signUp(String email) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"password\":\"" + "test1234" + "\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        return session;
    }

    private long submittedExam(String email) throws Exception {
        here = signUp(email);
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));

        long id = exams.create(new CreateExamRequest("AA-" + System.nanoTime(), null, "2026-12-17")).getId();
        mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"}]}"))
                .andExpect(status().isOk());
        return id;
    }

    private String statusOf(long id) throws Exception {
        String body = mvc.perform(get("/api/exams/" + id + "/analysis/status").session(here)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonMapper.builder().build().readTree(body).path("status").asString();
    }

    @Test
    void startReturnsImmediatelyAndTheResultIsFetchedAfterItFinishes() throws Exception {
        long id = submittedExam("kim3@hospital.com");
        assertThat(statusOf(id)).isEqualTo("NONE");

        mvc.perform(post("/api/exams/" + id + "/analysis").with(csrf()).session(here)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("RUNNING"));
        // 버튼을 두 번 눌러도 오류 없이 같은 분석을 가리킨다(이미 끝났다면 처음 분석 결과를 덮어쓸 수 없어 409)
        int second = mvc.perform(post("/api/exams/" + id + "/analysis").with(csrf()).session(here)).andReturn().getResponse().getStatus();
        assertThat(second).isIn(202, 409);

        String state = "RUNNING";
        for (int i = 0; i < 300 && state.equals("RUNNING"); i++) {
            Thread.sleep(100);
            state = statusOf(id);
        }
        assertThat(state).isEqualTo("DONE");
        mvc.perform(get("/api/analysis").session(here).param("examId", String.valueOf(id)))
                .andExpect(jsonPath("$.state").value("ENCODING"))
                .andExpect(jsonPath("$.responses[0].coding").isNotEmpty());
    }

    @Test
    void examNotYetSubmittedIsRejectedRightAway() throws Exception {
        here = signUp("kim2@hospital.com");
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken("kim2@hospital.com", null, "ROLE_USER"));

        long id = exams.create(new CreateExamRequest("AB-" + System.nanoTime(), null, "2026-12-17")).getId();

        mvc.perform(post("/api/exams/" + id + "/analysis").with(csrf()).session(here)).andExpect(status().isConflict());
        assertThat(statusOf(id)).isEqualTo("NONE");
    }

    @Test
    void scoresChangedInAnotherTabAreNotConfirmedOrOverwritten() throws Exception {
        long id = submittedExam("kim5@hospital.com");
        ExamDocument doc = exams.get(id);
        doc.setState(ExamState.ENCODING);
        var coding = new ExamDocument.Coding();
        coding.setCode("Wo Fo A 1.0");
        coding.setConfirmed(true);
        doc.getResponses().getFirst().setCoding(coding);
        exams.save(doc);

        String path = "/api/exams/" + id;
        // 이 탭이 본 점수
        long seen = versionOf(mvc.perform(post(path + "/coding/confirm").with(csrf()).session(here)).andExpect(status().isOk()));
        // 다른 탭에서 값을 고쳐 저장
        long changed = versionOf(mvc.perform(put(path + "/summary").param("recordVersion", String.valueOf(seen))
                .with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content("{\"core\":{\"R\":15}}"))
                .andExpect(status().isOk()));

        mvc.perform(put(path + "/summary").param("recordVersion", String.valueOf(seen)).with(csrf()).session(here)
                .contentType(MediaType.APPLICATION_JSON).content("{\"core\":{\"R\":16}}")).andExpect(status().isConflict());
        mvc.perform(post(path + "/summary/confirm").param("recordVersion", String.valueOf(seen)).with(csrf()).session(here))
                .andExpect(status().isConflict());
        assertThat(exams.get(id).getSummary().getCore().get("R")).isEqualTo(15);
        assertThat(exams.get(id).getState()).isEqualTo(ExamState.SUMMARY);

        // 부호를 다시 고쳐 점수가 다시 계산돼도 옛 화면은 확정할 수 없다
        mvc.perform(post(path + "/coding/reopen").with(csrf()).session(here)).andExpect(status().isOk());
        long recalculated = versionOf(mvc.perform(post(path + "/coding/confirm").with(csrf()).session(here))
                .andExpect(status().isOk()));
        mvc.perform(post(path + "/summary/confirm").param("recordVersion", String.valueOf(changed)).with(csrf()).session(here))
                .andExpect(status().isConflict());

        mvc.perform(post(path + "/summary/confirm").param("recordVersion", String.valueOf(recalculated)).with(csrf()).session(here))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("REPORT"));
    }

    private static long versionOf(org.springframework.test.web.servlet.ResultActions result) throws Exception {
        return JsonMapper.builder().build()
                .readTree(result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("recordVersion").asLong();
    }

    @Test
    void forcedReanalysisAfterSummaryIsRefused() throws Exception {
        long id = submittedExam("kim4@hospital.com");
        ExamDocument doc = exams.get(id);
        doc.setState(ExamState.COMPLETE);
        var report = new ExamDocument.Report();
        report.setText("다른 탭에서 확정한 보고서");
        doc.setReport(report);
        exams.save(doc);

        // 오래 열어 둔 탭: [다시 분석] → 409 → 확인 → force=true. 처음 요청부터 확인 창 없이 거절해야 한다
        for (String query : List.of("", "?force=true")) {
            mvc.perform(post("/api/exams/" + id + "/analysis" + query).with(csrf()).session(here))
                    .andExpect(status().isBadRequest());
        }
        assertThat(statusOf(id)).isEqualTo("NONE");
        assertThat(exams.get(id).getReport().getText()).isEqualTo("다른 탭에서 확정한 보고서");
    }

    @Test
    void unknownExamIsNotFound() throws Exception {
        mvc.perform(get("/api/exams/999999/analysis/status").with(csrf()).session(here)).andExpect(status().isNotFound());
        mvc.perform(post("/api/exams/999999/analysis").with(csrf()).session(here)).andExpect(status().isNotFound());
    }

    @Test
    void confirmedManualAreaAndWarningsSurviveReloadAndStructuralSummary() throws Exception {
        long id = submittedExam("kim1@hospital.com");
        ExamDocument doc = exams.get(id);
        doc.setState(ExamState.ENCODING);
        var response = doc.getResponses().getFirst();
        var coding = new ExamDocument.Coding();
        coding.setCode("Do Fo A");
        coding.setLocation("D");
        coding.setAreaCodes(List.of("D2"));
        coding.setLocationUncertain(true);
        response.setCoding(coding);
        exams.save(doc);

        String path = "/api/exams/" + id + "/responses/" + response.getId();
        mvc.perform(post(path + "/accept").with(csrf()).session(here)).andExpect(status().isBadRequest());
        mvc.perform(post(path + "/accept").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"areaConfirmed\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responses[0].coding.code").value("Do Fo A"))
                .andExpect(jsonPath("$.responses[0].coding.areaCodes[0]").value("D2"))
                .andExpect(jsonPath("$.responses[0].coding.locationUncertain").value(false))
                .andExpect(jsonPath("$.responses[0].coding.confirmed").value(true));
        mvc.perform(post(path + "/unconfirm").with(csrf()).session(here)).andExpect(status().isOk());

        var mapper = JsonMapper.builder().build();
        String input = "D1 o F o A 6.0";
        String preview = mvc.perform(put(path + "/code").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("code", input))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CODING_WARNINGS"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String warnings = mapper.readTree(preview).path("message").asString();
        assertThat(warnings).contains("발달질 o");
        assertThat(exams.get(id).getResponses().getFirst().getCoding().isConfirmed()).isFalse();
        mvc.perform(put(path + "/code").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("code", input, "reviewedWarnings", warnings))))
                .andExpect(status().isOk());

        mvc.perform(get("/api/analysis").session(here).param("examId", String.valueOf(id)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.responses[0].coding.areaCodes[0]").value("D1"))
                .andExpect(jsonPath("$.responses[0].coding.code").value("D1o Fo A 6.0"))
                .andExpect(jsonPath("$.responses[0].coding.confirmed").value(true))
                .andExpect(jsonPath("$.responses[0].coding.ruleIssues[0]").isNotEmpty());
        mvc.perform(post("/api/exams/" + id + "/coding/confirm").with(csrf()).session(here))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("SUMMARY"))
                .andExpect(jsonPath("$.summary.location.ZSum").value("6"));
        mvc.perform(get("/api/analysis").session(here).param("examId", String.valueOf(id)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.location.ZSum").value("6"));
    }
}
