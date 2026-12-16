package com.inksight.exam;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExamRepository extends JpaRepository<Exam, Long> {
    Optional<Exam> findByIdAndUserId(long id, long userId);

    boolean existsByUserIdAndClientCode(long userId, String clientCode);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Exam e set e.recordVersion = e.recordVersion + 1
            where e.id = :id and e.userId = :userId and (:base is null or e.recordVersion = :base)
            """)
    int bumpRecordVersion(@Param("id") long id, @Param("userId") long userId, @Param("base") Long base);

    @Query("""
            select distinct e.clientCode from Exam e
            where e.userId = :userId and lower(e.clientCode) like lower(concat('%', :q, '%'))
            order by e.clientCode
            """)
    List<String> suggestCodes(@Param("userId") long userId, @Param("q") String q, Pageable pageable);

    @Query("""
            select e from Exam e
            where e.userId = :userId
              and (:q is null or lower(e.clientCode) like lower(concat('%', :q, '%')))
              and (:state is null or e.state = :state)
            """)
    Page<Exam> search(@Param("userId") long userId, @Param("q") String q, @Param("state") ExamState state,
                      Pageable pageable);
}
