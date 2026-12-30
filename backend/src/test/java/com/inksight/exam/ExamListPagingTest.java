package com.inksight.exam;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamDtos.ExamListItem;
import com.inksight.exam.ExamDtos.PageResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 파일이 없는 행은 목록에서 빠지므로 쪽 수도 그것을 빼고 세야 한다("2건인데 1/2쪽" 방지) */
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:examlistpaging;MODE=MySQL")
class ExamListPagingTest {
    @Autowired ExamService service;
    @Autowired ExamFileRepository files;
    @Autowired ExamStorage storage;
    @Autowired MockMvc mvc;

    @BeforeEach
    private void signUp() throws Exception {
        String email = UUID.randomUUID().toString().substring(0, 5) + "@hospital.com";
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"password\":\"" + "test1234" + "\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());

        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
    }

    @Test
    void pagesAreCountedWithoutRowsWhoseFileIsMissing() {
        String tag = "PG" + System.nanoTime();
        for (int i = 0; i < 12; i++) {
            service.create(new CreateExamRequest(tag + "-" + i, null, "2026-12-" + (10 + i)));
        }
        // 12건 중 10건은 파일을 지워 고아 행으로 만든다
        var mine = files.findAll().stream().filter(f -> f.getClientCode().startsWith(tag)).toList();
        mine.subList(0, 10).forEach(f -> storage.delete(f.getFileName()));

        PageResult<ExamListItem> p0 = service.list(tag, null, 0, 10);
        assertThat(p0.items()).hasSize(2);
        assertThat(p0.totalItems()).isEqualTo(2);
        assertThat(p0.totalPages()).isEqualTo(1);
        assertThat(service.list(tag, null, 1, 10).items()).isEmpty(); // 범위를 벗어난 쪽도 오류 없이 빈 목록
    }

    @Test
    void realPagingStillWorks() {
        String tag = "PW" + System.nanoTime();
        for (int i = 0; i < 12; i++) {
            service.create(new CreateExamRequest(tag + "-" + i, null, "2026-11-" + (10 + i)));
        }
        assertThat(service.list(tag, null, 0, 10).items()).hasSize(10);
        PageResult<ExamListItem> p1 = service.list(tag, null, 1, 10);
        assertThat(p1.items()).hasSize(2);
        assertThat(p1.totalPages()).isEqualTo(2);
    }
}
