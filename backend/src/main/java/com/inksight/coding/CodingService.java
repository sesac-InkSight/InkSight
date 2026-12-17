package com.inksight.coding;

import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDocument.Coding;
import com.inksight.exam.ExamDocument.Response;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import com.inksight.score.ScoreService;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 결과지 분석의 부호화 단계: ① 반응영역 판정 → ② AI 요청 → ③ 부호 제안 → ④ 규칙 재확인 → ⑤ 검토·확정
 */
@Service
public class CodingService {
    private static final Logger log = LoggerFactory.getLogger(CodingService.class);
    static final String AI_DOWN = "분석하지 못했습니다. 잠시 후 다시 시도해 주세요.";
    static final String AI_QUOTA = "AI 사용 한도를 넘어 분석하지 못했습니다. 관리자에게 알려 주세요.";

    // 반응별 상태 코드. 화면에 보이는 한국어는 프론트(CodingSection.js의 STATUS_LABEL)가 붙인다.
    public static final String READY = "PENDING"; // 확정 대기
    public static final String LOW = "LOW_CONFIDENCE"; // 확신 낮음
    public static final String MISMATCH = "RULE_MISMATCH"; // 규칙 불일치
    public static final String CHECK = "NEEDS_CHECK"; // 확인 필요
    public static final String NO_AI = "NO_AI_SUGGESTION"; // AI 제안 없음
    public static final String DONE = "CONFIRMED"; // 확정

    private final ExamService exams;
    private final LocationJudge judge;
    private final CodingAi ai;
    private final RuleChecker rules;
    private final AccuracyLog accuracyLog;
    private final ScoreService scores;
    private final AppProperties.Ai aiProps;

    public CodingService(ExamService exams, LocationJudge judge, CodingAi ai, RuleChecker rules,
                         AccuracyLog accuracyLog, ScoreService scores, AppProperties props) {
        this.exams = exams;
        this.judge = judge;
        this.ai = ai;
        this.rules = rules;
        this.accuracyLog = accuracyLog;
        this.scores = scores;
        this.aiProps = props.aiOrDefault();
    }

