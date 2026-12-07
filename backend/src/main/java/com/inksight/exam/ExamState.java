package com.inksight.exam;

/** 검사 진행 상태. 화면의 진행도 6단계와 1:1로 맞춘다. */
public enum ExamState {
    WRITING("기록 중"),
    EXAMINATION("검사 완료"),
    ENCODING("부호 검토"),
    SUMMARY("구조적 요약"),
    REPORT("보고서 작성"),
    COMPLETE("작성 완료");

    private final String label;

    ExamState(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    public boolean atLeast(ExamState other) {
        return ordinal() >= other.ordinal();
    }
}
