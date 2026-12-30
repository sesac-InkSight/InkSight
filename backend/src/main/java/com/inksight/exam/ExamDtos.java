package com.inksight.exam;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class ExamDtos {
    private ExamDtos() {}

    public record CreateExamRequest(
            @NotBlank @Size(max = 45) String clientCode,
            @Size(max = 45) String clientName,
            @NotBlank @Pattern(regexp = "\\d{4}-\\d{2}-\\d{2}") String examDate) {}


    public record ExamListItem(
            Long id, String clientCode, String clientName, String examDate, ExamState state, String stateLabel,
            int responseCount, String updatedAt) {}

    /** 검사 정보 수정. 코드와 검사일은 보내지 않으면(null) 그대로 두고, 이름은 비우면 지운다 */
    public record UpdateExamRequest(
            @Size(max = 45) @Pattern(regexp = ".*\\S.*", message = "내담자 코드를 입력해 주세요.") String clientCode,
            @Size(max = 45) String clientName,
            @Pattern(regexp = "\\d{4}-\\d{2}-\\d{2}") String examDate) {}

    /** 검색 자동 완성 추천어. kind는 code(내담자 코드) 또는 name(이름) */
    public record Suggestion(String text, String kind) {}

    public record PageResult<T>(List<T> items, int page, int size, long totalItems, int totalPages) {}
}
