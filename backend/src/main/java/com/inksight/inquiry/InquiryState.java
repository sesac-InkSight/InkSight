package com.inksight.inquiry;

/** 문의 해결 상태. 관리자가 어느 상태로든 바꿀 수 있다. */
public enum InquiryState {
    WAITING("대기"),
    IN_PROGRESS("처리 중"),
    RESOLVED("해결");

    private final String label;

    InquiryState(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
