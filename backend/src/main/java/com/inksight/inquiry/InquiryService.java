package com.inksight.inquiry;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDtos.PageResult;
import com.inksight.hospital.HospitalDirectory;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 문의: 임상심리사는 로그인 없이 쓰고, 관리자만 보고 해결 상태를 바꾼다 */
@Service
public class InquiryService {
    public static final List<String> CATEGORIES = List.of("버그", "건의", "추가기능", "기타");
    public static final List<String> TARGET_FUNCS = List.of("검사 기록", "내담자 리스트", "부호 검토", "구조적 요약",
            "보고서 작성", "Word 내려받기", "공지·문의", "기타");
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public record InquiryRequest(
            @NotBlank @Size(max = 4000) String text,
            String category,
            String targetFunc,
            @Size(max = 45) String writer) {}

    public record StateRequest(@NotNull InquiryState state) {}

    public record InquiryItem(Long id, String text, String category, String targetFunc, String writer,
                              String createdAt, InquiryState state, String stateLabel) {}

    public record Options(List<String> categories, List<String> targetFuncs) {}

    private final InquiryRepository inquiries;
    private final HospitalDirectory hospitals;

    public InquiryService(InquiryRepository inquiries, HospitalDirectory hospitals) {
        this.inquiries = inquiries;
        this.hospitals = hospitals;
    }

    public Options options() {
        return new Options(CATEGORIES, TARGET_FUNCS);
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
        String writer = body.writer() == null || body.writer().isBlank() ? Inquiry.ANONYMOUS : body.writer().trim();
        if (!Inquiry.ANONYMOUS.equals(writer) && !hospitals.contains(writer)) {
            throw ApiException.badRequest("소속 병원을 목록에서 골라 주세요. 없으면 비워 두면 익명으로 보냅니다.");
        }
        Inquiry i = new Inquiry();
        i.setText(body.text().trim());
        i.setCategory(category);
        i.setTargetFunc(target);
        i.setWriter(writer);
        return toItem(inquiries.save(i));
    }

    public PageResult<InquiryItem> list(InquiryState state, String category, int page, int size) {
        Page<Inquiry> p = inquiries.search(state, category == null || category.isBlank() ? null : category,
                PageRequest.of(Math.max(0, page), Math.min(Math.max(1, size), 50)));
        return new PageResult<>(p.getContent().stream().map(InquiryService::toItem).toList(), p.getNumber(),
                p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    /** 상태별 개수(관리자 화면 위쪽 숫자) */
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

    private static InquiryItem toItem(Inquiry i) {
        return new InquiryItem(i.getId(), i.getText(), i.getCategory(), i.getTargetFunc(), i.getWriter(),
                FMT.format(i.getCreatedAt()), i.getState(), i.getState().label());
    }
}
