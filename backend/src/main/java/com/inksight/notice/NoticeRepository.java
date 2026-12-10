package com.inksight.notice;

import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NoticeRepository extends JpaRepository<Notice, Long> {
    /** 중요한 것(1)부터, 같은 중요도는 최근 것부터 */
    Page<Notice> findAllByOrderByPriorityAscCreatedAtDesc(Pageable pageable);

    /** 가장 최근에 쓴 공지 1개(처음 화면 위쪽 띠) */
    Optional<Notice> findFirstByOrderByCreatedAtDescIdDesc();
}
