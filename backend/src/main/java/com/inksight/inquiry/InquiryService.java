package com.inksight.inquiry;

import com.inksight.admin.CurrentUser;
import com.inksight.common.ApiException;
import com.inksight.common.CryptoConverter;
import com.inksight.exam.ExamDtos.PageResult;
import com.inksight.ocr.OcrService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 문의: 임상심리사는 로그인 없이 쓰고, 관리자만 보고 해결 상태를 바꾸거나 지운다
 */
@Service
public class InquiryService {
    public static final List<String> CATEGORIES = List.of("버그", "건의", "추가기능", "기타");
    public static final List<String> TARGET_FUNCS = List.of("검사 기록", "내담자 리스트", "부호 검토", "구조적 요약",
            "보고서 작성", "Word 내려받기", "공지·문의", "기타");
    static final int MAX_IMAGES = 3;
    private static final long MAX_IMAGE_BYTES = 10L * 1024 * 1024; // 합친 크기
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private final InquiryRepository inquiries;
    private final CurrentUser currentUser;

    private final InquiryImageRepository images;
    private final CryptoConverter crypto;
    private final int retentionDays;

    public InquiryService(InquiryRepository inquiries, InquiryImageRepository images, CryptoConverter crypto,
                          CurrentUser currentUser,
                          @Value("${inksight.inquiry-retention-days:365}") int retentionDays) {
        this.retentionDays = retentionDays;
        this.images = images;
        this.crypto = crypto;
        this.inquiries = inquiries;
        this.currentUser = currentUser;
    }

    private static InquiryItem toItem(Inquiry i, List<Long> imageIds) {
        return new InquiryItem(i.getId(), i.getText(), i.getCategory(), i.getTargetFunc(),
                i.getWriter() == null ? Inquiry.ANONYMOUS : i.getWriter(),
                FMT.format(i.getCreatedAt()), i.getState(), i.getState().label(), imageIds);
    }

    public Options options() {
        return new Options(CATEGORIES, TARGET_FUNCS);
    }

    @Transactional
    public InquiryItem create(InquiryRequest body, List<MultipartFile> files) {
        if (files.size() > MAX_IMAGES) {
            throw ApiException.badRequest("이미지는 " + MAX_IMAGES + "장까지 첨부할 수 있습니다.");
        }
        if (files.stream().mapToLong(MultipartFile::getSize).sum() > MAX_IMAGE_BYTES) {
            throw ApiException.badRequest("이미지는 합쳐서 10MB까지 첨부할 수 있습니다.");
        }
        // 다시 JPEG로 저장해 크기를 줄이고 위치 정보 같은 부가 정보를 없앤다. 하나라도 읽지 못하면 아무것도 저장하지 않는다
        List<byte[]> jpegs = files.stream().map(OcrService::toJpeg).toList();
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
        Inquiry saved = inquiries.save(i);
        List<Long> ids = jpegs.stream()
                .map(jpeg -> images.save(new InquiryImage(saved.getId(), crypto.encryptBytes(jpeg))).getId())
                .toList();
        return toItem(saved, ids);
    }

    public byte[] image(long imageId) {
        InquiryImage image = images.findById(imageId)
                .orElseThrow(() -> ApiException.notFound("이미지를 찾을 수 없습니다."));
        return crypto.decryptBytes(image.getData());
    }

    private Map<Long, List<Long>> imageIds(List<Long> inquiryIds) {
        return images.findIds(inquiryIds).stream().collect(Collectors.groupingBy(
                row -> (Long) row[0], Collectors.mapping(row -> (Long) row[1], Collectors.toList())));
    }

    public PageResult<InquiryItem> list(InquiryState state, String category, int page, int size) {
        Page<Inquiry> p = inquiries.search(state, category == null || category.isBlank() ? null : category,
                PageRequest.of(Math.max(0, page), Math.clamp(size, 1, 50)));
        Map<Long, List<Long>> ids = imageIds(p.getContent().stream().map(Inquiry::getId).toList());
        return new PageResult<>(p.getContent().stream()
                .map(i -> toItem(i, ids.getOrDefault(i.getId(), List.of()))).toList(), p.getNumber(),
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
        return toItem(inquiries.save(i), imageIds(List.of(id)).getOrDefault(id, List.of()));
    }

    /** 첨부 이미지는 DB가 함께 지운다(V13의 on delete cascade). 되살릴 수 없다 */
    @Transactional
    public void delete(long id) {
        inquiries.delete(inquiries.findById(id).orElseThrow(() -> ApiException.notFound("문의를 찾을 수 없습니다.")));
    }

    /** 접수한 지 보관 기간이 지난 문의를 처리 상태와 상관없이 하루에 한 번 지운다. 0이면 지우지 않는다 */
    @Scheduled(initialDelay = 60_000, fixedDelay = 86_400_000)
    @Transactional
    public void purgeExpired() {
        if (retentionDays > 0) {
            inquiries.deleteByCreatedAtBefore(LocalDateTime.now().minusDays(retentionDays));
        }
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
                              String createdAt, InquiryState state, String stateLabel, List<Long> imageIds) {
    }

    public record Options(List<String> categories, List<String> targetFuncs) {
    }
}
