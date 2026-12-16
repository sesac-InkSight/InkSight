package com.inksight.ocr;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OcrJobRepository extends JpaRepository<OcrJob, Long> {

    List<OcrJob> findByExam_IdAndStatusNot(Long examId, OcrStatus status);

    /** 읽는 중(PENDING·RUNNING)인데 before보다 전에 시작된 작업을 실패로 바꾼다. 바꾼 수를 돌려준다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update OcrJob j set j.status = :to, j.error = :message, j.updatedAt = :now "
            + "where j.status in :from and coalesce(j.updatedAt, j.createdAt) < :before")
    int failStuck(@Param("from") Collection<OcrStatus> from, @Param("to") OcrStatus to,
                  @Param("message") String message, @Param("now") LocalDateTime now, @Param("before") LocalDateTime before);

    long countByExam_IdAndStatusInAndCreatedAtAfter(Long examId, Collection<OcrStatus> statuses, LocalDateTime since);
}
