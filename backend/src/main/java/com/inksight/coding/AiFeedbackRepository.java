package com.inksight.coding;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AiFeedbackRepository extends JpaRepository<AiFeedback, Long> {
    /**
     * 기간 안에서 반응마다 마지막 줄(번호가 가장 큰 줄)만. 반응은 coding_id로, 없으면 (검사, 반응 번호)로 가른다.
     * 통계는 줄이 많아질수록 느려지므로 걸러내는 일을 DB가 한다.
     */
    String LATEST = """
            f.createdAt >= :start and f.createdAt < :end and (
              f.id in (select max(g.id) from AiFeedback g
                       where g.codingId is not null and g.createdAt >= :start and g.createdAt < :end
                       group by g.codingId)
              or f.id in (select max(g.id) from AiFeedback g
                          where g.codingId is null and g.createdAt >= :start and g.createdAt < :end
                          group by g.examId, g.responseNo))
            order by f.createdAt, f.id""";

    /** 내려받기용: 가린 원문까지 모두 */
    @Query("select f from AiFeedback f where " + LATEST)
    List<AiFeedback> latest(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** 통계용: 암호화된 원문 칸은 읽지도 풀지도 않는다 */
    @Query("select new com.inksight.coding.AiFeedback(f.id, f.examId, f.codingId, f.userId, f.cardNo, f.responseNo,"
            + " f.code, f.aiCode, f.ruleIssues, f.aiModel, f.promptVersion, f.confidence, f.modified, f.createdAt)"
            + " from AiFeedback f where " + LATEST)
    List<AiFeedback> latestSlim(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);
}
