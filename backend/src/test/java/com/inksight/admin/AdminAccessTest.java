package com.inksight.admin;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

/** 공지 쓰기·고치기·지우기와 관리자 계정 추가는 관리자만 할 수 있다. */
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:adminaccess;MODE=MySQL")
class AdminAccessTest {
    private static final String NOTICE = "{\"title\":\"제목\",\"text\":\"본문\",\"priority\":2}";
    private static final String NEW_ADMIN = "{\"loginId\":\"second1\",\"password\":\"test1234\"}";
    @Autowired MockMvc mvc;

    private void rejectNoticeWrites(int expected) throws Exception {
        mvc.perform(post("/api/admin/notices").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(NOTICE))
                .andExpect(status().is(expected));
        mvc.perform(put("/api/admin/notices/1").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(NOTICE))
                .andExpect(status().is(expected));
        mvc.perform(delete("/api/admin/notices/1").with(csrf())).andExpect(status().is(expected));
    }

    @Test
    void noticeWritesWithoutLoginAreRejected() throws Exception {
        rejectNoticeWrites(401);
    }

    @Test
    @WithMockUser(roles = "USER")
    void noticeWritesByClinicianAreRejected() throws Exception {
        rejectNoticeWrites(403);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void adminCanWriteEditAndDeleteNotice() throws Exception {
        long id = Long.parseLong(mvc.perform(post("/api/admin/notices").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(NOTICE))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()
                .replaceAll(".*\"id\":(\\d+).*", "$1"));
        mvc.perform(put("/api/admin/notices/" + id).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"고침\",\"text\":\"본문\",\"priority\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.title").value("고침"));
        mvc.perform(delete("/api/admin/notices/" + id).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/notices/" + id)).andExpect(status().isNotFound());
    }

    @Test
    void tooLongLoginInputIsRejected() throws Exception {
        String big = "a".repeat(256);
        for (String body : new String[] {
                "{\"loginId\":\"" + big + "\",\"password\":\"x\"}",
                "{\"loginId\":\"a\",\"password\":\"" + big + "\"}"}) {
            mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        for (String body : new String[] {
                "{\"email\":\"" + big + "\",\"password\":\"x\",\"agreeTerms\":true,\"agreePrivacy\":true}",
                "{\"email\":\"a@b.com\",\"password\":\"" + big + "\",\"agreeTerms\":true,\"agreePrivacy\":true}"}) {
            mvc.perform(post("/api/account/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void addingAdminWithoutLoginIsRejected() throws Exception {
        mvc.perform(post("/api/admin/users").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(NEW_ADMIN))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser(roles = "USER")
    void addingAdminByClinicianIsRejected() throws Exception {
        mvc.perform(post("/api/admin/users").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(NEW_ADMIN))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void weakAdminPasswordIsRejected() throws Exception {
        for (String weak : new String[] {"11111111", "abcdefgh", "abc1234"}) {
            mvc.perform(post("/api/admin/users").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"loginId\":\"weak1\",\"password\":\"" + weak + "\"}"))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void invalidAdminIdIsRejected() throws Exception {
        for (String bad : new String[] {"", "abc", "a".repeat(46), "관리자계정", "has space", "me@example.com"}) {
            mvc.perform(post("/api/admin/users").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"loginId\":\"" + bad + "\",\"password\":\"test1234\"}"))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void adminCanAddAnotherAdminButNotTheSameIdTwice() throws Exception {
        mvc.perform(post("/api/admin/users").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(NEW_ADMIN))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/admin/users").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(NEW_ADMIN))
                .andExpect(status().isConflict());
    }
}
