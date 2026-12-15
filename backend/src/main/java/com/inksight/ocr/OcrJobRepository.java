package com.inksight.ocr;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OcrJobRepository extends JpaRepository<OcrJob, Long> {

    List<OcrJob> findByExam_IdAndStatusNot(Long examId, OcrStatus status);

    long countByExam_IdAndStatusInAndCreatedAtAfter(Long examId, Collection<OcrStatus> statuses, LocalDateTime since);
}
