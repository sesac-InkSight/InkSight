package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamDtos.UpdateExamRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

/** 내담자 코드·이름·검사일 고치기 */
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:examupdate;MODE=MySQL")
class ExamUpdateTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService service;
    @Autowired ExamStorage storage;
    @Autowired ExamFileRepository files;

    @BeforeEach
    void signUp() throws Exception {
        TestSecurityContextHolder.clearContext();
        String email = java.util.UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/account/signup")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .session(new org.springframework.mock.web.MockHttpSession())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}"));
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
    }

    private long exam(String code) {
        return service.create(new CreateExamRequest(code, "홍길동", "2026-12-01")).getId();
    }

    @Test
    void codeNameAndDateAreChangedTogether() {
        long id = exam("U-1");
        String old = files.findById(id).orElseThrow().getFileName();

        service.update(id, new UpdateExamRequest(" U-2 ", "", "2026-11-30"));

        ExamDocument doc = service.get(id);
        assertThat(doc.getClientCode()).isEqualTo("U-2");
        assertThat(doc.getClientName()).isNull();
        assertThat(doc.getExamDate()).isEqualTo("2026-11-30");
        String now = files.findById(id).orElseThrow().getFileName();
        assertThat(storage.read(now).getExamDate()).isEqualTo("2026-11-30");
        assertThat(storage.exists(old)).isFalse();
    }

    @Test
    void anotherExamsCodeAndAnImpossibleDateAreRefused() {
        exam("U-3");
        long id = exam("U-4");

        assertThatThrownBy(() -> service.update(id, new UpdateExamRequest("u-3", null, null)))
                .isInstanceOf(ApiException.class).hasMessageContaining("이미 존재하는");
        assertThatThrownBy(() -> service.update(id, new UpdateExamRequest(null, null, "2026-02-30")))
                .isInstanceOf(ApiException.class).hasMessageContaining("올바른 날짜");
        assertThatThrownBy(() -> service.create(new CreateExamRequest("U-5", null, "2026-13-45")))
                .isInstanceOf(ApiException.class).hasMessageContaining("올바른 날짜");
        service.update(id, new UpdateExamRequest("u-4", null, null)); // 대소문자만 바꾸기
        assertThat(service.get(id).getClientCode()).isEqualTo("u-4");
    }
}
