package com.inksight.notice;

import com.inksight.admin.CurrentUser;
import com.inksight.common.ApiException;
import com.inksight.exam.ExamDtos.PageResult;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.format.DateTimeFormatter;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 공지 사항: 누구나 보고, 관리자만 쓰고 고치고 지운다 */
@Service
public class NoticeService {
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public record NoticeRequest(
            @NotBlank @Size(max = 200) String title,
            @NotBlank @Size(max = 4000) String text,
            @Min(1) @Max(4) int priority) {}

    public record NoticeItem(Long id, String title, String text, int priority, String createdAt, String updatedAt) {}

    private final NoticeRepository notices;
    private final CurrentUser currentUser;

    public NoticeService(NoticeRepository notices, CurrentUser currentUser) {
        this.notices = notices;
        this.currentUser = currentUser;
    }

    public PageResult<NoticeItem> list(int page, int size) {
        Page<Notice> p = notices.findAllByOrderByPriorityAscCreatedAtDesc(
                PageRequest.of(Math.max(0, page), Math.min(Math.max(1, size), 50)));
        return new PageResult<>(p.getContent().stream().map(NoticeService::toItem).toList(), p.getNumber(),
                p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    /** 가장 최근에 쓴 공지. 없으면 비어 있다. */
    public java.util.Optional<NoticeItem> latest() {
        return notices.findFirstByOrderByCreatedAtDescIdDesc().map(NoticeService::toItem);
    }

    public NoticeItem get(long id) {
        return toItem(find(id));
    }

    @Transactional
    public NoticeItem create(NoticeRequest body) {
        Notice n = new Notice();
        n.setUserId(currentUser.id());
        apply(n, body);
        return toItem(notices.save(n));
    }

    @Transactional
    public NoticeItem update(long id, NoticeRequest body) {
        Notice n = find(id);
        apply(n, body);
        return toItem(notices.saveAndFlush(n));
    }

    @Transactional
    public void delete(long id) {
        notices.delete(find(id));
    }

    private Notice find(long id) {
        return notices.findById(id).orElseThrow(() -> ApiException.notFound("공지를 찾을 수 없습니다."));
    }

    private static void apply(Notice n, NoticeRequest body) {
        n.setTitle(body.title().trim());
        n.setText(body.text().trim());
        n.setPriority(body.priority());
    }

    private static NoticeItem toItem(Notice n) {
        return new NoticeItem(n.getId(), n.getTitle(), n.getText(), n.getPriority(), FMT.format(n.getCreatedAt()),
                n.getUpdatedAt() == null ? null : FMT.format(n.getUpdatedAt()));
    }
}
