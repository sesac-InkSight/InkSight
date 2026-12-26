package com.inksight.inquiry;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface InquiryImageRepository extends JpaRepository<InquiryImage, Long> {
    /** 이미지 내용은 빼고 [문의 번호, 이미지 번호]만 읽는다 */
    @Query("select i.inquiryId, i.id from InquiryImage i where i.inquiryId in ?1 order by i.id")
    List<Object[]> findIds(Collection<Long> inquiryIds);
}
