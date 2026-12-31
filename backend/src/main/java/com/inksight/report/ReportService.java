package com.inksight.report;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDocument.Report;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import com.inksight.score.ExamSummary;
import com.inksight.score.ExamSummaryDto;
import com.inksight.score.ScoreService;
import com.inksight.score.ExamSummaryRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReportService {
    private static final Logger log = LoggerFactory.getLogger(ReportService.class);

    /**
     * 눈에 보이지 않는 글자: 공백(유니코드 포함), 제어·서식 문자, 한글 채움 문자, 점자 빈칸, 변형 선택자 등.
     * 화면(frontend ReportSection의 hasReportContent)과 같은 기준이라, 화면을 거치지 않아도 이런 글자만 있는 보고서는 확정할 수 없다.
     */
    private static final Pattern INVISIBLE = Pattern.compile(
            "[\\s\\p{Z}\\p{Cc}\\p{Cf}\\u034F\\u115F\\u1160\\u17B4\\u17B5\\u180B-\\u180D\\u180F\\u2800"
                    + "\\u3164\\uFE00-\\uFE0F\\uFFA0\\x{E0100}-\\x{E01EF}]");

    private final ExamService exams;
    private final ReportAi ai;
    private final ExamSummaryRepository summaryRepository;
    private final Set<Long> generatingExamIds = ConcurrentHashMap.newKeySet();

    public ReportService(
            ExamService exams,
            ReportAi ai,
            ExamSummaryRepository summaryRepository
    ) {
        this.exams = exams;
        this.ai = ai;
        this.summaryRepository = summaryRepository;
    }

    /** 영역별 항목 순서. 화면(frontend SummarySection의 GROUPS)과 같게 둔다. 저장된 순서는 영역에 따라 뒤섞여 있다 */
    private static final Map<String, List<String>> ITEM_ORDER = Map.of(
            "core", List.of("R", "L", "EB", "EA", "EBPer", "eb", "es", "D", "Adj es", "Adj D", "FM", "m", "SumC'", "SumT", "SumV", "SumY"),
            "ideation", List.of("a:p", "Ma:Mp", "2AB+Art+Ay", "MOR", "Sum6", "Lv2", "WSum6", "M-", "Mnone"),
            "affect", List.of("FC:CF+C", "Pure C", "SumC':WSumC", "Afr", "S", "Blends:R", "CP"),
            "mediation", List.of("XA%", "WDA%", "X-%", "S-", "P", "X+%", "Xu%"),
            "processing", List.of("Zf", "Zd", "W:D:Dd", "W:M", "PSV", "DQ+", "DQv"),
            "interpersonal", List.of("COP", "AG", "GHR:PHR", "a:p", "Food", "SumT", "Human Cont", "Pure H", "PER", "Iso Index"),
            "selfPerception", List.of("3r+(2)/R", "Fr+rF", "SumV", "FD", "An+Xy", "H:(H)+Hd+(Hd)"),
            "specialIndices", List.of("PTI", "DEPI", "CDI", "S-CON", "HVI", "OBS"));

    /** 구조적 요약 값(고친 값 반영). 항목은 화면과 같은 순서로 돌려준다 */
    public static Map<String, Object> effectiveSummary(ExamDocument doc) {
        Map<String, Object> m = new LinkedHashMap<>();
        doc.getSummary().sections().forEach((name, section) -> {
            List<String> order = ITEM_ORDER.get(name);
            if (order == null || section == null) {
                m.put(name, section);
                return;
            }
            Map<String, Object> sorted = new LinkedHashMap<>();
            order.stream().filter(section::containsKey).forEach(k -> sorted.put(k, section.get(k)));
            section.forEach(sorted::putIfAbsent); // 순서를 모르는 항목은 뒤에
            m.put(name, sorted);
        });
        return m;
    }

    /** DB에 저장된 최종 요약표를 조회하고 기존 부가 정보를 보존한다. */
    private ExamSummaryDto loadLatestSummary(ExamDocument doc) {
        ExamSummaryDto latest = findLatestSummary(doc);

        if (latest == null) {
            throw ApiException.notFound("저장된 구조적 요약을 찾을 수 없습니다.");
        }

        return latest;
    }

    /** DB 요약표가 없으면 null을 반환한다. 조회 및 변환 오류는 전파한다. */
    private ExamSummaryDto findLatestSummary(ExamDocument doc) {
        ExamSummary summary = summaryRepository.findByExamId(doc.getId());

        if (summary == null) {
            return null;
        }

        ExamSummaryDto latest = ExamSummaryDto.from(summary);
        ExamSummaryDto previous = doc.getSummary();

        if (previous != null) {
            latest.setNote(previous.getNote());
            latest.setConfirmed(previous.isConfirmed());
            latest.setOverridden(previous.getOverridden());
        }

        return latest;
    }

    /** 화면이 본 점수의 번호를 확인하지 않고 확정한다. */
    public ExamDocument confirmSummary(long examId) {
        return confirmSummary(examId, null);
    }

    /** [점수 확정]: 구조적 요약을 확정하고 AI 보고서 초안을 만든다. seen은 화면이 본 점수의 번호(검사의 recordVersion)다. */
    public ExamDocument confirmSummary(long examId, Long seen) {
        return confirmSummary(examId, seen, true);
    }

    /** useAi가 false면 [보고서 직접 작성]: AI를 부르지 않고 빈 보고서로 넘어간다. AI 비용이나 하루 횟수를 다 썼을 때도 쓸 수 있다. */
    public ExamDocument confirmSummary(long examId, Long seen, boolean useAi) {
        // 중복 생성 여부를 확인하기 전에 검사 조회를 수행한다.
        exams.get(examId);

        if (!generatingExamIds.add(examId)) {
            throw ApiException.conflict("이미 보고서를 생성하고 있습니다. 잠시 후 다시 시도해 주세요.");
        }

        try {
            // 잠금 획득 후 최신 검사 상태를 다시 확인한다.
            ExamDocument doc = exams.get(examId);
            if (doc.getState() != ExamState.SUMMARY || doc.getSummary() == null) {
                throw ApiException.conflict("구조적 요약 단계가 아닙니다.");
            }
            if (seen != null && doc.getRecordVersion() != seen) {
                throw ApiException.conflict(ScoreService.STALE);
            }

            // 검사 파일의 이전 점수가 아닌 DB의 최종 요약표를 사용한다.
            ExamSummaryDto latestSummary = loadLatestSummary(doc);
            Map<String, Object> summary = new LinkedHashMap<>(latestSummary.sections());

            ReportAi.Draft draft = null;
            try {
                if (useAi) {
                    draft = ai.draft(examId, summary);
                }
            } catch (ApiException e) {
                throw e;
            } catch (RuntimeException e) {
                log.warn(
                        "보고서 초안 생성 실패: examId={}, errorType={}",
                        examId,
                        e.getClass().getSimpleName()
                );
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "분석하지 못했습니다. 잠시 후 다시 시도해 주세요."
                );
            }

            // 초안을 쓰는 동안 다른 탭에서 고쳤을 수 있다. 처음 읽은 문서를 저장하면 그 수정이 되돌아간다.
            doc = exams.get(examId);
            if (doc.getState() != ExamState.SUMMARY
                    || !loadLatestSummary(doc).sections().equals(latestSummary.sections())) {
                throw ApiException.conflict("보고서를 만드는 동안 검사가 바뀌어 초안을 버렸습니다. 새로 고친 뒤 점수를 다시 확정해 주세요.");
            }

            // 보고서가 근거로 쓰는 최종 요약표를 검사 문서에 보존한다.
            latestSummary.setConfirmed(true);
            doc.setSummary(latestSummary);

            Report report = new Report();
            if (draft == null) {
                report.setText("");
            } else {
                report.setAiDraft(draft.text());
                report.setText(draft.text());
                report.setBasis(draft.basis());
                report.setAiModel(draft.model());
                report.setPromptVersion(draft.promptVersion());
            }

            doc.setReport(report);
            doc.setState(ExamState.REPORT);
            exams.save(doc);
            return doc;
        } finally {
            generatingExamIds.remove(examId);
        }
    }

    @Transactional
    public ExamDocument saveText(long examId, String text) {
        return saveText(examId, text, null);
    }

    /**
     * 보고서 글 수동 저장. 부호와 점수는 이 단계에서 바꾸지 않는다.
     * baseText는 화면이 고치기 시작한 글이다. 그사이 다른 탭에서 바뀌었으면 덮지 않는다(null이면 확인하지 않음).
     */
    @Transactional
    public ExamDocument saveText(long examId, String text, String baseText) {
        ExamDocument doc = exams.getForReportUpdate(examId);
        if (doc.getState() != ExamState.REPORT || doc.getReport() == null) {
            throw ApiException.conflict("보고서 작성 단계가 아닙니다.");
        }

        String next = text == null ? "" : text;
        String current = Objects.toString(doc.getReport().getText(), "");
        // 저장 응답만 못 받고 다시 보낸 경우(current == next)는 잃을 것이 없으므로 받는다
        if (baseText != null && !current.equals(baseText) && !current.equals(next)) {
            throw ApiException.conflict("다른 탭이나 화면에서 보고서가 먼저 바뀌었습니다. 고친 글을 복사해 둔 뒤 새로 고쳐 주세요.");
        }

        doc.getReport().setText(next);
        exams.save(doc);
        return doc;
    }

    static boolean hasContent(String text) {
        return text != null && !INVISIBLE.matcher(text).replaceAll("").isEmpty();
    }

    /** [보고서 확정]: 작성 완료. 이후 내려받을 수 있다. */
    @Transactional
    public ExamDocument confirm(long examId) {
        ExamDocument doc = exams.getForReportUpdate(examId);
        if (doc.getState() != ExamState.REPORT || doc.getReport() == null) {
            throw ApiException.conflict("보고서 작성 단계가 아닙니다.");
        }

        if (!hasContent(doc.getReport().getText())) {
            throw ApiException.badRequest("보고서 내용이 비어 있습니다.");
        }

        doc.getReport().setConfirmed(true);
        doc.setState(ExamState.COMPLETE);
        exams.save(doc);
        return doc;
    }

    /** 작성 완료를 취소하고 보고서를 다시 고친다. */
    public ExamDocument reopen(long examId) {
        ExamDocument doc = exams.get(examId);

        if (doc.getState() != ExamState.COMPLETE || doc.getReport() == null) {
            throw ApiException.conflict("작성 완료된 보고서가 없습니다.");
        }

        doc.getReport().setConfirmed(false);
        doc.setState(ExamState.REPORT);
        exams.save(doc);
        return doc;
    }

    /** 구조적 요약으로 되돌리고 기존 보고서를 삭제한다. */
    public ExamDocument backToSummary(long examId) {
        ExamDocument doc = exams.get(examId);

        if ((doc.getState() != ExamState.REPORT
                && doc.getState() != ExamState.COMPLETE)
                || doc.getSummary() == null) {
            throw ApiException.conflict("구조적 요약 단계로 돌아갈 수 없습니다.");
        }

        doc.getSummary().setConfirmed(false);
        doc.setReport(null);
        doc.setState(ExamState.SUMMARY);
        exams.save(doc);
        return doc;
    }

    /** Word로 내려받을 검사. 어느 단계든 내려받을 수 있다. */
    public ExamDocument forDownload(long examId) {
        ExamDocument doc = exams.get(examId);

        // 요약표 작성 중에는 DB의 최신 값을 사용한다.
        // DB 요약표가 없는 기존 검사는 검사 문서의 요약표를 유지한다.
        // 보고서 작성 이후에는 AI 생성 당시 확정한 요약표를 유지한다.
        if (doc.getState() == ExamState.SUMMARY && doc.getSummary() != null) {
            ExamSummaryDto latestSummary = findLatestSummary(doc);

            if (latestSummary != null) {
                doc.setSummary(latestSummary);
            } else {
                log.warn(
                        "Word 다운로드 시 DB 요약표 없음: examId={}, 기존 검사 문서 요약표 사용",
                        examId
                );
            }
        }

        return doc;
    }
}
