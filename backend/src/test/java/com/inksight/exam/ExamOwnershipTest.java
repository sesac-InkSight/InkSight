package com.inksight.exam;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.account.AccountService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ownership;MODE=MySQL")
@AutoConfigureMockMvc
class ExamOwnershipTest {
    @Autowired MockMvc mvc;
    @Autowired AccountService accounts;

    @Test
    void onlyOwnerCanListReadOrDeleteAnExam() throws Exception {
        var first = accounts.signup("first@inksight.test", "test-password-123", null);
        var second = accounts.signup("second@inksight.test", "test-password-123", null);
        var owner = user(first.getLoginId()).roles("USER");
        var other = user(second.getLoginId()).roles("USER");
        var request = post("/api/exams").with(owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"clientCode\":\"OWN-01\",\"clientName\":\"unused\",\"examDate\":\"2026-12-15\"}");
        mvc.perform(request).andExpect(status().isForbidden());
        String response = mvc.perform(request.with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.createdAt").exists())
                .andExpect(jsonPath("$.clientName").doesNotExist())
                .andExpect(jsonPath("$.examDate").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        String id = JsonMapper.builder().build().readTree(response).path("id").asString();

        mvc.perform(get("/api/exams")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/exams").with(owner)).andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(get("/api/exams").with(other)).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get("/api/exams/suggest").param("q", "OWN").with(other))
                .andExpect(jsonPath("$.length()").value(0));
        for (String path : new String[]{"/api/record", "/api/analysis"}) {
            mvc.perform(get(path).param("examId", id).with(owner)).andExpect(status().isOk());
            mvc.perform(get(path).param("examId", id).with(other)).andExpect(status().isNotFound());
        }
        mvc.perform(post("/api/record").with(other).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"examId\":" + id + ",\"responses\":[],\"baseVersion\":0}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/record").param("examId", id).with(owner))
                .andExpect(jsonPath("$.recordVersion").value(0));
        mvc.perform(delete("/api/exams/" + id).with(other).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(delete("/api/exams/" + id).with(owner).with(csrf())).andExpect(status().isNoContent());
    }
}
