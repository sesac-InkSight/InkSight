package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@AutoConfigureMockMvc
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:emailverifytest;MODE=MySQL", "inksight.email-verification=true"})
class EmailVerificationTest {
    private static final String EMAIL = "verify@example.com";

    @Autowired MockMvc mvc;
    @Autowired AccountService accounts;
    @Autowired ResetToken tokens;
    @MockitoBean PasswordMailer mailer;

    @Test
    void onlyTheMailedLinkWithThePasswordOpensTheAccount() throws Exception {
        signup().andExpect(status().isOk()).andExpect(jsonPath("$.loggedIn").value(false));
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendVerifyLink(eq(EMAIL), link.capture());
        String token = link.getValue().substring(link.getValue().indexOf("verify=") + 7);

        login("Passw0rdA", null).andExpect(status().isBadRequest());
        login("Passw0rdA", tokens.issue(accounts.find(EMAIL))).andExpect(status().isBadRequest()); // 재설정 링크로는 안 된다
        login("wrong0000", token).andExpect(status().isUnauthorized());
        assertThat(accounts.find(EMAIL).isEmailPending()).isTrue();

        login("Passw0rdA", token).andExpect(status().isOk()).andExpect(jsonPath("$.loggedIn").value(true));
        login("Passw0rdA", null).andExpect(status().isOk()); // 다음부터는 링크가 필요 없다
        verify(mailer, times(1)).sendVerifyLink(any(), any()); // 1분 안에는 다시 보내지 않는다
    }

    private ResultActions signup() throws Exception {
        return send("signup", "{\"email\":\"" + EMAIL + "\",\"password\":\"Passw0rdA\",\"agreeTerms\":true,\"agreePrivacy\":true}");
    }

    private ResultActions login(String password, String token) throws Exception {
        return send("login", "{\"email\":\"" + EMAIL + "\",\"password\":\"" + password + "\""
                + (token == null ? "" : ",\"verifyToken\":\"" + token + "\"") + "}");
    }

    private ResultActions send(String path, String body) throws Exception {
        return mvc.perform(post("/api/account/" + path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
