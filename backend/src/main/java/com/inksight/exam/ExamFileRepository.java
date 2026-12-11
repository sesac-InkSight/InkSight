package com.inksight.exam;

import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExamFileRepository extends JpaRepository<ExamFile, Long> {

    @Query("""
            select distinct f.clientCode from ExamFile f
            where lower(f.clientCode) like lower(concat('%', :q, '%'))
            order by f.clientCode
            """)
    List<String> suggestCodes(@Param("q") String q, Pageable pageable);

    @Query("""
            select distinct f.clientName from ExamFile f
            where f.clientName is not null and lower(f.clientName) like lower(concat('%', :q, '%'))
            order by f.clientName
            """)
    List<String> suggestNames(@Param("q") String q, Pageable pageable);

    boolean existsByClientCode(String clientCode);

    @Query("""
            select f from ExamFile f
            where (:q is null or lower(f.clientCode) like lower(concat('%', :q, '%'))
                   or lower(coalesce(f.clientName, '')) like lower(concat('%', :q, '%')))
              and (:state is null or f.state = :state)
            """)
    Page<ExamFile> search(@Param("q") String q, @Param("state") ExamState state, Pageable pageable);
}
