package com.inksight.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.testSecurityContext;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamService;
import com.inksight.ocr.OcrJob;
import com.inksight.ocr.OcrJobRepository;
import com.inksight.ocr.OcrStatus;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * 검사 번호나 사진 읽기 작업 번호를 받는 요청은 모두 주인만 쓸 수 있다.
 * 이런 요청을 받는 컨트롤러 메서드를 코드에서 찾아 아래 표와 비교한다. 표에 없는 새 요청이 생기면 이 시험이 실패하니,
 * 컨트롤러에서 ExamService.requireOwned를 부르고(/api/exams/{id}/** 는 ExamInterceptor가 대신 막는다) 표에 한 줄을 더한다.
 */
@AutoConfigureMockMvc
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:ownershipguard;MODE=MySQL", "inksight.ai.ocr-provider=dummy",
        "inksight.ocr-limit-per-account=0"})
class ExamOwnershipGuardTest {
    /** {exam}=검사 번호, {job}=읽기 작업 번호, {rid}=반응 번호 */
    private static final String RECORD = "{\"examId\":{exam},\"responses\":[],\"baseVersion\":0}";
    private static final String WORDS = "{\"examId\":{exam},\"words\":[{\"from\":\"a\",\"to\":\"b\"}]}";
    private static final String CONFIRM = "{\"jobIds\":[{job}],\"cards\":[{\"cardNo\":1,\"responses\":[]}]}";

    /** 키: "메서드 경로", 값: 보낼 주소(검사·작업 번호 자리 표시 포함)와 본문 */
    private static final List<String[]> CASES = List.of(
            c("POST /api/exams/{id}/record/reopen", "/api/exams/{exam}/record/reopen", "{}"),
            c("PATCH /api/exams/{id}", "/api/exams/{exam}", "{\"clientName\":\"x\"}"),
            c("DELETE /api/exams/{id}", "/api/exams/{exam}", null),
            c("PUT /api/exams/{id}/summary", "/api/exams/{exam}/summary", "{}"),
            c("POST /api/exams/{id}/summary/confirm", "/api/exams/{exam}/summary/confirm", null),
            c("POST /api/exams/{id}/summary/reopen", "/api/exams/{exam}/summary/reopen", null),
            c("POST /api/exams/{id}/summary/reset", "/api/exams/{exam}/summary/reset", null),
            c("PUT /api/exams/{id}/report", "/api/exams/{exam}/report", "{\"text\":\"x\"}"),
            c("POST /api/exams/{id}/report/confirm", "/api/exams/{exam}/report/confirm", null),
            c("POST /api/exams/{id}/report/reopen", "/api/exams/{exam}/report/reopen", null),
            c("POST /api/exams/{id}/report/judge", "/api/exams/{exam}/report/judge", null),
            c("GET /api/exams/{id}/report/judge", "/api/exams/{exam}/report/judge", null),
            c("GET /api/exams/{id}/report.docx", "/api/exams/{exam}/report.docx", null),
            c("GET /api/exams/{id}/report.hwpx", "/api/exams/{exam}/report.hwpx", null),
            c("POST /api/exams/{id}/analysis", "/api/exams/{exam}/analysis", null),
            c("GET /api/exams/{id}/analysis/status", "/api/exams/{exam}/analysis/status", null),
            c("PUT /api/exams/{id}/responses/{rid}/code", "/api/exams/{exam}/responses/1/code", "{\"code\":\"x\"}"),
            c("POST /api/exams/{id}/responses/{rid}/accept", "/api/exams/{exam}/responses/1/accept", "{}"),
            c("POST /api/exams/{id}/responses/{rid}/unconfirm", "/api/exams/{exam}/responses/1/unconfirm", null),
            c("POST /api/exams/{id}/coding/confirm", "/api/exams/{exam}/coding/confirm", null),
            c("POST /api/exams/{id}/coding/reopen", "/api/exams/{exam}/coding/reopen", null),
            c("GET /api/record", "/api/record?examId={exam}", null),
            c("POST /api/record", "/api/record", RECORD),
            c("PATCH /api/record/words", "/api/record/words", WORDS),
            c("POST /api/record/submit", "/api/record/submit", RECORD),
            c("GET /api/analysis", "/api/analysis?examId={exam}", null),
            c("POST /api/ocr", "/api/ocr?examId={exam}", "multipart"),
            c("POST /api/ocr/import", "/api/ocr/import?examId={exam}", "multipart"),
            c("DELETE /api/ocr", "/api/ocr?examId={exam}", null),
            c("GET /api/ocr/{jobId}", "/api/ocr/{job}", null),
            c("GET /api/ocr/{jobId}/image", "/api/ocr/{job}/image", null),
            c("DELETE /api/ocr/{jobId}", "/api/ocr/{job}", null),
            c("POST /api/ocr/confirm", "/api/ocr/confirm", CONFIRM));

