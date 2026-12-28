package com.inksight.usage;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AiBudgetRepository extends JpaRepository<AiBudget, Long> {
    Optional<AiBudget> findFirstByOrderByIdDesc();
}
