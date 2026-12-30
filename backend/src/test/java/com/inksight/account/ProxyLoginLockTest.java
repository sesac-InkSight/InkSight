package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/** 프록시 뒤에서는 X-Forwarded-For의 실제 IP로 로그인 잠금을 센다. 한 사람이 틀려도 다른 사람은 잠기지 않는다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:proxylock;MODE=MySQL", "server.forward-headers-strategy=native"})
class ProxyLoginLockTest {
    @LocalServerPort int port;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private int login(String email, String forwardedFor) throws Exception {
        String base = "http://localhost:" + port;
        var csrf = http.send(HttpRequest.newBuilder(URI.create(base + "/api/account/csrf")).build(),
                HttpResponse.BodyHandlers.ofString());
        String cookie = csrf.headers().allValues("set-cookie").stream().filter(c -> c.startsWith("XSRF-TOKEN="))
                .findFirst().orElseThrow().split(";")[0];
        var res = http.send(HttpRequest.newBuilder(URI.create(base + "/api/account/login"))
                .header("Content-Type", "application/json").header("Cookie", cookie)
                .header("X-XSRF-TOKEN", csrf.body().replaceAll(".*\"token\":\"([^\"]+)\".*", "$1"))
                .header("X-Forwarded-For", forwardedFor)
                .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"" + email + "\",\"password\":\"wrong-pass1\",\"agreeTerms\":true,\"agreePrivacy\":true}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        return res.statusCode();
    }

    @Test
    void oneClientsFailuresDoNotLockOthersBehindTheSameProxy() throws Exception {
        int last = 0;
        for (int i = 0; i < 21; i++) { // 한 사람이 없는 계정을 계속 틀린다
            last = login("nobody" + i + "@hospital.com", "203.0.113.1");
        }
        assertThat(last).isEqualTo(429); // 이 사람은 잠긴다
        assertThat(login("other@hospital.com", "203.0.113.2")).isEqualTo(401); // 다른 사람은 그냥 틀린 것으로만 답한다
    }
}
