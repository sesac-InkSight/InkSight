package com.inksight.exam;

import com.inksight.admin.CurrentUser;
import com.inksight.common.ApiException;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 휴지통: 지운 검사를 30일 동안 두고, 되살리거나 완전히 지운다. */
@Service
public class ExamTrashService {
    static final int KEEP_DAYS = 30;

    private final ExamFileRepository repository;
    private final ExamStorage storage;
    private final CurrentUser currentUser;

    public ExamTrashService(ExamFileRepository repository, ExamStorage storage, CurrentUser currentUser) {
        this.repository = repository;
        this.storage = storage;
        this.currentUser = currentUser;
    }

    public record Item(long id, String clientCode, String clientName, String examDate, String deletedAt, String purgeAt) {}

    @Transactional(readOnly = true)
    public List<Item> list() {
        return repository.findTrash(currentUser.id()).stream().map(f -> new Item(f.getId(), f.getClientCode(), f.getClientName(),
                f.getExamDate().toString(), f.getDeletedAt().withNano(0).toString(),
                f.getDeletedAt().plusDays(KEEP_DAYS).toLocalDate().toString())).toList();
    }

    @Transactional
    public void restore(long id) {
        ExamFile f = owned(id);
        if (repository.existsByUserIdAndClientCodeIgnoreCase(currentUser.id(), f.getClientCode())) {
            throw ApiException.conflict("같은 내담자 코드의 검사가 있어 되살릴 수 없습니다. 그 검사를 먼저 지워 주세요.");
        }
        repository.restoreDeleted(id);
    }

    @Transactional
    public void purge(long id) {
        remove(owned(id));
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 86_400_000)
    @Transactional
    public void purgeExpired() {
        repository.findDeletedBefore(LocalDateTime.now().minusDays(KEEP_DAYS)).forEach(this::remove);
    }

    private void remove(ExamFile f) {
        if (repository.purgeDeleted(f.getId()) == 1) { // 반응·보고서 행은 DB가 함께 지운다
            storage.deleteAfterCommit(f.getId(), f.getFileName());
        }
    }

    /** 휴지통에 있는 내 검사. 없으면 404, 남의 검사면 403 */
    private ExamFile owned(long id) {
        ExamFile f = repository.findDeleted(id).orElseThrow(() -> ApiException.notFound("휴지통에 없는 검사입니다."));
        Long me = currentUser.id();
        if (me == null || !me.equals(f.getUserId())) {
            throw ApiException.forbidden("해당 검사에 접근할 권한이 없습니다.");
        }
        return f;
    }
}
