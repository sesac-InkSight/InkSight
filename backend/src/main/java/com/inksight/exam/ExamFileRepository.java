package com.inksight.exam;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ExamFileRepository extends JpaRepository<ExamFile, Long> {

    boolean existsByUserId(Long userId);

    @Query("""
            select distinct f.clientCode from ExamFile f
            where f.userId = :userId and lower(f.clientCode) like lower(concat('%', :q, '%'))
            order by f.clientCode
            """)
    List<String> suggestCodes(@Param("userId") Long userId, @Param("q") String q, Pageable pageable);

    @Query("""
            select distinct f.clientName from ExamFile f
            where f.userId = :userId and f.clientName is not null and lower(f.clientName) like lower(concat('%', :q, '%'))
            order by f.clientName
            """)
    List<String> suggestNames(@Param("userId") Long userId, @Param("q") String q, Pageable pageable);

    /** 기록 번호를 1 올린다(무조건). 바뀐 행 수를 돌려준다 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ExamFile f set f.recordVersion = f.recordVersion + 1 where f.id = :id")
    int bumpRecordVersion(@Param("id") long id);

    /** 기록 번호가 base와 같을 때만 1 올린다. 0이면 그사이 다른 곳에서 기록이 바뀐 것이다 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ExamFile f set f.recordVersion = f.recordVersion + 1 where f.id = :id and f.recordVersion = :base")
    int bumpRecordVersionIf(@Param("id") long id, @Param("base") long base);

    /** 검사 행을 잠그고 읽는다. 같은 검사의 저장·이름 변경·삭제가 한 번에 하나씩 파일을 만지게 한다 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from ExamFile f where f.id = :id")
    Optional<ExamFile> findForUpdate(@Param("id") long id);

    boolean existsByClientCode(String clientCode);

    boolean existsByUserIdAndClientCodeIgnoreCase(Long userId, String clientCode);

    @Query("""
            select f from ExamFile f
            where f.userId = :userId
              and (:q is null or lower(f.clientCode) like lower(concat('%', :q, '%'))
                   or lower(coalesce(f.clientName, '')) like lower(concat('%', :q, '%')))
              and (:state is null or f.state = :state)
            """)
    Page<ExamFile> search(@Param("userId") Long userId, @Param("q") String q, @Param("state") ExamState state, Pageable pageable);

    ExamFile findByIdAndUserId(Long id, Long userId);

    List<ExamFile> findByUserId(Long id);
}
