package com.inksight.common;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** 시연용 더미데이터(db/demo)는 test 프로필에서 빠지므로 따로 켜서 확인한다. SQL이 틀리면 팀원 모두의 서버가 안 켜진다. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:demodata;MODE=MySQL",
        "spring.flyway.locations=classpath:db/migration,classpath:db/demo",
        "inksight.demo-data=true"})
@AutoConfigureMockMvc
class DemoDataTest {
    @TempDir static Path storage;

    @Autowired MockMvc mvc;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("inksight.storage-path", storage::toString);
    }

    @Test
    void demoAccountSeesCodedExamsAndAdminSeesUsage() throws Exception {
        mvc.perform(get("/api/exams").with(user("demo@inksight.test").roles("USER"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(5))
                .andExpect(jsonPath("$.items[0].state").value("ENCODING"));
        mvc.perform(get("/api/admin/usage").with(user("boss").roles("ADMIN"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.succeeded").value(5))
                .andExpect(jsonPath("$.partial").value(1))
                .andExpect(jsonPath("$.failed").value(2));
    }
}
