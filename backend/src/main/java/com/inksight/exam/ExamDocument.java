package com.inksight.exam;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Data;

/** 로컬 JSON 파일에 저장하는 검사 1건의 전체 내용 */
@Data
public class ExamDocument {
    private Long id;
    private String clientCode;
    private String clientName;
    private String examDate;
    private ExamState state = ExamState.WRITING;
    private List<Response> responses = new ArrayList<>();
    private Summary summary;
    private Report report;
    private String updatedAt;

    /** 반응 1개: 기록 화면에서 입력한 내용과 부호 */
    @Data
    public static class Response {
        private String id;
        private int no;
        private String card;
        private String response = "";
        private String inquiry = "";
        private boolean wholeW;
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
        private String confidence;
        private List<String> ruleIssues = new ArrayList<>();
        private String status;
        private boolean confirmed;
        private String aiModel;
        private String promptVersion;
    }

    @Data
    public static class Summary {
        /** 계산값. 키는 변수 이름 */
        private Map<String, Object> values = new LinkedHashMap<>();
        /** 임상심리사가 고친 값 */
        private Map<String, Object> overrides = new LinkedHashMap<>();
        private List<String> notes = new ArrayList<>();
        private boolean confirmed;
    }

    @Data
    public static class Report {
        private String aiDraft;
        private String text;
        /** 초안이 근거로 쓴 점수 */
        private Map<String, String> basis = new LinkedHashMap<>();
        private boolean confirmed;
        private String aiModel;
    }
}
