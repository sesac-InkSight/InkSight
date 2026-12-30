package com.inksight.exam;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.inksight.score.ExamSummaryDto;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/** 검사 1건의 전체 내용. 반응과 부호는 DB(exam_coding)에, 요약표와 보고서는 검사 JSON 파일에 저장한다 */
@Data
public class ExamDocument {
    private Long id;
    private String clientCode;
    private String clientName;
    private String examDate;
    private ExamState state = ExamState.WRITING;
    private List<Response> responses = new ArrayList<>();
    private ExamSummaryDto summary;
    private Report report;
    private String updatedAt;
    /** 검사 기록의 고침 번호(DB가 기준). 화면이 자동 저장 때 되돌려 보내 두 탭의 덮어쓰기를 막는다 */
    private long recordVersion;
    /**
     * DB로 옮긴 뒤에도 파일의 report에 남겨 둔 예전 보고서의 해시(#97). 이 값이 report와 맞으면 원본은 이미 DB로 옮긴 것이다.
     * 검사 파일에만 쓴다. ExamService.get()이 비우므로 API 응답에는 나오지 않는다.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String reportInDb;
    /** 읽을 때 본 보고서 행 번호. 읽은 뒤 지워진 보고서를 저장이 되살리지 않게 비교한다. 파일과 응답에는 없다 */
    @JsonIgnore
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private Long loadedReportId;

    /** 반응 1개: 기록 화면에서 입력한 내용과 부호 */
    @Data
    public static class Response {
        private String id;
        private int no;
        private String card;
        private String response = "";
        private String inquiry = "";
        private boolean wholeW;
        /** 카드 방향: null(바로 봄 ∧), "<", ">", "v"(거꾸로 ∨). 형태질 표 항목이 방향에 따라 다르다 */
        private String rotation;
        private List<Mark> marks = new ArrayList<>();
        private Coding coding;
    }

    /** 카드 그림 위 동그라미. 좌표는 카드 이미지 크기 기준 비율(0~1) */
    @Data
    public static class Mark {
        private int order;
        @JsonProperty("center_x")
        @JsonAlias("cx")
        private double centerX;
        @JsonProperty("center_y")
        @JsonAlias("cy")
        private double centerY;
        @JsonProperty("radius_x")
        @JsonAlias("rx")
        private double radiusX;
        @JsonProperty("radius_y")
        @JsonAlias("ry")
        private double radiusY;
    }

    /** 반응 1개의 부호 제안과 확정 상태 */
    @Data
    public static class Coding {
        /** 프로그램이 판정한 반응영역 */
        private String location;
        private List<String> areaCodes = new ArrayList<>();
        private boolean spaceCandidate;
        private boolean locationUncertain;
        /** AI가 낸 부호 초안(수정 전 그대로) */
        private String aiCode;
        /** 현재 부호(임상심리사가 고친 값 포함) */
        private String code;
        private String evidence;
        /** 확신도 0~1 (테이블 정의서 EXAM_CODING.confidence) */
        private Double confidence;
        /** AI가 확인이 필요하다고 본 칸(dq, det, fq, pair, cont, p, z, sp, s). 예전 파일에는 없다 */
        private List<String> uncertainFields = new ArrayList<>();
        /** 확인 필요 칸의 대안 값. 예전 파일에는 없다 */
        private List<Alternative> alternatives = new ArrayList<>();
        private List<String> ruleIssues = new ArrayList<>();
        private String status;
        private boolean confirmed;
        private String aiModel;
        private String promptVersion;
        /** 실명 등을 가린 반응·질문 단계(AI 서버가 돌려줌). 확정할 때 정확도 기록(ai_feedback)에 남긴다 */
        private String responseMasked;
        private String reasonMasked;

        /** 예전 파일의 "높음"/"낮음"도 읽는다 */
        @JsonSetter("confidence")
        public void readConfidence(Object v) {
            if (v == null) {
                confidence = null;
            } else if (v instanceof Number n) {
                confidence = n.doubleValue();
            } else if ("높음".equals(v)) {
                confidence = 0.8;
            } else if ("낮음".equals(v)) {
                confidence = 0.4;
            } else {
                try {
                    confidence = Double.parseDouble(v.toString());
                } catch (NumberFormatException e) {
                    confidence = null;
                }
            }
        }
    }

    /** 확인 필요 칸의 대안 하나: 칸 이름과 그 칸 전체 값 */
    @Data
    public static class Alternative {
        private String field;
        private String value;
    }

    @Data
    public static class Report {
        private String aiDraft;
        private String text;
        /** 초안이 근거로 쓴 점수 */
        private Map<String, String> basis = new LinkedHashMap<>();
        private boolean confirmed;
        private String aiModel;
        private String promptVersion;
    }
}
