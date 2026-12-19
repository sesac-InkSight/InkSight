package com.inksight.score;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamFile;
import lombok.Data;
import org.flywaydb.core.internal.util.JsonUtils;
import org.springframework.http.HttpStatus;
import tools.jackson.core.type.TypeReference;

import java.util.Collection;
import java.util.LinkedHashMap;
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

        Map<String, Map<String, Object>> sources = overrides.sections();

        // overrides 에는 변경될 값만 들어와있을테니, 해당 값으로만 조회해서 변경해도 될듯
        sources.forEach((section, source)-> {
            if(source != null) {
                Map<String, Object> target = this.sections().get(section);
                source.forEach((k, v) -> {
                    if(target.containsKey(k) && v != null && !String.valueOf(v).isBlank()) {
                        // 수정하기 전에 타입을 확인한다.
                        if(checkType(target.get(k)) == checkType(v)) {
                            if(checkType(v) == 5) {
                                Map<String, Object> targetMap = (Map<String, Object>) target.get(k);
                                ((Map<String, Object>) v).forEach((mapK, mapV) -> {
                                    // 맵일 경우 그 안에서 하나씩 타입 체크 하고 있는 값만 put
                                    if(checkType(targetMap.get(mapK)) == checkType(mapV)) {
                                        targetMap.put(mapK, mapV);
                                    } else {
                                        throw ApiException.badRequest(k + "의 " + mapK + " 키의 수정하려는 값이 기존 값의 타입과 일치하지 않습니다.");
                                    }
                                });
                            } else {
                                target.put(k, v);
                            }
                        } else {
                            throw ApiException.badRequest(k + " 키의 수정하려는 값이 기존 값의 타입과 일치하지 않습니다.");
                        }
                    }
                });
            }
        });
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
