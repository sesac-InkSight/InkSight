package com.inksight.audit;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/** 관리자 감사 기록 조회 */
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:adminaudit;MODE=MySQL")
class AdminAuditTest {
    @Autowired MockMvc mvc;
    @Autowired AuditLog audit;

    private void record(String actor, String action, Long examId) {
        audit.record(new AuditLog.Entry(AuditLog.now(), actor, "USER", "127.0.0.1", action, "GET", "/api/record", examId, null, 200));
    }

    @Test
    void adminSeesNewestFirstAndCanFilter() throws Exception {
        String actor = UUID.randomUUID() + "@hospital.com";
        record(actor, "VIEW", 1L);
        record(actor, "DELETE", 2L);
        record(actor, "VIEW", 3L);
        var admin = user("admin").roles("ADMIN");

        mvc.perform(get("/api/admin/audit").param("actor", actor.toUpperCase()).param("size", "2").with(admin))
                .andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.items[0].examId").value(3))
                .andExpect(jsonPath("$.items[1].examId").value(2));
        mvc.perform(get("/api/admin/audit").param("actor", actor).param("size", "2").param("page", "1").with(admin))
                .andExpect(jsonPath("$.items[0].examId").value(1));
        mvc.perform(get("/api/admin/audit").param("actor", actor).param("action", "DELETE").with(admin))
                .andExpect(jsonPath("$.totalItems").value(1));
        mvc.perform(get("/api/admin/audit").param("actor", actor).param("examId", "1").with(admin))
                .andExpect(jsonPath("$.totalItems").value(1));
        mvc.perform(get("/api/admin/audit").param("actor", actor).param("from", LocalDate.now().plusDays(1).toString())
                        .param("to", LocalDate.now().plusDays(2).toString()).with(admin))
                .andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    void onlyAdminsCanRead() throws Exception {
        mvc.perform(get("/api/admin/audit").with(user("u@hospital.com").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/audit")).andExpect(status().isUnauthorized());
    }
}
