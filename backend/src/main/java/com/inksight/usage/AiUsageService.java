package com.inksight.usage;

import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.admin.CurrentUser;
import com.inksight.common.ApiException;
import com.inksight.exam.ExamDtos.PageResult;
import com.inksight.exam.ExamFile;
import com.inksight.exam.ExamFileRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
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
    private final ExamFileRepository exams;
    private final UsageStream stream;
    /** 계정마다 하루에 쓸 수 있는 횟수(부호화, 보고서 각각). 0이면 제한하지 않는다 */
    private final int dailyLimit;
    /** 지금 돌고 있어 아직 기록에 없는 요청 수. 열쇠는 "기능:이용자 번호". 서버가 하나일 때만 맞다 */
    private final Map<String, Integer> running = new HashMap<>();

    public AiUsageService(AiUsageRepository usages, AiBudgetRepository budgets, AdminUserRepository users,
                          CurrentUser currentUser, ExamFileRepository exams, UsageStream stream,
                          @Value("${inksight.ai.daily-limit:0}") int dailyLimit) {
        this.usages = usages;
        this.budgets = budgets;
        this.users = users;
        this.currentUser = currentUser;
        this.exams = exams;
        this.stream = stream;
        this.dailyLimit = dailyLimit;
    }

    /** 화면에 보일 하루 한도와 오늘 남은 횟수. limit이 0이면 제한이 없다 */
    public record DailyLimit(int limit, long codingLeft, long reportLeft) {}

    public synchronized DailyLimit dailyLimit() {
        Long me = currentUser.id();
        return new DailyLimit(dailyLimit, left(AiUsage.CODING, me), left(AiUsage.REPORT, me));
    }

    /**
     * 오늘 쓸 수 있는 횟수가 남았으면 한 번을 잡아 둔다. 다 썼으면 429. 끝나면 {@link #record}로 남긴 뒤 {@link #release}를 부른다.
     *
     * @return release에 넘길 이용자 번호. 뒤에서 도는 작업에는 로그인 정보가 없을 수 있어 미리 돌려준다
     */
    public synchronized Long reserve(String feature) {
        Long me = currentUser.id();
        if (dailyLimit > 0 && me != null && left(feature, me) <= 0) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "파일럿 운영 중이라 "
                    + (AiUsage.CODING.equals(feature) ? "AI 부호화 분석은" : "AI 보고서 초안은")
                    + " 하루 " + dailyLimit + "번까지 할 수 있습니다. 내일 다시 하거나, AI 없이 "
                    + (AiUsage.CODING.equals(feature) ? "부호를 직접 입력해 주세요." : "보고서를 직접 작성해 주세요."));
        }
        running.merge(feature + ":" + me, 1, Integer::sum);
        return me;
    }

    public synchronized void release(String feature, Long userId) {
        running.computeIfPresent(feature + ":" + userId, (k, n) -> n > 1 ? n - 1 : null);
    }

    private long left(String feature, Long userId) {
        return Math.max(0, dailyLimit - usages.countUsed(userId, feature, LocalDate.now().atStartOfDay())
                - running.getOrDefault(feature + ":" + userId, 0));
    }

    /**
     * 합계 한 줄. label은 기능, 이용자 이메일, 모델 이름 중 하나
     *
     * @param unpriced 단가를 몰라 금액에서 빠진 요청 수
     */
    public record Total(String label, long requests, long unpriced, long inputTokens, long cachedTokens, long outputTokens,
                        BigDecimal costUsd) {}

    /** 하루의 기능별 합계 */
    public record Day(LocalDate date, List<Total> byFeature) {}

    /**
     * @param availableUsd 관리자가 입력한 때에 쓸 수 있던 금액. 없으면 null
     * @param usedUsd      그 뒤에 쓴 추정 금액
     * @param remainingUsd availableUsd - usedUsd
     * @param exams        AI를 쓴 검사 수
     */
    public record Summary(BigDecimal availableUsd, BigDecimal usedUsd, BigDecimal remainingUsd,
                          LocalDateTime budgetChangedAt, String budgetChangedBy,
                          long exams, long succeeded, long partial, long failed, long responses,
                          long failedResponses, Total total, List<Day> byDay, List<Total> byFeature, List<Total> byUser, List<Total> byModel) {}

    public record Item(Long id, LocalDateTime createdAt, String feature, Long examId, String user, String status,
                       int totalCount, int failedCount, String errorCode, String aiModel, String promptVersion,
                       long inputTokens, long cachedTokens, long outputTokens, BigDecimal costUsd, long elapsedMs) {}

    /** 반응을 나누지 않는 요청의 실패 이유. code는 각 기능이 쓰는 오류 코드 */
    public static String failure(String code) {
        return "QUOTA_EXCEEDED".equals(code) || "AI_QUOTA_EXHAUSTED".equals(code) ? "QUOTA" : "AI_FAILED";
    }

    /** AI 요청 하나를 남긴다. 남기지 못해도 하던 일은 계속한다. AI를 부르기 전에 끝난 분석은 남기지 않는다. */
    public void record(String feature, long examId, UsageMeter meter, String errorCode) {
        if (!meter.started()) {
            return;
        }
        try {
            AiUsage row = meter.toRow(feature, examId, errorCode);
            // 뒤 작업 스레드에는 로그인 정보가 없다. 검사는 담당자만 다루므로 담당자를 쓴 사람으로 본다
            Long me = currentUser.id();
            row.setUserId(me != null ? me : exams.findById(examId).map(ExamFile::getUserId).orElse(null));
            usages.save(row);
            stream.changed();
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
        BigDecimal used = budget == null ? BigDecimal.ZERO : usages.costSince(budget.getCreatedAt());
        return new Summary(budget == null ? null : budget.getAvailableUsd(), used,
                budget == null ? null : budget.getAvailableUsd().subtract(used),
                budget == null ? null : budget.getCreatedAt(),
                budget == null || budget.getUserId() == null ? null : label(emails, budget.getUserId()),
                usages.exams(),
                requests(sums, AiUsage.SUCCEEDED), requests(sums, AiUsage.PARTIAL), requests(sums, AiUsage.FAILED),
                sums.stream().mapToLong(AiUsageRepository.Sum::getResponses).sum(),
                sums.stream().mapToLong(AiUsageRepository.Sum::getFailedResponses).sum(),
                total, days(sums), group(sums, AiUsageRepository.Sum::getFeature), group(sums, s -> label(emails, s.getUserId())),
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

    /** 대기 시간을 짐작할 때 쓰는 최근 부호화 기록 */
    public List<AiUsage> recentCodings() {
        return usages.codings(Limit.of(5));
    }

    public Summary changeBudget(BigDecimal availableUsd) {
        budgets.save(new AiBudget(availableUsd, currentUser.id()));
        stream.changed(); // 다른 관리자 화면에도 바로 보이게 한다
        return summary();
    }

    private static long requests(List<AiUsageRepository.Sum> sums, String status) {
        return sums.stream().filter(s -> status.equals(s.getStatus())).mapToLong(AiUsageRepository.Sum::getRequests).sum();
    }

    private static List<Day> days(List<AiUsageRepository.Sum> sums) {
        return sums.stream().collect(Collectors.groupingBy(AiUsageRepository.Sum::getDay, TreeMap::new, Collectors.toList()))
                .entrySet().stream().map(e -> new Day(e.getKey(), group(e.getValue(), AiUsageRepository.Sum::getFeature))).toList();
    }

    private static List<Total> group(List<AiUsageRepository.Sum> sums, Function<AiUsageRepository.Sum, String> key) {
        return sums.stream().collect(Collectors.groupingBy(key)).entrySet().stream()
                .map(e -> total(e.getKey(), e.getValue()))
                .sorted(Comparator.comparing(Total::costUsd).reversed().thenComparing(Total::label)).toList();
    }

    private static Total total(String label, Collection<AiUsageRepository.Sum> sums) {
        return new Total(label, sums.stream().mapToLong(AiUsageRepository.Sum::getRequests).sum(),
                sums.stream().mapToLong(AiUsageRepository.Sum::getUnpriced).sum(),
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
