package com.inksight.exam;

import com.inksight.exam.ExamDtos.CreateExamRequest;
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

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:renametest;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER") // 검사 기록 API는 로그인한 사람만 쓴다
class ExamRenameTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService exams;
    @Autowired ExamFileRepository files;
    @Autowired ExamStorage storage;

    private MockHttpSession here;

    private void rename(long id, String json, int expected) throws Exception {
        mvc.perform(patch("/api/exams/" + id + "").session(here).with(csrf()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().is(expected));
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
    void renameUpdatesDbAndFileAndMovesTheFile() throws Exception {
        long id = exams.create(new CreateExamRequest("RN-001", "홍길동", "2026-12-15")).getId();
        String oldFile = files.findById(id).orElseThrow().getFileName();

        rename(id, "{\"clientName\":\"  김철수 \"}", 200);

        ExamFile f = files.findById(id).orElseThrow();
        assertThat(f.getClientName()).isEqualTo("김철수");
        assertThat(f.getFileName()).isEqualTo("김철수-RN-001-" + id + ".json");
        assertThat(storage.exists(oldFile)).isFalse();
        assertThat(storage.read(f.getFileName()).getClientName()).isEqualTo("김철수");
        mvc.perform(get("/api/exams").session(here).param("q", "RN-001"))
                .andExpect(jsonPath("$.items[0].clientName").value("김철수"));

        rename(id, "{\"clientName\":\"\"}", 200); // 비우면 이름을 지운다
        assertThat(files.findById(id).orElseThrow().getClientName()).isNull();
        assertThat(storage.exists("RN-001-" + id + ".json")).isTrue();
    }

    @Test
    void tooLongOrUnknownIsRejectedInCommonFormat() throws Exception {
        long id = exams.create(new CreateExamRequest("RN-002", null, "2026-12-15")).getId();
        rename(id, "{\"clientName\":\"" + "가".repeat(46) + "\"}", 400);
        mvc.perform(patch("/api/exams/999999").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientName\":\"a\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }
}
