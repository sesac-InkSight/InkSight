package com.inksight.usage;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AiUsageRepository extends JpaRepository<AiUsage, Long> {
    /** 날짜·기능·이용자·모델·결과로 묶은 합계. 전체 합계와 날짜별·기능별·이용자별·모델별 표를 모두 이것으로 만든다 */
    interface Sum {
        LocalDate getDay();

        String getFeature();

        Long getUserId();

        String getAiModel();

        String getStatus();

        long getRequests();

        long getResponses();

        long getFailedResponses();

        long getInputTokens();

        long getCachedTokens();

        long getOutputTokens();

        /** 단가를 모르는 요청만 있으면 null */
        BigDecimal getCostUsd();

        /** 토큰은 썼는데 단가를 몰라 금액에서 빠진 요청 수 */
        long getUnpriced();
    }

    @Query("""
            select cast(u.createdAt as LocalDate) as day, u.feature as feature, u.userId as userId, u.aiModel as aiModel, u.status as status, count(u) as requests,
              sum(u.totalCount) as responses, sum(u.failedCount) as failedResponses,
              sum(u.inputTokens) as inputTokens, sum(u.cachedTokens) as cachedTokens,
              sum(u.outputTokens) as outputTokens, sum(u.costUsd) as costUsd,
              sum(case when u.costUsd is null and u.inputTokens > 0 then 1 else 0 end) as unpriced
            from AiUsage u group by cast(u.createdAt as LocalDate), u.feature, u.userId, u.aiModel, u.status""")
    List<Sum> sums();

    /** AI를 쓴 검사 수 */
    @Query("select count(distinct u.examId) from AiUsage u")
    long exams();

    /** 지금까지 실제로 쓴 금액. 없으면 0. 시연용 더미데이터는 쓴 돈이 아니므로 뺀다 */
    @Query("""
            select coalesce(sum(u.costUsd), 0) from AiUsage u
            where u.aiModel is null or u.aiModel not like '%(시연용)'""")
    BigDecimal spent();

    /** from 뒤에 이 이용자가 AI를 쓴 횟수. AI가 답하지 못해 토큰을 쓰지 않은 요청은 세지 않는다 */
    @Query("""
            select count(u) from AiUsage u
            where u.userId = :userId and u.feature = :feature and u.createdAt >= :from and u.inputTokens > 0""")
    long countUsed(@Param("userId") Long userId, @Param("feature") String feature, @Param("from") LocalDateTime from);

    /** 실제 AI로 모든 반응을 부호화한 기록, 최근 것부터. 가짜 AI(금액 없음)와 시연용 더미데이터는 뺀다 */
    @Query("""
            select u from AiUsage u where u.feature = 'CODING' and u.status = 'SUCCEEDED' and u.costUsd is not null
              and u.aiModel not like '%(시연용)' order by u.id desc""")
    List<AiUsage> codings(Limit limit);

    @Query("select u from AiUsage u where :status is null or u.status = :status order by u.id desc")
    Page<AiUsage> search(@Param("status") String status, Pageable pageable);
}
