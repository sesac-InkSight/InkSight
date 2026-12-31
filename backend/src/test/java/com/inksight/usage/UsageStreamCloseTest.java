package com.inksight.usage;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import java.net.CookieManager;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.password.PasswordEncoder;

/** [AI 사용량] 화면을 닫은 뒤에 신호를 보내도 서버에 오류가 남지 않는다. 로그아웃한 뒤 닫으면 접근 거부 오류가 남았다. 연결이 끊기는 일은 진짜 서버에서만 생긴다 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:usagestreamclose;MODE=MySQL")
class UsageStreamCloseTest {
    private static final String STREAM = "/api/admin/usage/stream";

    @LocalServerPort int port;
    @Autowired UsageStream stream;
    @Autowired AdminUserRepository users;
    @Autowired PasswordEncoder encoder;

    private final CookieManager cookies = new CookieManager();
    private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

    @BeforeEach
    void logInAsAdmin() throws Exception {
        if (users.count() == 0) {
            AdminUser admin = new AdminUser();
            admin.setEmail("stream_admin");
            admin.setPassword(encoder.encode("stream-pass-1"));
            admin.setRole(AdminUser.ROLE_ADMIN);
            users.save(admin);
        }
        assertThat(post("/api/auth/login", "{\"loginId\":\"stream_admin\",\"password\":\"stream-pass-1\"}")).isEqualTo(200);
    }

    @Test
    void closingTheScreenLeavesNoError(CapturedOutput output) throws Exception {
        closeAbruptly(openStream());
        signalUntilNoticed();
        assertThat(output.getAll()).doesNotContain("Access Denied", " ERROR ");
    }

    @Test
    void closingTheScreenAfterLogoutLeavesNoError(CapturedOutput output) throws Exception {
        Socket screen = openStream();
        assertThat(post("/api/auth/logout", "{}")).isEqualTo(200);
        closeAbruptly(screen);
        signalUntilNoticed();
        assertThat(output.getAll()).doesNotContain("Access Denied", " ERROR ");
    }

    private void signalUntilNoticed() throws InterruptedException {
        for (int i = 0; i < 5; i++) {
            stream.changed();
            Thread.sleep(200);
        }
    }

    private Socket openStream() throws Exception {
        String cookie = cookies.getCookieStore().getCookies().stream()
                .map(c -> c.getName() + "=" + c.getValue()).collect(Collectors.joining("; "));
        Socket s = new Socket("localhost", port);
        s.setSoTimeout(5000);
        s.getOutputStream().write(("GET " + STREAM + " HTTP/1.1\r\nHost: localhost:" + port + "\r\nCookie: " + cookie + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        StringBuilder got = new StringBuilder();
        while (!got.toString().contains("changed")) { // 첫 신호까지 받아야 연결이 열린 것이다
            int c = s.getInputStream().read();
            assertThat(c).as("연결이 열리기 전에 끊겼다: " + got).isNotNegative();
            got.append((char) c);
        }
        assertThat(got.toString()).startsWith("HTTP/1.1 200");
        return s;
    }

    private static void closeAbruptly(Socket s) throws Exception {
        s.setSoLinger(true, 0); // 브라우저가 화면을 닫을 때처럼 바로 끊는다
        s.close();
    }

    private int post(String path, String json) throws Exception {
        HttpResponse<String> csrf = http.send(HttpRequest.newBuilder(uri("/api/auth/csrf")).build(), HttpResponse.BodyHandlers.ofString());
        String token = csrf.body().replaceAll(".*\"token\":\"([^\"]+)\".*", "$1");
        return http.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json").header("X-XSRF-TOKEN", token)
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
