package com.inksight.score;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.inksight.common.ApiException;
import com.inksight.exam.ExamFile;
import lombok.Data;
import org.flywaydb.core.internal.util.JsonUtils;
import org.springframework.http.HttpStatus;
import tools.jackson.core.type.TypeReference;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Data
public class ExamSummaryDto {
    private Long summaryId;
    private Long examId;
    // record 를 사용해서 객체로 만들기에는 키 값이 + 나 - 같은 변수명으로 만들기 애매한게 많음
    private Map<String, Object> location = new LinkedHashMap<>();
    private Map<String, Object> fq = new LinkedHashMap<>();
    private Map<String, Object> determinants = new LinkedHashMap<>();
    private Map<String, Object> contents = new LinkedHashMap<>();
    private Map<String, Object> approach = new LinkedHashMap<>();
    private Map<String, Object> specialScores = new LinkedHashMap<>();
    private Map<String, Object> core = new LinkedHashMap<>();
    private Map<String, Object> ideation = new LinkedHashMap<>();
    private Map<String, Object> affect = new LinkedHashMap<>();
    private Map<String, Object> mediation = new LinkedHashMap<>();
    private Map<String, Object> processing = new LinkedHashMap<>();
    private Map<String, Object> interpersonal = new LinkedHashMap<>();
    private Map<String, Object> selfPerception = new LinkedHashMap<>();
    private Map<String, Object> specialIndices = new LinkedHashMap<>();

    /** 추가 기록 사항 */
    private String note;
    private boolean confirmed;
    /** 계산값과 다르게 직접 고친 칸("core.R"). 저장할 때 계산한다 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY) // 고친 칸이 없으면 저장·응답에 넣지 않는다
    private List<String> overridden = new ArrayList<>();

    public ExamSummaryDto() {
    }

    public ExamSummaryDto(Long summaryId, Long examId, Map<String, Object> location, Map<String, Object> fq
        , Map<String, Object> determinants, Map<String, Object> contents, Map<String, Object> approach
        , Map<String, Object> specialScores, Map<String, Object> core, Map<String, Object> ideation
        , Map<String, Object> affect, Map<String, Object> mediation, Map<String, Object> processing
        , Map<String, Object> interpersonal, Map<String, Object> selfPerception, Map<String, Object> specialIndices) {
        this.summaryId = summaryId;
        this.examId = examId;
        this.location = location;
        this.fq = fq;
        this.determinants = determinants;
        this.contents = contents;
        this.approach = approach;
        this.specialScores = specialScores;
        this.core = core;
        this.ideation = ideation;
        this.affect = affect;
        this.mediation = mediation;
        this.processing = processing;
        this.interpersonal = interpersonal;
        this.selfPerception = selfPerception;
        this.specialIndices = specialIndices;
    }

    public static ExamSummaryDto from(ExamSummary summary) {
        ExamSummaryDto dto = new ExamSummaryDto();

        dto.setSummaryId(summary.getId());
        dto.setExamId(summary.getExam().getId());
        // JSON 문자열을 Map 으로 변환
        dto.setLocation(JsonUtils.parseJson(summary.getLocation(), new TypeReference<Map<String, Object>>() { }));
        dto.setFq(JsonUtils.parseJson(summary.getFq(), new TypeReference<Map<String, Object>>() { }));
        dto.setDeterminants(JsonUtils.parseJson(summary.getDeterminants(), new TypeReference<Map<String, Object>>() { }));
        dto.setContents(JsonUtils.parseJson(summary.getContents(), new TypeReference<Map<String, Object>>() { }));
        dto.setApproach(JsonUtils.parseJson(summary.getApproach(), new TypeReference<Map<String, Object>>() { }));
        dto.setSpecialScores(JsonUtils.parseJson(summary.getSpecialScores(), new TypeReference<Map<String, Object>>() { }));
        dto.setCore(JsonUtils.parseJson(summary.getCore(), new TypeReference<Map<String, Object>>() { }));
        dto.setIdeation(JsonUtils.parseJson(summary.getIdeation(), new TypeReference<Map<String, Object>>() { }));
        dto.setAffect(JsonUtils.parseJson(summary.getAffect(), new TypeReference<Map<String, Object>>() { }));
        dto.setMediation(JsonUtils.parseJson(summary.getMediation(), new TypeReference<Map<String, Object>>() { }));
        dto.setProcessing(JsonUtils.parseJson(summary.getProcessing(), new TypeReference<Map<String, Object>>() { }));
        dto.setInterpersonal(JsonUtils.parseJson(summary.getInterpersonal(), new TypeReference<Map<String, Object>>() { }));
        dto.setSelfPerception(JsonUtils.parseJson(summary.getSelfPerception(), new TypeReference<Map<String, Object>>() { }));
        dto.setSpecialIndices(JsonUtils.parseJson(summary.getSpecialIndices(), new TypeReference<Map<String, Object>>() { }));
        dto.setNote(summary.getNote());

        return dto;
    }

    public ExamSummary toEntity() {
        ExamSummary summary = new ExamSummary();
        ExamFile exam = new ExamFile();
        exam.setId(examId);

        if(summaryId != null) summary.setId(summaryId);
        summary.setExam(exam);
        summary.setLocation(JsonUtils.toJson(location));
        summary.setFq(JsonUtils.toJson(fq));
        summary.setDeterminants(JsonUtils.toJson(determinants));
        summary.setContents(JsonUtils.toJson(contents));
        summary.setApproach(JsonUtils.toJson(approach));
        summary.setSpecialScores(JsonUtils.toJson(specialScores));
        summary.setCore(JsonUtils.toJson(core));
        summary.setIdeation(JsonUtils.toJson(ideation));
        summary.setAffect(JsonUtils.toJson(affect));
        summary.setMediation(JsonUtils.toJson(mediation));
        summary.setProcessing(JsonUtils.toJson(processing));
        summary.setInterpersonal(JsonUtils.toJson(interpersonal));
        summary.setSelfPerception(JsonUtils.toJson(selfPerception));
        summary.setSpecialIndices(JsonUtils.toJson(specialIndices));
        summary.setNote(note);

        return summary;
    }

    /** 사용자가 입력한 새로운 요약표 값으로 덮어쓰기 */
    public void update(ExamSummaryDto overrides) {
        if(overrides == null) throw new ApiException(HttpStatus.BAD_REQUEST, "변경할 값이 존재하지 않습니다.");

        Map<String, Map<String, Object>> targets = this.sections();
        // 전부 검증한 뒤 한 번에 반영한다. (중간에 실패해도 일부만 바뀌지 않도록)
        List<Runnable> changes = new ArrayList<>();

        overrides.sections().forEach((section, source) -> {
            // location ~ specialScores 는 수정 대상이 아니므로 무시한다.
            if(!SummarySchema.isEditable(section)) return;

            Map<String, Object> target = targets.get(section);
            if(source == null || target == null) return;

            source.forEach((k, v) -> {
                if(!target.containsKey(k) || isEmpty(v)) return;

                String path = SummarySchema.label(section) + " " + k;
                if(target.get(k) instanceof Map<?, ?> nested) {
                    collectNested(section, k, nested, v, changes);
                } else {
                    Object converted = convert(path, SummarySchema.typeOf(section, k), v);
                    changes.add(() -> target.put(k, converted));
                }
            });
        });

        changes.forEach(Runnable::run);
    }

