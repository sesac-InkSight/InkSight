package com.inksight.ocr;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

/** 검사의 주인은 실제 계정이어야 하므로, 새 계정으로 가입해 로그인된 세션을 돌려준다. 이 계정이 시험 중의 로그인 사용자가 된다. */
final class OcrTestAccounts {
    private OcrTestAccounts() {}

    /** 사진을 올릴 수 있게 개인정보 수집 동의까지 마친 계정 */
    static MockHttpSession signUp(MockMvc mvc, String role) throws Exception {
        MockHttpSession session = signUpWithoutConsent(mvc, role);
        var login = TestSecurityContextHolder.getContext().getAuthentication();
        mvc.perform(post("/api/ocr/consent").with(csrf()).session(session));
        TestSecurityContextHolder.setAuthentication(login); // 요청이 끝나면 지워지므로 다시 둔다
        return session;
    }

    static MockHttpSession signUpWithoutConsent(MockMvc mvc, String role) throws Exception {
        TestSecurityContextHolder.clearContext(); // 앞 사람의 로그인 상태가 남아 있으면 새 세션이 무효가 된다
        String email = UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}"));
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, role));
        return session;
    }
}
