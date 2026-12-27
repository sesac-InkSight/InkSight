package com.inksight.exam;

import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** /api/exams 밑에 두지 않는다: ExamInterceptor는 지운 검사를 "없는 검사"로 거절한다. 주인 확인은 ExamTrashService가 한다. */
@RestController
@RequestMapping("/api/trash")
public class ExamTrashController {
    private final ExamTrashService service;

    public ExamTrashController(ExamTrashService service) {
        this.service = service;
    }

    @GetMapping
    public List<ExamTrashService.Item> list() {
        return service.list();
    }

    @PostMapping("/{id}/restore")
    public ResponseEntity<Void> restore(@PathVariable long id) {
        service.restore(id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> purge(@PathVariable long id) {
        service.purge(id);
        return ResponseEntity.noContent().build();
    }
}
