package com.inksight.notice;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NoticeRepository extends JpaRepository<Notice, Long> {
    /** 중요한 것(1)부터, 같은 중요도는 최근 것부터 */
    Page<Notice> findAllByOrderByPriorityAscCreatedAtDesc(Pageable pageable);
}
