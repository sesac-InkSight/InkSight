package com.inksight.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:cookietest;MODE=MySQL")
class SessionCookieConfigTest {
    @Autowired Environment env;

    @Test
    void sessionCookieIsHardenedAndTimesOut() {
        String p = "server.servlet.session.";

        assertThat(env.getProperty(p + "cookie.http-only")).isEqualTo("true");
        assertThat(env.getProperty(p + "cookie.same-site")).isEqualTo("lax");
        assertThat(env.getProperty(p + "timeout")).isEqualTo("30m");
    }
}
