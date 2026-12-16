package com.inksight.common;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Getter;
import lombok.Setter;
import org.springframework.http.HttpStatus;

import java.time.LocalDateTime;

@Getter
@Setter
public class ErrorResponse {
    private boolean success;
    private int status;
    private String message;
    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss")
    private LocalDateTime timestamp;
    private String error;
    private String path;
    /** 원인을 가리는 영문 코드(없으면 null). 예: RECORD_CONFLICT */
    private String code;

    public ErrorResponse(HttpStatus httpStatus, String message, String path) {
        this.success = !httpStatus.isError();
        this.status = httpStatus.value();
        this.message = message;
        this.timestamp = LocalDateTime.now();
        this.error = httpStatus.getReasonPhrase();
        this.path = path;
    }
}