    /** 값이 Map 인 항목은 안쪽 키마다 변환한다. */
    @SuppressWarnings("unchecked")
    private void collectNested(String section, String key, Map<?, ?> nested, Object value, List<Runnable> changes) {
        String path = SummarySchema.label(section) + " " + key;
        if(!(value instanceof Map<?, ?> source)) {
            throw ApiException.badRequest(path + " 항목은 객체 형태여야 합니다.");
        }

        Map<String, Object> target = (Map<String, Object>) nested;
        source.forEach((rawKey, v) -> {
            String subKey = String.valueOf(rawKey);
            if(isEmpty(v)) return;
            if(!target.containsKey(subKey)) {
                throw ApiException.badRequest(path + " " + subKey + " 은(는) 존재하지 않는 항목입니다.");
            }
            Object converted = convert(path + " " + SummarySchema.label(subKey), SummarySchema.typeOf(section, key, subKey), v);
            changes.add(() -> target.put(subKey, converted));
        });
    }

    private static Object convert(String path, FieldType type, Object value) {
        if(type == null) throw ApiException.badRequest(path + " 항목의 타입이 정의되어 있지 않습니다.");
        try {
            return type.convert(value);
        } catch(IllegalArgumentException e) {
            throw ApiException.badRequest(path + ": " + e.getMessage());
        }
    }

    private static boolean isEmpty(Object v) {
        return v == null || (v instanceof String s && s.isBlank());
    }

    /** 구조적 요약 섹션들 (선언 순서 유지) */
    public Map<String, Map<String, Object>> sections() {
        Map<String, Map<String, Object>> m = new LinkedHashMap<>();
        m.put("location",       location);
        m.put("fq",             fq);
        m.put("determinants",   determinants);
        m.put("contents",       contents);
        m.put("approach",       approach);
        m.put("specialScores",  specialScores);
        m.put("core",           core);
        m.put("ideation",       ideation);
        m.put("affect",         affect);
        m.put("mediation",      mediation);
        m.put("processing",     processing);
        m.put("interpersonal",  interpersonal);
        m.put("selfPerception", selfPerception);
        m.put("specialIndices", specialIndices);
        return m;
    }

    /** 타입 체크 : 커다란 타입 분류의 번호 반환 */
    private int checkType(Object v) {
        if(v == null) return -1;
        if(v instanceof Number) return 1;
        if(v instanceof CharSequence) return 2;
        if(v instanceof Character) return 3;
        if(v instanceof Boolean) return 4;
        if(v instanceof Map) return 5;
        if(v instanceof Collection<?> || v.getClass().isArray()) return 6;
        return 0;
    }
}
