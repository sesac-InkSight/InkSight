package com.inksight.admin;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamFile;
import com.inksight.exam.ExamFileRepository;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:admindelete;MODE=MySQL")
class AdminDeleteTest {
    @Autowired MockMvc mvc;
    @Autowired AdminService admins;
    @Autowired ExamFileRepository exams;

    private MockHttpSession login(String id) throws Exception {
        MockHttpSession s = new MockHttpSession();
        mvc.perform(post("/api/auth/login").with(csrf()).session(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + id + "\",\"password\":\"Passw0rdA\"}")).andExpect(status().isOk());
        return s;
    }

    private ResultActions remove(MockHttpSession s, Long id) throws Exception {
        return mvc.perform(delete("/api/admin/users/" + id).with(csrf()).session(s));
    }

    @Test
    void removesOtherAdminAndEndsItsSessionButKeepsSelfAndExamOwners() throws Exception {
        AdminUser me = admins.add("boss.one", "Passw0rdA");
        AdminUser leaver = admins.add("leaver", "Passw0rdA");
        AdminUser owner = admins.add("owner", "Passw0rdA");
        ExamFile exam = new ExamFile();
        exam.setUserId(owner.getId());
        exam.setClientCode("C-1");
        exam.setExamDate(LocalDate.of(2026, 12, 1));
        exams.save(exam);
        MockHttpSession here = login("boss.one");
        MockHttpSession there = login("leaver");

        remove(here, me.getId()).andExpect(status().isBadRequest());
        remove(here, owner.getId()).andExpect(status().isConflict());
        remove(here, 999_999L).andExpect(status().isNotFound());
        remove(here, leaver.getId()).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));

        mvc.perform(get("/api/auth/me").session(there)).andExpect(jsonPath("$.loggedIn").value(false));
    }
}