    private static String[] c(String key, String url, String body) {
        return new String[] {key, url, body};
    }

    @Autowired MockMvc mvc;
    @Autowired ExamService exams;
    @Autowired ExamFileRepository files;
    @Autowired OcrJobRepository jobs;
    @Autowired RequestMappingHandlerMapping mappings;

    /** 검사 번호나 작업 번호를 받는 요청: 경로의 {id}(검사)·{jobId}, 쿼리의 examId, 본문 기록의 examId·jobIds */
    private static boolean takesExamOrJob(String pattern, HandlerMethod hm) {
        if (pattern.startsWith("/api/admin/")) {
            return false; // 관리자만 부를 수 있다(SecurityConfig). 감사 기록의 examId는 검색 조건이다
        }
        if (pattern.startsWith("/api/exams/{id}") || pattern.contains("{jobId}")) {
            return true;
        }
        for (Parameter p : hm.getMethod().getParameters()) {
            if (p.isAnnotationPresent(RequestParam.class) && "examId".equals(p.getName())) {
                return true;
            }
            if (p.getType().isRecord() && java.util.Arrays.stream(p.getType().getRecordComponents())
                    .anyMatch(rc -> rc.getName().equals("examId") || rc.getName().equals("jobIds"))) {
                return true;
            }
        }
        return false;
    }

    @Test
    void everyRequestTakingAnExamOrJobNumberIsInTheTable() {
        Set<String> found = new TreeSet<>();
        for (var e : mappings.getHandlerMethods().entrySet()) {
            RequestMappingInfo info = e.getKey();
            if (!e.getValue().getBeanType().getPackageName().startsWith("com.inksight")) {
                continue;
            }
            for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
                if (takesExamOrJob(pattern, e.getValue())) {
                    for (var m : info.getMethodsCondition().getMethods()) {
                        found.add(m + " " + pattern);
                    }
                }
            }
        }
        Set<String> listed = new TreeSet<>(CASES.stream().map(x -> x[0]).toList());
        assertThat(found).as("새 요청이면 ExamService.requireOwned를 부르고 이 시험의 표에 한 줄을 더하세요").isEqualTo(listed);
    }

    @Test
    void anotherAccountIsRefusedOnEveryOne() throws Exception {
        MockHttpSession owner = signUp();
        long exam = exams.create(new CreateExamRequest("G-" + System.nanoTime(), null, "2026-12-23")).getId();
        OcrJob j = new OcrJob();
        j.setExam(files.findById(exam).orElseThrow());
        j.setImagePath("none.jpg");
        j.setStatus(OcrStatus.DONE);
        long job = jobs.save(j).getId();
        assertThat(owner).isNotNull();

        MockHttpSession other = signUp();
        List<String> wrong = new ArrayList<>();
        for (String[] c : CASES) {
            String url = c[1].replace("{exam}", String.valueOf(exam)).replace("{job}", String.valueOf(job));
            String body = c[2] == null ? null : c[2].replace("{exam}", String.valueOf(exam)).replace("{job}", String.valueOf(job));
            HttpMethod method = HttpMethod.valueOf(c[0].substring(0, c[0].indexOf(' ')));
            var req = "multipart".equals(body)
                    ? multipart(url).file(new MockMultipartFile("file", "a.png", "image/png", new byte[] {1}))
                    : request(method, url);
            req.with(csrf()).with(testSecurityContext()).session(other);
            if (body != null && !"multipart".equals(body)) {
                req.contentType(MediaType.APPLICATION_JSON).content(body);
            }
            int status = mvc.perform(req).andReturn().getResponse().getStatus();
            if (status != 403) {
                wrong.add(c[0] + " -> " + status);
            }
        }
        assertThat(wrong).as("다른 계정에는 모두 403이어야 한다").isEmpty();
    }

    private MockHttpSession signUp() throws Exception {
        TestSecurityContextHolder.clearContext();
        String email = UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
        return session;
    }
}
