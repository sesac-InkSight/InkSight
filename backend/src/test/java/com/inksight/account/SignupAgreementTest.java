package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.admin.AdminUserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** 약관과 개인정보 동의 없이는 가입할 수 없고, 동의한 때를 남긴다. */
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:signupagree;MODE=MySQL")
class SignupAgreementTest {
    @Autowired MockMvc mvc;
    @Autowired AdminUserRepository users;

    private void signup(String email, String agreements, int expected) throws Exception {
        mvc.perform(post("/api/account/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"test1234\"" + agreements + "}"))
                .andExpect(status().is(expected));
    }

    @Test
    void bothAgreementsAreRequiredAndRecorded() throws Exception {
        signup("no@hospital.com", "", 400);
        signup("no@hospital.com", ",\"agreeTerms\":true", 400);
        signup("no@hospital.com", ",\"agreeTerms\":true,\"agreePrivacy\":false", 400);
        assertThat(users.existsByEmail("no@hospital.com")).isFalse();

        signup("yes@hospital.com", ",\"agreeTerms\":true,\"agreePrivacy\":true", 200);
        assertThat(users.findByEmail("yes@hospital.com").orElseThrow().getTermsAgreedAt()).isNotNull();
    }
}
