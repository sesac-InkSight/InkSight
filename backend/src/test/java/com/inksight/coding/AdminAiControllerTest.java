package com.inksight.coding;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class AdminAiControllerTest {

    @Test
    void 내려받기는_화면과_같은_조건으로_거른다() {
        AiAccuracyService service = mock(AiAccuracyService.class);
        LocalDate day = LocalDate.of(2026, 12, 1);

        new AdminAiController(service).export(day, day, "claude-sonnet-5-5", 2);

        verify(service).latest(day, day, "claude-sonnet-5-5", 2);
    }
}
