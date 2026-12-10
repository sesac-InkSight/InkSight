package com.inksight.notice;

import org.springframework.http.ResponseEntity;
import com.inksight.exam.ExamDtos.PageResult;
import com.inksight.notice.NoticeService.NoticeItem;
import com.inksight.notice.NoticeService.NoticeRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 공지 조회는 누구나(/api/notices), 작성·수정·삭제는 관리자만(/api/admin/notices) */
@RestController
public class NoticeController {
    private final NoticeService notices;

    public NoticeController(NoticeService notices) {
        this.notices = notices;
    }

    @GetMapping("/api/notices")
    public PageResult<NoticeItem> list(@RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "10") int size) {
        return notices.list(page, size);
    }

    /** 가장 최근에 쓴 공지 1개. 공지가 없으면 204 */
    @GetMapping("/api/notices/latest")
    public ResponseEntity<NoticeItem> latest() {
        return notices.latest().map(ResponseEntity::ok).orElse(ResponseEntity.noContent().build());
    }

    @GetMapping("/api/notices/{id}")
    public NoticeItem get(@PathVariable long id) {
        return notices.get(id);
    }

    @PostMapping("/api/admin/notices")
    @ResponseStatus(HttpStatus.CREATED)
    public NoticeItem create(@Valid @RequestBody NoticeRequest body) {
        return notices.create(body);
    }

    @PutMapping("/api/admin/notices/{id}")
    public NoticeItem update(@PathVariable long id, @Valid @RequestBody NoticeRequest body) {
        return notices.update(id, body);
    }

    @DeleteMapping("/api/admin/notices/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        notices.delete(id);
    }
}
