package com.inksight.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/** 화면과 서버의 도메인이 달라 화면이 쿠키를 못 읽어도, 응답 본문의 토큰으로 요청할 수 있다 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:crosscsrf;MODE=MySQL",
        "server.servlet.session.cookie.same-site=none", "server.servlet.session.cookie.secure=true"})
class CrossDomainCsrfTest {
    @LocalServerPort int port;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private int login(String cookie, String token) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/account/login"))
                .header("Content-Type", "application/json").header("Cookie", cookie)
                .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"no@example.com\",\"password\":\"wrong-pass1\",\"agreeTerms\":true,\"agreePrivacy\":true}"));
        if (token != null) {
            req.header("X-XSRF-TOKEN", token);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    @Test
    void tokenFromTheResponseBodyIsAccepted() throws Exception {
        var res = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/account/csrf")).build(),
                HttpResponse.BodyHandlers.ofString());
        String setCookie = res.headers().allValues("set-cookie").stream().filter(c -> c.startsWith("XSRF-TOKEN="))
                .findFirst().orElseThrow();
        String cookie = setCookie.split(";")[0];
        String token = res.body().replaceAll(".*\"token\":\"([^\"]+)\".*", "$1");

        assertThat(setCookie).contains("SameSite=none", "Secure", "HttpOnly"); // 다른 도메인의 요청에도 쿠키가 따라온다
        assertThat(login(cookie, token)).isEqualTo(401); // CSRF는 통과하고 비밀번호가 틀렸다는 답
        assertThat(login(cookie, null)).isNotEqualTo(401).isGreaterThanOrEqualTo(400);
        assertThat(login(cookie, "wrong-token")).isNotEqualTo(401).isGreaterThanOrEqualTo(400);
    }
}
