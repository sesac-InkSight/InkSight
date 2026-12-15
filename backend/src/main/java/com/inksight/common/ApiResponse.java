package com.inksight.common;

import lombok.Getter;
import lombok.Setter;

/** 공통 응답 객체 */
@Setter
@Getter
public class ApiResponse<T> {
    private boolean success;
    private String code; // CREATED, SUCCESS 같은 내용이 필요할 경우 사용
    private String message;
    private T data;
    private PageResponse<T> pageInfo;

    public ApiResponse() {
    }

    public ApiResponse(T data) {
        this.data = data;
        this.success = true;
        this.message = "요청을 성공적으로 수행했습니다.";
    }

    public ApiResponse(T data, String message) {
        this.data = data;
        this.message = message;
        this.success = true;
    }

    public ApiResponse(T data, String message, String code) {
        this.data = data;
        this.message = message;
        this.code = code;
        this.success = true;
    }

    public ApiResponse(T data, PageResponse<T> pageInfo) {
        this.data = data;
        this.pageInfo = pageInfo;
        this.success = true;
    }

    public ApiResponse(T data, String message, PageResponse<T> pageInfo) {
        this.data = data;
        this.message = message;
        this.pageInfo = pageInfo;
        this.success = true;
    }
}
