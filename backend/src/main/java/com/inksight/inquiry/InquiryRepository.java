package com.inksight.inquiry;

import java.time.LocalDateTime;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface InquiryRepository extends JpaRepository<Inquiry, Long> {

    @Query("""
            select i from Inquiry i
            where (:state is null or i.state = :state)
              and (:category is null or i.category = :category)
            order by i.createdAt desc
            """)
    Page<Inquiry> search(@Param("state") InquiryState state, @Param("category") String category, Pageable pageable);

    long countByState(InquiryState state);

    void deleteByCreatedAtBefore(LocalDateTime cutoff);
}
