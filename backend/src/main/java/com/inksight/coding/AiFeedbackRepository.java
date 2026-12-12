package com.inksight.coding;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AiFeedbackRepository extends JpaRepository<AiFeedback, Long> {
    List<AiFeedback> findByCreatedAtBetweenOrderByCreatedAtAscIdAsc(LocalDateTime from, LocalDateTime to);
}
