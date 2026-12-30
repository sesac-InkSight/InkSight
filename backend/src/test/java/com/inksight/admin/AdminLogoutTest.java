package com.inksight.admin;

import com.inksight.account.SessionRevoker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 관리자의 강제 로그아웃. 세션이 실제로 끊기는지 보려고 사용자는 @WithMockUser 없이 진짜 가입·로그인한 세션을 쓴다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:forcelogouttest;MODE=MySQL")
@AutoConfigureMockMvc
public class AdminLogoutTest {
    private static final String PASSWORD = "test1234";

    @Autowired
    MockMvc mvc;
    @Autowired
    SessionRevoker sessions;

    private String emailA;
    private String emailB;
    private MockHttpSession userA;
    private MockHttpSession userB;
    private MockHttpSession admin;

    @BeforeEach
    void setUp() throws Exception {
        emailA = newEmail();
        emailB = newEmail();
        userA = enter("/api/account/signup", emailA);
        userB = enter("/api/account/signup", emailB);

        // 로그인 시각이 없는 세션은 다른 테스트의 전체 로그아웃 기록 때문에 끊길 수 있다
        admin = new MockHttpSession();
        sessions.markLogin(admin, "force-logout-admin"); // asAdmin()의 아이디와 같다
    }

    @Test
    @DisplayName("개별 강제 로그아웃: 대상만 끊기고, 대상은 다시 로그인할 수 있다")
    void forceLogoutOneUser() throws Exception {
        expectLoggedIn(userA);
        expectLoggedIn(userB);

        mvc.perform(post("/api/admin/users/logout/{loginId}/force", emailA)
                .session(admin).with(asAdmin()).with(csrf()))
            .andExpect(status().isOk());

        expectLoggedOut(userA);
        expectLoggedIn(userB);

        expectLoggedIn(enter("/api/account/login", emailA));
    }

    @Test
    @DisplayName("전체 강제 로그아웃: 호출한 관리자만 남고 모두 끊긴다")
    void forceLogoutEveryoneExceptCaller() throws Exception {
        expectLoggedIn(userA);
        expectLoggedIn(userB);

        mvc.perform(post("/api/admin/users/logout/force/all")
                .session(admin).with(asAdmin()).with(csrf()))
            .andExpect(status().isOk());

        expectLoggedOut(userA);
        expectLoggedOut(userB);
        mvc.perform(get("/api/admin/users").session(admin).with(asAdmin()))
            .andExpect(status().isOk());

        expectLoggedIn(enter("/api/account/login", emailA));
    }

    @Test
    @DisplayName("일반 사용자는 강제 로그아웃을 호출할 수 없고, 아무도 끊기지 않는다")
    void userCannotForceLogout() throws Exception {
        mvc.perform(post("/api/admin/users/logout/{loginId}/force", emailB).session(userA).with(csrf()))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/users/logout/force/all").session(userA).with(csrf()))
            .andExpect(status().isForbidden());

        expectLoggedIn(userA);
        expectLoggedIn(userB);
    }

    private static String newEmail() {
        return UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
    }

    private static RequestPostProcessor asAdmin() {
        return user("force-logout-admin").roles("ADMIN");
    }

    /** 가입 또는 로그인하고, 로그인된 세션을 돌려준다. */
    private MockHttpSession enter(String path, String email) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post(path).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\",\"agreeTerms\":true,\"agreePrivacy\":true}"))
            .andExpect(status().isOk());
        return session;
    }

    private void expectLoggedIn(MockHttpSession session) throws Exception {
        mvc.perform(get("/api/account/me").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.loggedIn").value(true));
    }

    /** 로그인이 필요한 API는 401, 로그인 상태 조회는 로그아웃으로 답해야 한다. */
    private void expectLoggedOut(MockHttpSession session) throws Exception {
        mvc.perform(get("/api/exams").session(session))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/account/me").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.loggedIn").value(false));
    }
}
