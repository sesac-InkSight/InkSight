package com.inksight.exam;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExamCodingRepository extends JpaRepository<ExamCoding, Long> {

    List<ExamCoding> findByExamIdOrderByCardNoAscResponseNoAsc(Long examId);

    long countByExamId(Long examId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ExamCoding c where c.exam.id = :examId")
    void deleteByExamId(@Param("examId") Long examId);
}
