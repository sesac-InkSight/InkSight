package com.inksight.exam;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class ExamDtos {
    private ExamDtos() {}

    public record CreateExamRequest(
            @NotBlank @Size(max = 45) String clientCode,
            @Size(max = 45) String clientName,
            @NotBlank @Pattern(regexp = "\\d{4}-\\d{2}-\\d{2}") String examDate) {}

    public record SaveResponsesRequest(@NotNull @Valid List<ExamDocument.Response> responses) {}

    public record ExamListItem(
            Long id, String clientCode, String clientName, String examDate, ExamState state, String stateLabel,
            int responseCount, String updatedAt) {}

    public record PageResult<T>(List<T> items, int page, int size, long totalItems, int totalPages) {}
}
