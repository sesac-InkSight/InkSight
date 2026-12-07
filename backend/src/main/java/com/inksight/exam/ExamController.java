package com.inksight.exam;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamDtos.ExamListItem;
import com.inksight.exam.ExamDtos.PageResult;
import com.inksight.exam.ExamDtos.SaveResponsesRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/exams")
public class ExamController {
    private final ExamService service;

    public ExamController(ExamService service) {
        this.service = service;
    }

    @GetMapping
    public PageResult<ExamListItem> list(@RequestParam(required = false) String q,
                                         @RequestParam(required = false) ExamState state,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "10") int size) {
        return service.list(q, state, page, size);
    }

    @PostMapping
    public ExamDocument create(@Valid @RequestBody CreateExamRequest req) {
        return service.create(req);
    }

    @GetMapping("/{id}")
    public ExamDocument get(@PathVariable long id) {
        return service.get(id);
    }

    @PutMapping("/{id}/responses")
    public ExamDocument saveResponses(@PathVariable long id, @Valid @RequestBody SaveResponsesRequest req) {
        return service.saveResponses(id, req.responses());
    }

    @PostMapping("/{id}/complete")
    public ExamDocument complete(@PathVariable long id) {
        return service.complete(id);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
