package com.inksight.common;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:loginrequired;MODE=MySQL")
class LoginRequiredTest {
    @Autowired MockMvc mvc;

    @Test
    @WithAnonymousUser
    void loggedOutIsRefusedOnExamData() throws Exception {
        for (String path : new String[] {"/api/exams", "/api/exams/1", "/api/exams/1/report.docx", "/api/exams/suggest",
                "/api/record?examId=1", "/api/analysis?examId=1", "/api/ocr/1", "/api/reference/hospitals"}) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    @WithAnonymousUser
    void noticesInquiriesHospitalsAndLoginStayOpen() throws Exception {
        for (String path : new String[] {"/api/notices", "/api/notices/latest", "/api/inquiries/options", "/api/hospitals?q=a",
                "/api/account/me", "/api/auth/me", "/api/ocr/status"}) {
            mvc.perform(get(path)).andExpect(status().is2xxSuccessful()); // 공지가 없으면 204
        }
    }

    @Test
    @WithMockUser(roles = "USER")
    void loggedInPasses() throws Exception {
        mvc.perform(get("/api/exams")).andExpect(status().isOk());
    }
}
