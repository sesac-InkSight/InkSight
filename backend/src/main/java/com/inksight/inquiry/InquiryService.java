package com.inksight.inquiry;

import com.inksight.admin.CurrentUser;
import com.inksight.common.ApiException;
import com.inksight.exam.ExamDtos.PageResult;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 문의: 임상심리사는 로그인 없이 쓰고, 관리자만 보고 해결 상태를 바꾼다
 */
@Service
public class InquiryService {
    public static final List<String> CATEGORIES = List.of("버그", "건의", "추가기능", "기타");
    public static final List<String> TARGET_FUNCS = List.of("검사 기록", "내담자 리스트", "부호 검토", "구조적 요약",
            "보고서 작성", "Word 내려받기", "공지·문의", "기타");
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    /** 로그인 없이 쓰는 API라 한 IP가 한 시간에 보낼 수 있는 문의 수를 막아 둔다 */
    static final int MAX_PER_HOUR = 10;
    private static final Duration WINDOW = Duration.ofHours(1);
    /** shortcut: 기록할 IP 수 상한을 넘으면 지난 기록만 지운다. 한 시간에 1만 곳이 넘는 IP가 오면 그 사이엔 더 늘 수 있다 */
    private static final int MAX_TRACKED_IPS = 10_000;
    private final Map<String, Deque<Instant>> recent = new HashMap<>();
    private final InquiryRepository inquiries;
    private final CurrentUser currentUser;

    public InquiryService(InquiryRepository inquiries, CurrentUser currentUser) {
        this.inquiries = inquiries;
        this.currentUser = currentUser;
    }

    private static InquiryItem toItem(Inquiry i) {
        return new InquiryItem(i.getId(), i.getText(), i.getCategory(), i.getTargetFunc(),
                i.getWriter() == null ? Inquiry.ANONYMOUS : i.getWriter(),
                FMT.format(i.getCreatedAt()), i.getState(), i.getState().label());
    }

    public Options options() {
        return new Options(CATEGORIES, TARGET_FUNCS);
    }

    /** 같은 IP에서 한 시간에 MAX_PER_HOUR건을 넘으면 429. 서버를 다시 켜면 기록이 비워진다 */
    public synchronized void checkRate(String ip) {
        Instant now = Instant.now();
        Instant cutoff = now.minus(WINDOW);
        if (recent.size() >= MAX_TRACKED_IPS) {
            recent.values().removeIf(d -> d.peekLast().isBefore(cutoff));
        }
        Deque<Instant> d = recent.computeIfAbsent(ip == null ? "unknown" : ip, k -> new ArrayDeque<>());
        while (!d.isEmpty() && d.peekFirst().isBefore(cutoff)) {
            d.pollFirst();
        }
        if (d.size() >= MAX_PER_HOUR) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "문의를 너무 많이 보냈습니다. 잠시 뒤에 다시 시도해 주세요.");
        }
        d.addLast(now);
    }

    @Transactional
    public InquiryItem create(InquiryRequest body) {
        String category = body.category() == null || body.category().isBlank() ? "기타" : body.category();
        if (!CATEGORIES.contains(category)) {
            throw ApiException.badRequest("문의 종류를 목록에서 골라 주세요.");
        }
        String target = body.targetFunc() == null || body.targetFunc().isBlank() ? null : body.targetFunc();
        if (target != null && !TARGET_FUNCS.contains(target)) {
            throw ApiException.badRequest("관련 기능을 목록에서 골라 주세요.");
        }
        String writer = body.writer() == null || body.writer().isBlank() ? null : body.writer().trim();
        Inquiry i = new Inquiry();
        i.setText(body.text().trim());
        i.setCategory(category);
        i.setTargetFunc(target);
        i.setWriter(writer);
        i.setUserId(currentUser.id());
        return toItem(inquiries.save(i));
    }

    public PageResult<InquiryItem> list(InquiryState state, String category, int page, int size) {
        Page<Inquiry> p = inquiries.search(state, category == null || category.isBlank() ? null : category,
                PageRequest.of(Math.max(0, page), Math.clamp(size, 1, 50)));
        return new PageResult<>(p.getContent().stream().map(InquiryService::toItem).toList(), p.getNumber(),
                p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    /**
     * 상태별 개수(관리자 화면 위쪽 숫자)
     */
    public Map<String, Long> counts() {
        Map<String, Long> m = new LinkedHashMap<>();
        for (InquiryState s : InquiryState.values()) {
            m.put(s.name(), inquiries.countByState(s));
        }
        return m;
    }

    @Transactional
    public InquiryItem changeState(long id, InquiryState state) {
        Inquiry i = inquiries.findById(id).orElseThrow(() -> ApiException.notFound("문의를 찾을 수 없습니다."));
        i.setState(state);
        return toItem(inquiries.save(i));
    }

    public record InquiryRequest(
            @NotBlank @Size(max = 4000) String text,
            String category,
            String targetFunc,
            @Size(max = 100) String writer) {
    }

    public record StateRequest(@NotNull Long id, @NotNull InquiryState state) {
    }

    public record InquiryItem(Long id, String text, String category, String targetFunc, String writer,
                              String createdAt, InquiryState state, String stateLabel) {
    }

    public record Options(List<String> categories, List<String> targetFuncs) {
    }
}
