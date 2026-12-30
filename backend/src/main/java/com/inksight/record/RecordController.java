package com.inksight.record;

import com.inksight.audit.AuditInterceptor;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 검사 기록 화면의 자동 저장. 화면이 5초마다 반응 전체를 보내면 저장된 반응을 통째로 덮어쓴다. */
@RestController
public class RecordController {
    /** baseVersion: 화면이 마지막으로 받은 기록 번호(ExamDocument.recordVersion). 없으면 번호 확인 없이 덮어쓴다 */
    public record RecordRequest(@NotNull Long examId, @NotNull @Valid List<ExamDocument.Response> responses,
                                Long baseVersion) {}

    public record Word(@NotBlank String from, String to) {}

    public record WordsRequest(@NotNull Long examId, @NotNull @Valid List<Word> words) {}

    public record WordsResult(int replaced) {}

    private final ExamService exams;

    public RecordController(ExamService exams) {
        this.exams = exams;
    }

    /** 검사 기록 화면을 채울 검사 한 건(자동 저장한 반응 포함) */
    @GetMapping("/api/record")
    public ExamDocument get(@RequestParam long examId) {
        exams.requireOwned(examId);
        return exams.get(examId);
    }

    @PostMapping("/api/record")
    @ResponseStatus(HttpStatus.OK)
    public ExamDocument record(@Valid @RequestBody RecordRequest body) {
        exams.requireOwned(body.examId());
        AuditInterceptor.target(body.examId());
        return exams.saveResponses(body.examId(), body.responses(), body.baseVersion());
    }

    /** 대체할 단어 목록으로 반응(response)과 질문 단계 답변(reason)의 단어를 모두 바꾼다. 바뀐 반응 수를 돌려준다. */
    @PatchMapping("/api/record/words")
    public WordsResult replaceWords(@Valid @RequestBody WordsRequest body) {
        exams.requireOwned(body.examId());
        AuditInterceptor.target(body.examId());
        return new WordsResult(exams.replaceWords(body.examId(),
                body.words().stream().map(w -> new String[] {w.from(), w.to() == null ? "" : w.to()}).toList()));
    }

    /**
     * [검사 완료]·[결과지 분석]을 누를 때 반응 전체를 한 번에 보낸다.
     * 반응을 DB에 저장하고, 기록 중이면 검사 완료로 넘긴다(JSON 파일에는 쓰지 않는다).
     */
    @PostMapping("/api/record/submit")
    public ExamDocument submit(@Valid @RequestBody RecordRequest body) {
        exams.requireOwned(body.examId());
        AuditInterceptor.target(body.examId());
        return exams.submitRecord(body.examId(), body.responses(), body.baseVersion());
    }
}
