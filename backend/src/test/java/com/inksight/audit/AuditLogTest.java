package com.inksight.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:audittest;MODE=MySQL")
@AutoConfigureMockMvc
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

    @Test
    void viewAndDeleteAreRecordedWithWhoAndWhich() throws Exception {
        long id = exams.create(new CreateExamRequest("AU-" + System.nanoTime(), null, "2026-12-17")).getId();

        mvc.perform(get("/api/record").param("examId", String.valueOf(id)).with(user("kim@hospital.com").roles("USER")))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/exams/" + id).with(user("kim@hospital.com").roles("USER")))
                .andExpect(status().isNoContent());

        List<String> mine = forExam(id);
        assertThat(mine).hasSize(2);
        assertThat(mine.get(0)).contains("\"actor\":\"kim@hospital.com\"", "\"role\":\"USER\"", "\"action\":\"VIEW\"", "\"status\":200");
        assertThat(mine.get(1)).contains("\"actor\":\"kim@hospital.com\"", "\"action\":\"DELETE\"",
                "\"path\":\"/api/exams/" + id + "\"", "\"status\":204");
    }

    @Test
    void notLoggedInAndFailedAttemptsAreRecordedToo() throws Exception {
        mvc.perform(delete("/api/exams/987654")).andExpect(status().isNotFound());

        assertThat(forExam(987654)).singleElement().satisfies(l ->
                assertThat(l).contains("\"actor\":\"anonymous\"", "\"action\":\"DELETE\"", "\"status\":404"));
    }

    @Test
    void pollingAndAutosaveDoNotFloodTheLog() throws Exception {
        long id = exams.create(new CreateExamRequest("AV-" + System.nanoTime(), null, "2026-12-17")).getId();
        String body = "{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"}]}";

        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/exams/" + id + "/analysis/status"));
            mvc.perform(post("/api/record").contentType(MediaType.APPLICATION_JSON).content(body));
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
}
