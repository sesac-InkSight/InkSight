package com.inksight.refdata;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

/** 참고 자료 다시 읽기는 관리자만 부를 수 있다 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:refreload;MODE=MySQL")
@AutoConfigureMockMvc
class ReferenceReloadAccessTest {
    @Autowired MockMvc mvc;

    @Test
    @WithMockUser(roles = "USER")
    void clinicianIsRefused() throws Exception {
        mvc.perform(post("/api/admin/reference/reload").with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/reference/reload").with(csrf())).andExpect(status().isNotFound()); // 옛 주소는 없어졌다
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void adminCanReload() throws Exception {
        mvc.perform(post("/api/admin/reference/reload").with(csrf())).andExpect(status().isOk());
    }
}
