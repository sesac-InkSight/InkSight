package com.inksight.usage;

import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.admin.CurrentUser;
import com.inksight.exam.ExamDtos.PageResult;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/** AI 사용량 기록과 관리자 [AI 사용량] 화면의 집계. 금액은 토큰 수에 단가를 곱한 추정값이다. */
@Service
public class AiUsageService {
    private static final Logger log = LoggerFactory.getLogger(AiUsageService.class);
    private static final int MAX_PAGE_SIZE = 100;

    private final AiUsageRepository usages;
    private final AiBudgetRepository budgets;
    private final AdminUserRepository users;
    private final CurrentUser currentUser;

    public AiUsageService(AiUsageRepository usages, AiBudgetRepository budgets, AdminUserRepository users,
                          CurrentUser currentUser) {
        this.usages = usages;
        this.budgets = budgets;
        this.users = users;
        this.currentUser = currentUser;
    }

    /** 합계 한 줄. label은 이용자 이메일이나 모델 이름 */
    public record Total(String label, long requests, long inputTokens, long cachedTokens, long outputTokens,
                        BigDecimal costUsd) {}

    /**
     * @param budgetUsd    전체 예산. 아직 정하지 않았으면 null
     * @param recordedUsd  기록된 요청의 추정 금액
     * @param remainingUsd 예산 - 기록 전에 쓴 금액 - 기록된 금액. 예산이 없으면 null
     * @param unpriced     단가를 몰라 금액에서 빠진 요청 수
     */
    public record Summary(BigDecimal budgetUsd, BigDecimal spentBeforeUsd, BigDecimal recordedUsd,
                          BigDecimal remainingUsd, LocalDateTime budgetChangedAt, String budgetChangedBy,
                          long unpriced, long succeeded, long partial, long failed, long responses,
                          long failedResponses, Total total, List<Total> byUser, List<Total> byModel) {}

    public record Item(Long id, LocalDateTime createdAt, String feature, Long examId, String user, String status,
                       int totalCount, int failedCount, String errorCode, String aiModel, String promptVersion,
                       long inputTokens, long cachedTokens, long outputTokens, BigDecimal costUsd, long elapsedMs) {}

    /** 분석 하나를 남긴다. 남기지 못해도 분석은 계속한다. AI를 부르기 전에 끝난 분석은 남기지 않는다. */
    public void record(String feature, long examId, UsageMeter meter, String errorCode) {
        if (!meter.started()) {
            return;
        }
        try {
            AiUsage row = meter.toRow(feature, examId, errorCode);
            row.setUserId(currentUser.id());
            usages.save(row);
        } catch (RuntimeException e) {
            log.warn("AI 사용량을 남기지 못했습니다 (검사 {}): {}", examId, e.getMessage());
        }
    }

    public Summary summary() {
        List<AiUsageRepository.Sum> sums = usages.sums();
        AiBudget budget = budgets.findFirstByOrderByIdDesc().orElse(null);
        Map<Long, String> emails = emails(sums.stream().map(AiUsageRepository.Sum::getUserId).toList(),
                budget == null ? null : budget.getUserId());
        Total total = total("전체", sums);
        BigDecimal before = budget == null ? BigDecimal.ZERO : budget.getSpentBeforeUsd();
        return new Summary(budget == null ? null : budget.getBudgetUsd(), before, total.costUsd(),
                budget == null ? null : budget.getBudgetUsd().subtract(before).subtract(total.costUsd()),
                budget == null ? null : budget.getCreatedAt(),
                budget == null ? null : label(emails, budget.getUserId()),
                sums.stream().mapToLong(AiUsageRepository.Sum::getUnpriced).sum(),
                requests(sums, AiUsage.SUCCEEDED), requests(sums, AiUsage.PARTIAL), requests(sums, AiUsage.FAILED),
                sums.stream().mapToLong(AiUsageRepository.Sum::getResponses).sum(),
                sums.stream().mapToLong(AiUsageRepository.Sum::getFailedResponses).sum(),
                total, group(sums, s -> label(emails, s.getUserId())),
                group(sums, s -> s.getAiModel() == null ? "알 수 없음" : s.getAiModel()));
    }

    public PageResult<Item> requests(String status, int page, int size) {
        Page<AiUsage> found = usages.search(status == null || status.isBlank() ? null : status,
                PageRequest.of(Math.max(0, page), Math.clamp(size, 1, MAX_PAGE_SIZE)));
        Map<Long, String> emails = emails(found.stream().map(AiUsage::getUserId).toList(), null);
        return new PageResult<>(found.stream().map(u -> new Item(u.getId(), u.getCreatedAt(), u.getFeature(),
                u.getExamId(), label(emails, u.getUserId()), u.getStatus(), u.getTotalCount(), u.getFailedCount(),
                u.getErrorCode(), u.getAiModel(), u.getPromptVersion(), u.getInputTokens(), u.getCachedTokens(),
                u.getOutputTokens(), u.getCostUsd(), u.getElapsedMs())).toList(),
                found.getNumber(), found.getSize(), found.getTotalElements(), found.getTotalPages());
    }

    public Summary changeBudget(BigDecimal budgetUsd, BigDecimal spentBeforeUsd) {
        budgets.save(new AiBudget(budgetUsd, spentBeforeUsd, currentUser.id()));
        return summary();
    }

    private static long requests(List<AiUsageRepository.Sum> sums, String status) {
        return sums.stream().filter(s -> status.equals(s.getStatus())).mapToLong(AiUsageRepository.Sum::getRequests).sum();
    }

    private static List<Total> group(List<AiUsageRepository.Sum> sums, Function<AiUsageRepository.Sum, String> key) {
        return sums.stream().collect(Collectors.groupingBy(key)).entrySet().stream()
                .map(e -> total(e.getKey(), e.getValue()))
                .sorted(Comparator.comparing(Total::costUsd).reversed().thenComparing(Total::label)).toList();
    }

    private static Total total(String label, Collection<AiUsageRepository.Sum> sums) {
        return new Total(label, sums.stream().mapToLong(AiUsageRepository.Sum::getRequests).sum(),
                sums.stream().mapToLong(AiUsageRepository.Sum::getInputTokens).sum(),
                sums.stream().mapToLong(AiUsageRepository.Sum::getCachedTokens).sum(),
                sums.stream().mapToLong(AiUsageRepository.Sum::getOutputTokens).sum(),
                sums.stream().map(AiUsageRepository.Sum::getCostUsd).filter(Objects::nonNull)
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private Map<Long, String> emails(List<Long> ids, Long extra) {
        List<Long> wanted = java.util.stream.Stream.concat(ids.stream(), java.util.stream.Stream.of(extra == null ? -1L : extra))
                .filter(Objects::nonNull).distinct().toList();
        return users.findAllById(wanted).stream().collect(Collectors.toMap(AdminUser::getId, AdminUser::getEmail));
    }

    private static String label(Map<Long, String> emails, Long userId) {
        return userId == null ? "알 수 없음" : emails.getOrDefault(userId, "탈퇴한 계정");
    }
}
