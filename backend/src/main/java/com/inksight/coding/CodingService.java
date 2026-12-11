package com.inksight.coding;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDocument.Coding;
import com.inksight.exam.ExamDocument.Response;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import com.inksight.score.ScoreService;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 결과지 분석의 부호화 단계: ① 반응영역 판정 → ② AI 요청 → ③ 부호 제안 → ④ 규칙 재확인 → ⑤ 검토·확정
 */
@Service
public class CodingService {
    private static final Logger log = LoggerFactory.getLogger(CodingService.class);
    private static final int MAX_TRIES = 2;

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

    public CodingService(ExamService exams, LocationJudge judge, CodingAi ai, RuleChecker rules,
                         AccuracyLog accuracyLog, ScoreService scores) {
        this.exams = exams;
        this.judge = judge;
        this.ai = ai;
        this.rules = rules;
        this.accuracyLog = accuracyLog;
        this.scores = scores;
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
        for (Response r : doc.getResponses()) {
            r.setCoding(codeOne(doc, r));
        }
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
        for (int i = 0; i < MAX_TRIES && s == null; i++) {
            try {
                s = ai.suggest(new CodingAi.Request(doc.getClientCode(), r.getNo(), r.getCard(), r.getResponse(),
                        r.getInquiry(), loc.location(), loc.areaCodes(), loc.spaceCandidate(), r.getMarks().size()));
            } catch (RuntimeException e) {
                log.warn("AI 부호 제안 실패 (반응 {}, 시도 {})", r.getNo(), i + 1, e);
            }
        }
        if (s == null) {
            c.setStatus(NO_AI);
            c.setRuleIssues(issues);
            return c;
        }

        CodeLine code = new CodeLine();
        code.location = loc.location() == null ? "D" : loc.location();
        code.space = s.space() && loc.spaceCandidate();
        code.dq = s.dq();
        code.determinants = new ArrayList<>(s.determinants());
        code.fq = s.fq();
        code.pair = s.pair();
        code.contents = new ArrayList<>(s.contents());
        code.popular = s.popular();
        code.specials = new ArrayList<>(s.specials());
        issues.addAll(rules.check(r.getCard(), r.getResponse(), r.getInquiry(), loc.areaCodes(), code, s.zActivity()));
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
        c.setConfidence(s.confidence());
        c.setRuleIssues(issues);
        c.setStatus(statusOf(c));
        return c;
    }

    private static String statusOf(Coding c) {
        if (c.isConfirmed()) {
            return DONE;
        }
        if (c.isLocationUncertain()) {
            return CHECK;
        }
        if (c.getRuleIssues() != null && c.getRuleIssues().stream().anyMatch(i -> !i.startsWith("반응영역"))) {
            return MISMATCH;
        }
        if ("낮음".equals(c.getConfidence())) {
            return LOW;
        }
        return READY;
    }

    /** [수정]: 부호를 고쳐서 확정한다. 형식이 틀리면 저장하지 않는다. */
    public ExamDocument updateCode(long examId, String responseId, String text) {
        ExamDocument doc = editable(examId);
        Response r = find(doc, responseId);
        CodeLine code;
        try {
            code = parseFor(r, text);
        } catch (CodeLine.CodeFormatException e) {
            throw ApiException.badRequest("올바른 기호를 입력해 주세요. " + e.getMessage());
        }
        Coding c = r.getCoding() == null ? new Coding() : r.getCoding();
        c.setCode(code.format());
        c.setLocation(code.location);
        c.setLocationUncertain(false);
        confirm(doc, r, c);
        return save(doc);
    }

    /** [수락]: 제안된 부호를 그대로 확정한다. */
    public ExamDocument accept(long examId, String responseId) {
        ExamDocument doc = editable(examId);
        Response r = find(doc, responseId);
        Coding c = r.getCoding();
        if (c == null || c.getCode() == null) {
            throw ApiException.badRequest("제안된 부호가 없습니다. 부호를 직접 입력해 주세요.");
        }
        try {
            parseFor(r, c.getCode());
        } catch (CodeLine.CodeFormatException e) {
            throw ApiException.badRequest("올바른 기호를 입력해 주세요. " + e.getMessage());
        }
        if (c.isLocationUncertain()) {
            throw ApiException.badRequest("반응영역을 확인해야 합니다. [수정]으로 반응영역을 정해 주세요.");
        }
        confirm(doc, r, c);
        return save(doc);
    }

    /** 부호를 읽고 카드에 맞는지(무채색 카드의 색채, GHR·PHR, Z값)까지 확인한다. */
    private CodeLine parseFor(Response r, String text) {
        CodeLine code = CodeLine.parse(text);
        code.validateFor(r.getCard());
        rules.checkZValue(r.getCard(), code);
        return code;
    }

    private void confirm(ExamDocument doc, Response r, Coding c) {
        c.setConfirmed(true);
        c.setStatus(DONE);
        r.setCoding(c);
        accuracyLog.record(doc, r);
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
