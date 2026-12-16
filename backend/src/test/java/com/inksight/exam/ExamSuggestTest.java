package com.inksight.exam;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.account.AccountService;
import com.inksight.admin.AdminUserRepository;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:suggesttest;MODE=MySQL")
@WithMockUser(username = "clinician@inksight.test")
@AutoConfigureMockMvc
class ExamSuggestTest {
    private static final String LOGIN = "clinician@inksight.test";
    @Autowired AccountService accounts;
    @Autowired AdminUserRepository users;

    @BeforeEach
    void createClinician() {
        if (users.findByLoginId(LOGIN).isEmpty()) {
            accounts.signup(LOGIN, "test-password-123", null);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ExamService exams;

    @Test
    void suggestsOnlyOwnedCodes() throws Exception {
        exams.create(new CreateExamRequest("ZQ-001"));
        exams.create(new CreateExamRequest("ZQ-002"));
        mvc.perform(get("/api/exams/suggest").param("q", "zq-"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].kind").value("code"));
        mvc.perform(get("/api/exams/suggest").param("q", "길동"))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/exams/suggest").param("q", "   "))
                .andExpect(jsonPath("$.length()").value(0));
    }
}
