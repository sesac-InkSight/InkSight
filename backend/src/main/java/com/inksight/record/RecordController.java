package com.inksight.record;

import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 검사 기록 화면의 자동 저장. 화면이 5초마다 반응 전체를 보내면 저장된 반응을 통째로 덮어쓴다. */
@RestController
public class RecordController {
    public record RecordRequest(@NotNull Long examId, @NotNull @Valid List<ExamDocument.Response> responses) {}

    private final ExamService exams;

    public RecordController(ExamService exams) {
        this.exams = exams;
    }

    @PostMapping("/api/record")
    @ResponseStatus(HttpStatus.OK)
    public ExamDocument record(@Valid @RequestBody RecordRequest body) {
        return exams.saveResponses(body.examId(), body.responses());
    }

    /**
     * [검사 완료]·[결과지 분석]을 누를 때 반응 전체를 한 번에 보낸다.
     * 반응을 H2에 저장하고, 기록 중이면 검사 완료로 넘긴다(JSON 파일에는 쓰지 않는다).
     */
    @PostMapping("/api/record/submit")
    public ExamDocument submit(@Valid @RequestBody RecordRequest body) {
        return exams.submitRecord(body.examId(), body.responses());
    }
}
