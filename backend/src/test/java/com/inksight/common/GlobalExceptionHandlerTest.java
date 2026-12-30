package com.inksight.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

class GlobalExceptionHandlerTest {
    @Test
    void tooLargeUploadUsesTheCommonErrorResponse() {
        var request = new ServletWebRequest(new MockHttpServletRequest("POST", "/api/inquiries"));

        var body = new GlobalExceptionHandler()
                .handleTooLarge(new MaxUploadSizeExceededException(10), request).getBody();

        assertThat(body.getStatus()).isEqualTo(413);
        assertThat(body.getMessage()).startsWith("파일이 너무 큽니다"); // 어느 업로드에나 쓰인다
        assertThat(body.getError()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE.getReasonPhrase());
        assertThat(body.isSuccess()).isFalse();
        assertThat(body.getMessage()).contains("10MB");
        assertThat(body.getPath()).isEqualTo("/api/inquiries");
    }
}
