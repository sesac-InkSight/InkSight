package com.inksight.inquiry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.inksight.admin.CurrentUser;
import com.inksight.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class InquiryRateLimitTest {
    private final InquiryService s = new InquiryService(mock(InquiryRepository.class), mock(CurrentUser.class));

    @Test
    void eleventhInquiryFromOneIpIsRejectedButOtherIpsAreNot() {
        for (int i = 0; i < InquiryService.MAX_PER_HOUR; i++) {
            s.checkRate("6.6.6.6");
        }

        assertThatThrownBy(() -> s.checkRate("6.6.6.6")).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        s.checkRate("1.1.1.1");
    }
}
