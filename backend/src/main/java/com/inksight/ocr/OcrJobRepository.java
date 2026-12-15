package com.inksight.ocr;

import java.time.LocalDateTime;
import java.util.Collection;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OcrJobRepository extends JpaRepository<OcrJob, Long> {

    long countByExam_IdAndStatusInAndCreatedAtAfter(Long examId, Collection<OcrStatus> statuses, LocalDateTime since);
}
