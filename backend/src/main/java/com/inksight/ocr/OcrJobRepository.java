package com.inksight.ocr;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface OcrJobRepository extends JpaRepository<OcrJob, Long> {

    List<OcrJob> findByExam_IdAndStatusNot(Long examId, OcrStatus status);

    @Query("select j.imagePath from OcrJob j where j.exam.id = :examId")
    List<String> findImagePaths(@Param("examId") Long examId);

    @Modifying(flushAutomatically = true)
    @Query("delete from OcrJob j where j.exam.id = :examId")
    void deleteByExam(@Param("examId") Long examId);

    /** 읽는 중(PENDING·RUNNING)인데 before보다 전에 시작된 작업을 실패로 바꾼다. 바꾼 수를 돌려준다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update OcrJob j set j.status = :to, j.error = :message, j.updatedAt = :now "
            + "where j.status in :from and coalesce(j.updatedAt, j.createdAt) < :before")
    int failStuck(@Param("from") Collection<OcrStatus> from, @Param("to") OcrStatus to,
                  @Param("message") String message, @Param("now") LocalDateTime now, @Param("before") LocalDateTime before);

    /**
     * 읽기를 시작할 때(PENDING→RUNNING)도 쓴다.
     * 읽기가 끝난(DONE) 작업을 CONFIRMED로 바꾼다. 상태 확인과 바꾸기를 한 번의 UPDATE로 해서, 같은 사진을 동시에 확정해도
     * 하나만 통과한다(나머지는 0을 돌려받는다). 바뀐 행 수를 돌려준다.
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update OcrJob j set j.status = :to, j.updatedAt = :now where j.id = :id and j.status = :from")
    int claim(@Param("id") Long id, @Param("from") OcrStatus from, @Param("to") OcrStatus to, @Param("now") LocalDateTime now);

    long countByStatus(OcrStatus status);

    long countByExam_IdAndStatusInAndCreatedAtAfter(Long examId, Collection<OcrStatus> statuses, LocalDateTime since);
}
