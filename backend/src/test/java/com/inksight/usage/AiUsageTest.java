package com.inksight.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:aiusage;MODE=MySQL")
@AutoConfigureMockMvc
class AiUsageTest {
    @Autowired MockMvc mvc;
    @Autowired AiUsageService service;

    private static UsageMeter.Usage usage(String cost) {
        return new UsageMeter.Usage("gpt-6.1-terra", 7000, 5000, 400, cost == null ? null : new BigDecimal(cost));
    }

    @Test
    void sumsTokensCountsFailuresAndSubtractsFromTheBudget() throws Exception {
        UsageMeter partial = new UsageMeter();
        partial.start(3);
        partial.answered("gpt-6.1-terra", "7", usage("0.01"));
        partial.answered("gpt-6.1-terra", "7", usage("0.01"));
        partial.add(usage("0.01")); // 실패한 반응도 이미 쓴 금액은 센다
        service.record(AiUsage.CODING, 1, partial, null);

        UsageMeter quota = new UsageMeter();
        quota.start(2);
        quota.answered("gpt-6.1-terra", "7", usage("0.02"));
        service.record(AiUsage.CODING, 2, quota, "QUOTA");

        service.record(AiUsage.CODING, 3, new UsageMeter(), "RECORD_CHANGED"); // AI를 부르기 전에 끝난 것은 남기지 않는다

        mvc.perform(put("/api/admin/usage/budget").with(csrf()).with(user("boss").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"budgetUsd\":30,\"spentBeforeUsd\":18.44}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recordedUsd").value(0.05))
                .andExpect(jsonPath("$.remainingUsd").value(11.51))
                .andExpect(jsonPath("$.total.inputTokens").value(28000))
                .andExpect(jsonPath("$.succeeded").value(0))
                .andExpect(jsonPath("$.partial").value(1))
                .andExpect(jsonPath("$.failed").value(1));
        assertThat(service.requests("PARTIAL", 0, 20).items()).singleElement()
                .satisfies(r -> assertThat(r.failedCount()).isEqualTo(1));
    }

    @Test
    void onlyAdminsMayReadOrChangeAndAmountsAreChecked() throws Exception {
        mvc.perform(get("/api/admin/usage").with(user("doctor").roles("USER"))).andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/usage/budget").with(csrf()).with(user("boss").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"budgetUsd\":-1,\"spentBeforeUsd\":0}"))
                .andExpect(status().isBadRequest());
    }
}