    /** [결과지 분석]. 검사 완료 상태에서만 실행한다. force면 기존 분석 결과를 지우고 다시 한다. */
    public ExamDocument analyze(long examId, boolean force) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() == ExamState.WRITING) {
            throw ApiException.conflict("[검사 완료]를 누른 뒤에 분석할 수 있습니다.");
        }
        if (doc.getState().atLeast(ExamState.ENCODING) && !force) {
            throw ApiException.conflict("기존 분석 결과가 지워집니다. 계속할까요?");
        }
        // 반응을 여러 개 동시에 AI에 요청한다(inksight.ai.concurrency, 기본 10개). 반응 하나가 15초 안팎이라 차례로 하면 너무 길다
        List<Response> responses = doc.getResponses();
        List<Coding> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(Math.min(aiProps.threads(),
                Math.max(1, responses.size())))) {
            List<Future<Coding>> jobs = responses.stream().map(r -> pool.submit(() -> codeOne(doc, r))).toList();
            for (Future<Coding> job : jobs) {
                results.add(job.get());
            }
        } catch (ExecutionException e) {
            if (e.getCause() instanceof CodingAi.AiUnavailableException down) {
                // AI 서버 자체에 연결할 수 없으면 분석을 멈춘다. 검사 기록과 상태는 그대로 둔다
                log.warn("AI 서버 연결 실패 (검사 {}): {}", examId, down.getMessage());
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                        down instanceof CodingAi.AiQuotaExceededException ? AI_QUOTA : AI_DOWN);
            }
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, AI_DOWN);
        }
        for (int i = 0; i < responses.size(); i++) {
            responses.get(i).setCoding(results.get(i));
        }
        markPerseveration(responses);
        doc.setSummary(null);
        doc.setReport(null);
        doc.setState(ExamState.ENCODING);
        exams.save(doc);
        return doc;
    }

    private Coding codeOne(ExamDocument doc, Response r) {
        Coding c = new Coding();
        LocationJudge.Result loc = judge.judge(r.getCard(), r.isWholeW(), r.getMarks());
        c.setLocation(loc.location());
        c.setAreaCodes(loc.areaCodes());
        c.setSpaceCandidate(loc.spaceCandidate());
        c.setLocationUncertain(loc.uncertain());
        c.setAiModel(ai.modelName());
        c.setPromptVersion(ai.promptVersion());
        List<String> issues = new ArrayList<>(loc.notes().stream().map(n -> "반응영역: " + n).toList());

        CodingAi.Suggestion s = null;
        CodingAi.Request request = new CodingAi.Request(doc.getId() == null ? 0 : doc.getId(), r.getNo(), r.getCard(),
                r.getResponse(), r.getInquiry(), loc.location(), loc.areaCodes(), loc.spaceCandidate(),
                loc.uncertain(), r.isWholeW() ? 0 : r.getMarks().size(), // W의 부분 표시는 대상 수가 아니다
                rules.fqEntries(r.getCard(), loc.location(), loc.areaCodes(), loc.spaceCandidate()),
                r.getRotation(), rules.popularEntries(r.getCard(), loc.location(), loc.areaCodes()), loc.notes());
        for (int i = 0; i < ai.maxTries() && s == null; i++) {
            try {
                s = ai.suggest(request);
            } catch (CodingAi.AiUnavailableException e) {
                throw e;
            } catch (RuntimeException e) {
                // 반응 원문이 예외 메시지에 섞이지 않도록 메시지만 남긴다
                log.warn("AI 부호 제안 실패 (반응 {}, 시도 {}): {}", r.getNo(), i + 1, e.getMessage());
            }
        }
        if (s == null) {
            c.setStatus(NO_AI);
            c.setRuleIssues(issues);
            return c;
        }

        CodeLine code = new CodeLine();
        code.location = loc.location() == null ? "D" : loc.location();
        code.space = s.space() && (loc.spaceCandidate() || s.zActivities() != null);
        code.dq = s.dq();
        code.determinants = new ArrayList<>(s.determinants());
        code.fq = s.fq();
        code.pair = s.pair();
        code.contents = new ArrayList<>(s.contents());
        code.popular = s.popular();
        code.specials = new ArrayList<>(s.specials());
        List<String> zActivities = s.zActivities() != null ? s.zActivities()
                : s.zActivity() == null ? List.of() : List.of(s.zActivity());
        issues.addAll(rules.check(r.getCard(), r.getResponse(), r.getInquiry(), loc.areaCodes(), code, zActivities,
                s.fqItem(), s.popularFromList()));
        String white = whiteSpaceIssue(r.isWholeW(), r.getMarks().size(), loc.spaceCandidate(), code.space);
        if (white != null) {
            issues.add(white);
        }
        String human = rules.applyHumanCode(r.getCard(), code);
        if (human != null) {
            issues.add(human);
        }
        // Z 점수와 GHR·PHR을 채운 뒤에 기호 규칙을 확인한다
        try {
            code.validateFor(r.getCard());
        } catch (CodeLine.CodeFormatException e) {
            issues.add("형식: " + e.getMessage());
        }

        String line = code.format();
        c.setAiCode(line);
        c.setCode(line);
        c.setEvidence(s.evidence());
        c.setUncertainFields(s.uncertainFields());
        c.setAlternatives(s.alternatives());
        c.setConfidence(s.confidence());
        c.setResponseMasked(s.responseMasked());
        c.setReasonMasked(s.reasonMasked());
        if (s.aiModel() != null) {
            c.setAiModel(s.aiModel());
        }
        if (s.promptVersion() != null) {
            c.setPromptVersion(s.promptVersion());
        }
        c.setRuleIssues(issues);
        c.setStatus(statusOf(c));
        return c;
    }

    /**
     * 반복(PSV) 첫째 경우: 같은 카드에서 연이은 두 반응의 채점이 특수점수와 P를 빼고 같으면 PSV 후보로 표시한다.
     * 워크북 106쪽: 특수점수를 제외한 모든 기호가 같아야 하지만 평범반응이 반복될 필요는 없다
     * (예: 카드 V "박쥐 Wo Fo A P 1.0" 다음 "새"). 12-12 고침: 전에는 P까지 같아야 했다.
     * 다른 두 경우(앞 카드와 같은 대상, 기계적 반복)는 말을 봐야 하므로 AI와 임상심리사가 정한다.
     */
    private void markPerseveration(List<Response> responses) {
        for (int i = 1; i < responses.size(); i++) {
            Response prev = responses.get(i - 1);
            Response cur = responses.get(i);
            Coding a = prev.getCoding();
            Coding b = cur.getCoding();
            if (a == null || b == null || a.getAiCode() == null || b.getAiCode() == null
                    || !Objects.equals(prev.getCard(), cur.getCard())) {
                continue;
            }
            if (sameForPerseveration(a.getAiCode(), b.getAiCode()) && !b.getAiCode().contains("PSV")) {
                List<String> issues = new ArrayList<>(b.getRuleIssues() == null ? List.of() : b.getRuleIssues());
                issues.add("특수점수: 같은 카드의 바로 앞 반응과 채점이 같습니다(PSV 후보)");
                b.setRuleIssues(issues);
                b.setStatus(statusOf(b));
            }
        }
    }

    /** 같은 카드 반복(PSV) 비교: 특수점수와 P를 뺀 나머지 기호가 모두 같은지. 읽을 수 없는 부호면 글자 그대로 비교 */
    static boolean sameForPerseveration(String prev, String cur) {
        try {
            CodeLine a = CodeLine.parse(prev);
            CodeLine b = CodeLine.parse(cur);
            return Objects.equals(a.location, b.location) && a.space == b.space && Objects.equals(a.dq, b.dq)
                    && a.determinants.equals(b.determinants) && Objects.equals(a.fq, b.fq) && a.pair == b.pair
                    && a.contents.equals(b.contents) && Objects.equals(a.z, b.z);
        } catch (RuntimeException e) {
            return prev.replace(" PSV", "").trim().equals(cur.replace(" PSV", "").trim());
        }
    }

    static final String WHITE_SPACE_ISSUE = "흰 공간: 전체(W) 안에서 흰 공간을 짚었는데 부호에 S가 없습니다. 흰 공간을 반응에 썼는지 확인해 주세요.";

    /**
     * [전체(W)]를 켠 채 그린 부분 표시가 흰 공간(S 영역)을 짚었는데 부호에 S가 없으면 "확인 필요"로 알린다.
     * AI는 S를 말로만 정하므로(질문 단계에 "흰 부분" 같은 말이 없으면 S를 붙이지 않음) 표시로 짚은 것을 놓칠 수 있다.
     * W가 아닌 반응은 동그라미가 흰 공간을 함께 감싸는 일이 흔해 알리지 않는다.
     */
    static String whiteSpaceIssue(boolean wholeW, int markCount, boolean spaceCandidate, boolean codeSpace) {
        return wholeW && markCount > 0 && spaceCandidate && !codeSpace ? WHITE_SPACE_ISSUE : null;
    }

    private String statusOf(Coding c) {
        if (c.isConfirmed()) {
            return DONE;
        }
        if (c.isLocationUncertain()) {
            return CHECK;
        }
        if (c.getRuleIssues() != null && c.getRuleIssues().stream().anyMatch(i -> i.startsWith("흰 공간:"))) {
            return CHECK;
        }
        if (c.getRuleIssues() != null && c.getRuleIssues().stream().anyMatch(i -> !i.startsWith("반응영역"))) {
            return MISMATCH;
        }
        if (c.getUncertainFields() != null && !c.getUncertainFields().isEmpty()) {
            return CHECK;
        }
        if (c.getConfidence() != null && c.getConfidence() < aiProps.lowThreshold()) {
            return LOW;
        }
        return READY;
    }

    /** [수정]: 부호를 고쳐서 확정한다. 형식이 틀리면 저장하지 않는다. */
    public ExamDocument updateCode(long examId, String responseId, String text) {
        ExamDocument doc = editable(examId);
        Response r = find(doc, responseId);
        ParsedCode parsed = parseFor(r, text);
        CodeLine code = parsed.code();
        Coding c = r.getCoding() == null ? new Coding() : r.getCoding();
        c.setCode(code.format());
        if (!Objects.equals(c.getLocation(), code.location)) {
            c.setAreaCodes(List.of());
        }
        c.setLocation(code.location);
        c.setLocationUncertain(false);
        return saveConfirmation(doc, r, c, parsed.notice());
    }

    /** [수락]: 제안된 부호를 그대로 확정한다. */
    public ExamDocument accept(long examId, String responseId) {
        ExamDocument doc = editable(examId);
        Response r = find(doc, responseId);
        Coding c = r.getCoding();
        if (c == null || c.getCode() == null) {
            throw ApiException.badRequest("제안된 부호가 없습니다. 부호를 직접 입력해 주세요.");
        }
        ParsedCode parsed = parseFor(r, c.getCode());
        if (c.isLocationUncertain()) {
            throw ApiException.badRequest("반응영역을 확인해야 합니다. [수정]으로 반응영역을 정해 주세요.");
        }
        c.setCode(parsed.code().format());
        return saveConfirmation(doc, r, c, parsed.notice());
    }

    /** 부호를 읽고 카드에 맞는지(무채색 카드의 색채, GHR·PHR, Z값)까지 확인한다. */
    private ParsedCode parseFor(Response r, String text) {
        try {
            CodeLine code = CodeLine.parse(text);
            String notice = rules.applyHumanCode(r.getCard(), code, true);
            code.validateFor(r.getCard());
            rules.checkZValue(r.getCard(), code);
            return new ParsedCode(code, notice);
        } catch (CodeLine.CodeFormatException e) {
            throw ApiException.badRequest("올바른 기호를 입력해 주세요. " + e.getMessage());
        }
    }

    private record ParsedCode(CodeLine code, String notice) {}

    private ExamDocument saveConfirmation(ExamDocument doc, Response r, Coding c, String notice) {
        c.setConfirmed(true);
        c.setStatus(DONE);
        r.setCoding(c);
        accuracyLog.record(doc, r);
        exams.save(doc);
        doc.setConfirmationNotice(notice);
        return doc;
    }

    /** 확정을 취소하고 다시 고칠 수 있게 한다. */
    public ExamDocument unconfirm(long examId, String responseId) {
        ExamDocument doc = editable(examId);
        Response r = find(doc, responseId);
        if (r.getCoding() != null) {
            r.getCoding().setConfirmed(false);
            r.getCoding().setStatus(statusOf(r.getCoding()));
        }
        return save(doc);
    }

    /** [부호 확정]: 모든 반응이 확정되어야 한다. 구조적 요약을 계산하고 SUMMARY 단계로 넘어간다. */
    public ExamDocument confirmAll(long examId) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.ENCODING) {
            throw ApiException.conflict("부호 검토 단계가 아닙니다.");
        }
        long left = doc.getResponses().stream()
                .filter(r -> r.getCoding() == null || !r.getCoding().isConfirmed()).count();
        if (left > 0) {
            throw ApiException.badRequest("확정하지 않은 반응이 " + left + "개 있습니다.");
        }
        doc.setSummary(scores.calculate(doc));
        doc.setReport(null);
        doc.setState(ExamState.SUMMARY);
        exams.save(doc);
        return doc;
    }

    /**
     * 부호 검토로 되돌린다. 구조적 요약·보고서 단계에서 부호를 다시 고칠 때 쓴다.
     * 점수는 부호를 다시 확정하면 다시 계산된다.
     */
    public ExamDocument reopen(long examId) {
        ExamDocument doc = exams.get(examId);
        if (!doc.getState().atLeast(ExamState.SUMMARY)) {
            return doc;
        }
        doc.setState(ExamState.ENCODING);
        if (doc.getSummary() != null) {
            doc.getSummary().setConfirmed(false);
        }
        if (doc.getReport() != null) {
            doc.getReport().setConfirmed(false);
        }
        exams.save(doc);
        return doc;
    }

    private ExamDocument editable(long examId) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.ENCODING) {
            throw ApiException.conflict("부호 검토 단계에서만 부호를 고칠 수 있습니다.");
        }
        return doc;
    }

    private ExamDocument save(ExamDocument doc) {
        exams.save(doc);
        return doc;
    }

    private static Response find(ExamDocument doc, String responseId) {
        return doc.getResponses().stream().filter(r -> r.getId().equals(responseId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("반응을 찾을 수 없습니다."));
    }
}
