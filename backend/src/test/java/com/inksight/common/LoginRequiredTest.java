package com.inksight.common;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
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
    @Autowired RequestMappingHandlerMapping mappings;

    /** 로그인 없이 열어 두기로 한 API. 새 API는 여기에 없으면 로그인이 필요하다고 본다 */
    private static final Set<String> PUBLIC = Set.of(
            "GET /api/account/csrf", "GET /api/notices", "GET /api/notices/latest", "GET /api/notices/{id}",
            "GET /api/inquiries/options", "POST /api/inquiries", "GET /api/hospitals", "GET /api/ocr/status",
            "GET /api/account/me", "POST /api/account/signup", "POST /api/account/login", "POST /api/account/logout",
            "POST /api/account/password/reset", "POST /api/account/password/reset/confirm",
            "GET /api/auth/csrf", "GET /api/auth/me", "GET /api/auth/signup-open", "POST /api/auth/signup",
            "POST /api/auth/login", "POST /api/auth/logout");

    /** 모든 API를 로그아웃 상태로 호출한다. 확정·저장·삭제 같은 쓰기 요청도 막혀야 한다 */
    @Test
    @WithAnonymousUser
    void everyNonPublicApiRefusesLoggedOutRequests() throws Exception {
        List<String> open = new ArrayList<>();
        int checked = 0;
        for (var info : mappings.getHandlerMethods().keySet()) {
            for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
                if (!pattern.startsWith("/api/")) {
                    continue;
                }
                for (var method : info.getMethodsCondition().getMethods()) {
                    if (PUBLIC.contains(method + " " + pattern)) {
                        continue;
                    }
                    checked++;
                    int status = mvc.perform(request(org.springframework.http.HttpMethod.valueOf(method.name()),
                                    pattern.replaceAll("\\{[^}]+}", "1"))
                                    .contentType(MediaType.APPLICATION_JSON).content("{}"))
                            .andReturn().getResponse().getStatus();
                    // 관리자 경로는 CSRF 검사가 먼저라 403이 나올 수 있다. 어느 쪽이든 실행되면 안 된다
                    if (status != 401 && status != 403) {
                        open.add(method + " " + pattern + " -> " + status);
                    }
                }
            }
        }
        assertThat(checked).isGreaterThan(30);
        assertThat(open).as("로그아웃 상태에서 열려 있는 API").isEmpty();
    }

    @Test
    @WithAnonymousUser
    void loggedOutIsRefusedOnExamData() throws Exception {
        for (String path : new String[] {"/api/exams", "/api/exams/1", "/api/exams/1/report.docx", "/api/exams/1/report.hwpx", "/api/exams/suggest",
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
