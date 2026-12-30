package com.inksight.audit;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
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

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:audittest;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER") // 검사 기록 API는 로그인한 사람만 쓴다
class AuditLogTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService exams;
    @Autowired AuditLog audit;

    private List<String> lines() throws IOException {
        if (!Files.isDirectory(audit.dir())) {
            return List.of();
        }
        try (Stream<java.nio.file.Path> files = Files.list(audit.dir())) {
            return files.flatMap(f -> {
                try {
                    return Files.readAllLines(f).stream();
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }).toList();
        }
    }

    /** 로그 파일은 실행이 바뀌어도 남으므로, 이 시험이 시작한 뒤에 쌓인 줄만 본다. */
    private int start;

    @org.junit.jupiter.api.BeforeEach
    void markStart() throws IOException {
        start = lines().size();
    }

    private List<String> forExam(long id) throws IOException {
        return lines().stream().skip(start).filter(l -> l.contains("\"examId\":" + id + ",")).toList();
    }

    private MockHttpSession signUp(String email) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"password\":\"" + "test1234" + "\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        return session;
    }

    @Test
    void viewAndDeleteAreRecordedWithWhoAndWhich() throws Exception {
        MockHttpSession here = signUp("kim@hospital.com");
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken("kim@hospital.com", null, "ROLE_USER"));

        long id = exams.create(new CreateExamRequest("AU-" + System.nanoTime(), null, "2026-12-17")).getId();

        mvc.perform(get("/api/record").session(here).param("examId", String.valueOf(id)).with(user("kim@hospital.com").roles("USER")))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/exams/" + id).with(csrf()).session(here).with(user("kim@hospital.com").roles("USER")))
                .andExpect(status().isNoContent());

        List<String> mine = forExam(id);
        assertThat(mine).hasSize(2);
        assertThat(mine.get(0)).contains("\"actor\":\"kim@hospital.com\"", "\"role\":\"USER\"", "\"action\":\"VIEW\"", "\"status\":200");
        assertThat(mine.get(1)).contains("\"actor\":\"kim@hospital.com\"", "\"action\":\"DELETE\"",
                "\"path\":\"/api/exams/" + id + "\"", "\"status\":204");
    }

    @Test
    void failedAttemptsAreRecordedAndNotLoggedInIsRefusedBeforeReachingTheRecord() throws Exception {
        mvc.perform(delete("/api/exams/987654").with(csrf())).andExpect(status().isNotFound());
        assertThat(forExam(987654)).singleElement().satisfies(l ->
                assertThat(l).contains("\"actor\":\"user\"", "\"action\":\"DELETE\"", "\"status\":404"));

        // 로그인하지 않은 요청은 서버가 401로 막아서 검사 기록에 닿지 않는다
        mvc.perform(delete("/api/exams/987655").with(csrf()).with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous()))
                .andExpect(status().isUnauthorized());
        assertThat(forExam(987655)).isEmpty();
    }

    @Test
    void pollingAndAutosaveDoNotFloodTheLog() throws Exception {
        MockHttpSession here = signUp("kim2@hospital.com");
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken("kim2@hospital.com", null, "ROLE_USER"));

        long id = exams.create(new CreateExamRequest("AV-" + System.nanoTime(), null, "2026-12-17")).getId();
        String body = "{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"}]}";

        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/exams/" + id + "/analysis/status").session(here));
            mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON).content(body));
        }

        List<String> mine = forExam(id);
        assertThat(mine).hasSize(1); // 상태 확인은 남기지 않고, 자동 저장은 5분에 한 번만 남긴다
        assertThat(mine.getFirst()).contains("\"action\":\"WRITE\"");
    }

    @Test
    void recordNeverContainsClientContent() throws Exception {
        long id = exams.create(new CreateExamRequest("AW-" + System.nanoTime(), "홍길동", "2026-12-17")).getId();
        mvc.perform(get("/api/record").param("examId", String.valueOf(id)));

        assertThat(String.join("\n", forExam(id))).doesNotContain("홍길동");
    }

    @Test
    void filesOlderThanTheRetentionPeriodAreDeleted(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp) throws IOException {
        AuditLog log = new AuditLog(new com.inksight.common.AppProperties(tmp.toString(), null, null, null, null), 730);
        java.nio.file.Path audit = Files.createDirectories(tmp.resolve("audit"));
        java.time.LocalDate today = java.time.LocalDate.of(2026, 12, 17);
        java.nio.file.Path old = Files.writeString(audit.resolve("audit-2024-12-16.jsonl"), "{}\n");      // 731일 전: 지운다
        java.nio.file.Path edge = Files.writeString(audit.resolve("audit-2024-12-17.jsonl"), "{}\n");     // 730일 전: 남긴다
        java.nio.file.Path recent = Files.writeString(audit.resolve("audit-2026-12-16.jsonl"), "{}\n");
        java.nio.file.Path other = Files.writeString(audit.resolve("notes-2020-01-01.txt"), "x");           // 형식이 다르면 건드리지 않는다

        assertThat(log.deleteExpired(today)).isEqualTo(1);

        assertThat(old).doesNotExist();
        assertThat(edge).exists();
        assertThat(recent).exists();
        assertThat(other).exists();
    }

    @Test
    void zeroRetentionKeepsEverything(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp) throws IOException {
        AuditLog log = new AuditLog(new com.inksight.common.AppProperties(tmp.toString(), null, null, null, null), 0);
        java.nio.file.Path audit = Files.createDirectories(tmp.resolve("audit"));
        java.nio.file.Path ancient = Files.writeString(audit.resolve("audit-2001-01-01.jsonl"), "{}\n");

        assertThat(log.deleteExpired(java.time.LocalDate.of(2026, 12, 17))).isZero();
        assertThat(ancient).exists();
    }
}
