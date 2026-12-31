package com.inksight.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * 관리자 사용자 리스트의 로그인 상태(loggedIn)와 로그인 차단.
 * 세션이 열리고 닫히는 것을 보려고 사용자는 @WithMockUser 없이 진짜 가입·로그인한 세션을 쓴다.
 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:loginstatusguardtest;MODE=MySQL",
    "inksight.signup-limit-per-ip=100"
})@AutoConfigureMockMvc
class LoginStatusAndGuardTest {
    private static final String PASSWORD = "test1234";
    private static final String GUARD_ONE = "/api/admin/users/guard/{loginId}";
    private static final String GUARD_ALL = "/api/admin/users/guard";

    @Autowired
    private MockMvc mvc;

    private final MockHttpSession admin = new MockHttpSession();
    private String email;
    private MockHttpSession firstDevice;

    @BeforeEach
    void setUp() throws Exception {
        email = newEmail();
        firstDevice = signup(email);
    }

    // ---- 로그인 상태 ----

    @Test
    @DisplayName("로그인 상태: 로그인하면 로그인, 로그아웃하면 로그아웃으로 보인다")
    void statusFollowsLoginAndLogout() throws Exception {
        expectInList("loggedIn", true);

        logout(firstDevice);
        expectInList("loggedIn", false);

        login(email, new MockHttpSession(), false).andExpect(status().isOk());
        expectInList("loggedIn", true);
    }

    @Test
    @DisplayName("로그인 상태: 여러 기기 중 하나만 로그아웃하면 로그인으로 유지된다")
    void staysLoggedInWhileAnotherDeviceIsOpen() throws Exception {
        MockHttpSession secondDevice = new MockHttpSession();
        login(email, secondDevice, false).andExpect(status().isOk());

        logout(firstDevice);
        expectInList("loggedIn", true);

        logout(secondDevice);
        expectInList("loggedIn", false);
    }

    @Test
    @DisplayName("로그인 상태: 강제 로그아웃하면 사용자가 다시 요청하기 전에도 바로 로그아웃으로 보인다")
    void forceLogoutChangesStatusImmediately() throws Exception {
        expectInList("loggedIn", true);

        asAdmin(post("/api/admin/users/logout/{loginId}/force", email));

        expectInList("loggedIn", false);
    }

    // ---- 로그인 차단 ----

    @Test
    @DisplayName("개별 차단: 새 로그인만 막고 열린 세션은 유지하며, 해제하면 다시 로그인된다")
    void guardBlocksOnlyNewLogins() throws Exception {
        guard(post(GUARD_ONE, email));

        login(email, new MockHttpSession(), false).andExpect(status().isLocked())
            .andExpect(jsonPath("$.message").value(containsString("로그인이 제한된 계정입니다")));
        expectMe(firstDevice, true);
        expectInList("guarded", true);

        asAdmin(delete(GUARD_ONE, email));
        login(email, new MockHttpSession(), false).andExpect(status().isOk());
    }

    @Test
    @DisplayName("개별 차단: 자동 로그인도 막히고, 해제하면 남은 쿠키로 다시 로그인된다")
    void guardBlocksRememberMe() throws Exception {
        Cookie[] cookies = Arrays.stream(login(email, new MockHttpSession(), true).andExpect(status().isOk())
                .andReturn().getResponse().getCookies())
            .filter(c -> c.getMaxAge() > 0) // 지우는 쿠키와 CSRF 쿠키는 뺀다
            .toArray(Cookie[]::new);
        assertThat(cookies).as("자동 로그인 쿠키").isNotEmpty();

        guard(post(GUARD_ONE, email));
        expectMe(new MockHttpSession(), false, cookies); // 새 세션이라 자동 로그인 쿠키만 있다

        asAdmin(delete(GUARD_ONE, email));
        expectMe(new MockHttpSession(), true, cookies);
    }

    @Test
    @DisplayName("전체 차단: 모든 사용자를 막고, 전체 해제해도 개별로 차단한 사용자는 계속 막힌다")
    void releaseAllKeepsIndividualGuard() throws Exception {
        String other = newEmail();
        signup(other);

        guard(post(GUARD_ONE, email));
        guard(post(GUARD_ALL));
        login(email, new MockHttpSession(), false).andExpect(status().isLocked());
        login(other, new MockHttpSession(), false).andExpect(status().isLocked());

        asAdmin(delete(GUARD_ALL));
        login(email, new MockHttpSession(), false).andExpect(status().isLocked());
        login(other, new MockHttpSession(), false).andExpect(status().isOk());
    }

    // ---- 공통 ----

    private static String newEmail() {
        return UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
    }

    private static RequestPostProcessor adminUser() {
        return user("login-test-admin").roles("ADMIN");
    }

    /** 관리자로 요청하고 성공을 확인한다 */
    private void asAdmin(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request.session(admin).with(adminUser()).with(csrf()))
            .andExpect(status().isOk());
    }

    private void guard(MockHttpServletRequestBuilder request) throws Exception {
        asAdmin(request.contentType(MediaType.APPLICATION_JSON).content("{\"minutes\":10}"));
    }

    /** 가입하고, 바로 로그인된 세션을 돌려준다 */
    private MockHttpSession signup(String loginId) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/signup").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + loginId + "\",\"password\":\"" + PASSWORD
                    + "\",\"agreeTerms\":true,\"agreePrivacy\":true}"))
            .andExpect(status().isOk());
        return session;
    }

    private ResultActions login(String loginId, MockHttpSession session, boolean rememberMe) throws Exception {
        return mvc.perform(post("/api/account/login").session(session).with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + loginId + "\",\"password\":\"" + PASSWORD
                + "\",\"rememberMe\":" + rememberMe + "}"));
    }

    private void logout(MockHttpSession session) throws Exception {
        mvc.perform(post("/api/account/logout").session(session).with(csrf()))
            .andExpect(status().isOk());
    }

    /** 관리자 사용자 리스트에서 이 사용자의 값을 확인한다 */
    private void expectInList(String field, boolean expected) throws Exception {
        mvc.perform(get("/api/admin/users").param("role", "USER").session(admin).with(adminUser()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.loginId == '" + email + "')]." + field).value(expected));
    }

    /** 이 세션(과 쿠키)으로 접속한 사용자가 로그인되어 있는지 확인한다 */
    private void expectMe(MockHttpSession session, boolean loggedIn, Cookie... cookies) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/account/me").session(session);
        if (cookies.length > 0) {
            request.cookie(cookies);
        }
        mvc.perform(request)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.loggedIn").value(loggedIn));
    }
}
