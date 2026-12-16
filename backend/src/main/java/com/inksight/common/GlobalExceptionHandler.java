package com.inksight.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 실패 응답은 모두 공통 ErrorResponse 형식으로 보낸다. */
@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> handleApi(ApiException e, WebRequest request) {
        ResponseEntity<ErrorResponse> res = error(e.getStatus(), e.getMessage(), request);
        if (e.getCode() != null && res.getBody() != null) {
            res.getBody().setCode(e.getCode());
        }
        return res;
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ErrorResponse> handleValidation(Exception e, WebRequest request) {
        return error(HttpStatus.BAD_REQUEST, "입력 값을 확인해 주세요.", request);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleTooLarge(MaxUploadSizeExceededException e, WebRequest request) {
        return error(HttpStatus.CONTENT_TOO_LARGE, "사진이 너무 큽니다. 10MB 이하로 줄여서 올려 주세요.", request);
    }

    // 나머지 런타임 오류만 캐치
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ErrorResponse> handleOther(Exception e, WebRequest request) {
        log.error("처리하지 못한 오류", e);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.", request);
    }

    private ResponseEntity<ErrorResponse> error(HttpStatus status, String message, WebRequest request) {
        return ResponseEntity.status(status).body(new ErrorResponse(status, message, extractPath(request)));
    }

    private String extractPath(WebRequest request) {
        return request.getDescription(false).replace("uri=", "");
    }
}
