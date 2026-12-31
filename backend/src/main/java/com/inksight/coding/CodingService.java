package com.inksight.coding;

import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDocument.Coding;
import com.inksight.exam.ExamDocument.Response;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import com.inksight.score.ScoreService;
import com.inksight.usage.AiUsage;
import com.inksight.usage.AiUsageService;
import com.inksight.usage.UsageMeter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.concurrent.DelegatingSecurityContextExecutorService;
import org.springframework.stereotype.Service;

/**
 * 결과지 분석의 부호화 단계: ① 반응영역 판정 → ② AI 요청 → ③ 부호 제안 → ④ 규칙 재확인 → ⑤ 검토·확정
 */
@Service
public class CodingService {
    private static final Logger log = LoggerFactory.getLogger(CodingService.class);
    static final String AI_DOWN = "분석하지 못했습니다. 잠시 후 다시 시도해 주세요.";
    static final String AI_QUOTA = "AI 사용 한도를 넘어 분석하지 못했습니다. AI 없이 부호를 직접 입력할 수 있습니다.";

    // 반응별 상태 코드. 화면에 보이는 한국어는 프론트(CodingSection.js의 STATUS_LABEL)가 붙인다.
    public static final String READY = "PENDING"; // 확정 대기
    public static final String LOW = "LOW_CONFIDENCE"; // 확신 낮음
    public static final String MISMATCH = "RULE_MISMATCH"; // 규칙 불일치
    public static final String CHECK = "NEEDS_CHECK"; // 확인 필요
    public static final String NO_AI = "NO_AI_SUGGESTION"; // AI 제안 없음
    public static final String AI_SKIPPED = "AI_SKIPPED"; // AI 분석 안 함(MAX_AI_RESPONSES를 넘은 반응)
    public static final String DONE = "CONFIRMED"; // 확정

    /**
     * 부호를 확정·취소하는 일은 검사 전체를 읽어 고친 뒤 통째로 쓴다. 두 탭에서 서로 다른 반응을 거의 동시에 확정하면
     * 나중에 쓴 쪽이 먼저 쓴 쪽의 확정을 덮어쓰므로, 같은 검사의 이 일들은 한 번에 하나씩 하게 한다.
     * 검사 번호로 칸을 나눠(다른 검사끼리는 기다리지 않는다) 잠금을 쓰고, 서버가 하나일 때만 맞다.
     * shortcut: 서버를 여러 대로 늘리면 DB 기록 번호 비교로 바꿔야 한다.
     */
    private static final int LOCK_STRIPES = 64;
    private final ReentrantLock[] editLocks = java.util.stream.Stream.generate(ReentrantLock::new)
            .limit(LOCK_STRIPES).toArray(ReentrantLock[]::new);

    private <T> T exclusive(long examId, Supplier<T> body) {
        ReentrantLock lock = editLocks[(int) (examId & (LOCK_STRIPES - 1))];
        lock.lock();
        try {
            // 돌고 있는 (다시) 분석은 끝나면서 부호를 덮어쓰므로, 그동안 바꾼 부호는 사라진다. 그래서 받지 않는다
            AnalysisStatus job = jobs.get(examId);
            if (job != null && "RUNNING".equals(job.status())) {
                throw ApiException.conflict("AI가 다시 분석하는 중이라 부호를 바꿀 수 없습니다. 분석이 끝난 뒤 다시 해 주세요.");
            }
            return body.get();
        } finally {
            lock.unlock();
        }
    }

    private final ExamService exams;
    private final LocationJudge judge;
    private final CodingAi ai;
    private final RuleChecker rules;
    private final AccuracyLog accuracyLog;
    private final ScoreService scores;
    private final AppProperties.Ai aiProps;
    private final AiUsageService usage;

    public CodingService(ExamService exams, LocationJudge judge, CodingAi ai, RuleChecker rules,
                         AccuracyLog accuracyLog, ScoreService scores, AppProperties props,
                         AiUsageService usage) {
        this.exams = exams;
        this.judge = judge;
        this.ai = ai;
        this.rules = rules;
        this.accuracyLog = accuracyLog;
        this.scores = scores;
        this.aiProps = props.aiOrDefault();
        this.usage = usage;
    }

    /**
     * 분석 진행 상태. status: RUNNING | DONE | FAILED | NONE(기록 없음, 서버를 다시 켠 경우 등)
     * RUNNING이고 분석이 시작됐으면 done(끝난 반응 수), total(전체 반응 수)도 준다.
     * 차례를 기다리는 중이면 running(지금 분석 중인 검사 수), ahead(내 앞에서 기다리는 검사 수), waitMs(시작까지 예상 시간)도 준다.
     */
    public record AnalysisStatus(String status, String error, Integer done, Integer total, Integer running,
                                 Integer ahead, Long waitMs) {
        static final AnalysisStatus RUNNING = new AnalysisStatus("RUNNING", null);
        static final AnalysisStatus NONE = new AnalysisStatus("NONE", null);

        AnalysisStatus(String status, String error) {
            this(status, error, null, null, null, null, null);
        }
    }

    /**
     * 부호화 기록이 없을 때 대기 시간을 짐작하는 값: 동시에 보낸 반응 묶음 하나가 끝나는 데 걸리는 시간.
     * 실제 AI(gpt-6.1-terra, 프롬프트 v7)로 반응 24개(세 묶음)를 분석하는 데 38.5초 걸렸다(2026-12-28).
     */
    private static final long DEFAULT_MS_PER_ROUND = 13_000;

    /** 검사별 분석 진행 상태(서버 메모리). 분석은 끝나야 저장되므로 서버를 다시 켜도 검사 기록은 그대로다. */
    private final Map<Long, AnalysisStatus> jobs = new ConcurrentHashMap<>();
    /** 지금 돌고 있는 분석의 진행 상황 */
    private final Map<Long, AnalysisProgress> progress = new ConcurrentHashMap<>();
    /**
     * 한꺼번에 분석하는 검사 수. 검사마다 반응 10개씩 동시에 요청하면 3건이 분당 약 90만 토큰(v7, 반응당 약 7,400토큰)이라
     * OpenAI 한도(분당 100만)에 가깝다. 더 늘리려면 한도부터 확인한다.
     */
    static final int MAX_RUNNING = 3;
    /** 검사 하나에서 AI가 분석하는 반응 수. 넘는 반응은 프로그램이 정하는 반응영역만 채운다. 바꾸면 화면(AiLimitNote.js)도 바꾼다 */
    static final int MAX_AI_RESPONSES = 30;
    /** 차례를 기다리는 검사(요청한 순서)와 그 검사의 반응 수. 읽고 쓸 때 이 객체로 잠근다 */
    private final Map<Long, Integer> waiting = new LinkedHashMap<>();
    /** 분석을 뒤에서 돌리는 일꾼. 요청한 순서대로 MAX_RUNNING건까지만 돌린다. 요청한 사람의 로그인 정보를 함께 넘긴다. */
    private final ExecutorService background = new DelegatingSecurityContextExecutorService(
            Executors.newFixedThreadPool(MAX_RUNNING, r -> {
                Thread t = new Thread(r, "analysis");
                t.setDaemon(true);
                return t;
            }));

    /**
     * [결과지 분석] 시작. 검사 상태만 확인하고 바로 돌려주며, 분석은 뒤에서 돈다(진행 상태는 {@link #status}).
     * 같은 검사의 분석이 이미 돌고 있으면 새로 시작하지 않고 돌고 있는 것을 알려 준다(버튼을 두 번 눌러도 한 번만 돈다).
     */
    public AnalysisStatus start(long examId, boolean force) {
        ExamDocument doc = exams.get(examId);
        check(doc, force);
        boolean[] started = {false};
        jobs.compute(examId, (k, old) -> {
            if (old != null && "RUNNING".equals(old.status())) {
                return old;
            }
            started[0] = true;
            return AnalysisStatus.RUNNING;
        });
        if (started[0]) {
            Long userId;
            try {
                userId = usage.reserve(AiUsage.CODING);
            } catch (RuntimeException e) {
                jobs.remove(examId);
                throw e;
            }
            try {
                synchronized (waiting) { // 대기 목록의 순서가 실제로 도는 순서와 같도록 함께 넣는다
                    waiting.put(examId, aiCount(doc));
                    background.execute(() -> runInBackground(examId, force, userId));
                }
            } catch (RejectedExecutionException e) {
                synchronized (waiting) {
                    waiting.remove(examId);
                }
                jobs.remove(examId);
                usage.release(AiUsage.CODING, userId);
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, AI_DOWN);
            }
        }
        return AnalysisStatus.RUNNING;
    }

    /**
     * [AI 없이 직접 입력]: AI를 부르지 않고 부호 검토 단계로 넘긴다. 프로그램이 정하는 반응영역만 채우고 하루 횟수도 쓰지 않는다.
     * AI 비용이나 하루 횟수를 다 썼을 때도 검사를 끝까지 할 수 있게 한다. 나중에 [다시 분석]으로 AI 제안을 받을 수 있다.
     */
    public ExamDocument startManual(long examId) {
        return exclusive(examId, () -> {
            ExamDocument doc = exams.get(examId);
            if (doc.getState() != ExamState.EXAMINATION) {
                throw ApiException.conflict("검사 완료 단계에서만 직접 입력을 시작할 수 있습니다. 화면을 새로 고쳐 주세요.");
            }
            if (!exams.claimRecordVersion(examId, doc.getRecordVersion())) {
                throw ApiException.conflict("그사이 검사 기록이 바뀌었습니다. 새로 고친 뒤 다시 시도해 주세요.");
            }
            doc.setRecordVersion(doc.getRecordVersion() + 1);
            doc.getResponses().forEach(r -> r.setCoding(withoutAi(r, MANUAL_ISSUE)));
            doc.setSummary(null);
            doc.setReport(null);
            doc.setState(ExamState.ENCODING);
            return save(doc);
        });
    }

    public AnalysisStatus status(long examId) {
        exams.get(examId); // 없는 검사는 404
        AnalysisStatus s = jobs.getOrDefault(examId, AnalysisStatus.NONE);
        AnalysisProgress p = progress.get(examId);
        if (!"RUNNING".equals(s.status())) {
            return s;
        }
        if (p == null) {
            return waitingStatus(examId);
        }
        return new AnalysisStatus("RUNNING", null, p.done(), p.total(), null, null, null);
    }

    private AnalysisStatus waitingStatus(long examId) {
        List<Integer> ahead = new ArrayList<>(); // 내 앞에서 기다리는 검사들의 반응 수
        int total;
        synchronized (waiting) {
            if (!waiting.containsKey(examId)) {
                return AnalysisStatus.RUNNING; // 막 시작했거나 막 끝난 순간
            }
            total = waiting.get(examId);
            for (Map.Entry<Long, Integer> e : waiting.entrySet()) {
                if (e.getKey() == examId) {
                    break;
                }
                ahead.add(e.getValue());
            }
        }
        long now = System.currentTimeMillis();
        long perRound = msPerRound();
        List<Long> running = progress.values().stream().map(p -> p.remainingMs(perRound, now)).toList();
        long waitMs = AnalysisProgress.waitMs(MAX_RUNNING, running,
                ahead.stream().map(n -> AnalysisProgress.rounds(n, aiProps.threads()) * perRound).toList());
        return new AnalysisStatus("RUNNING", null, 0, total, running.size(), ahead.size(), waitMs);
    }

    /** 최근 부호화가 실제로 걸린 시간으로 구한, 반응 묶음 하나의 평균 시간 */
    private long msPerRound() {
        return (long) usage.recentCodings().stream()
                .mapToLong(u -> u.getElapsedMs() / AnalysisProgress.rounds(u.getTotalCount(), aiProps.threads()))
                .average().orElse(DEFAULT_MS_PER_ROUND);
    }

    private static int aiCount(ExamDocument doc) {
        return Math.min(doc.getResponses().size(), MAX_AI_RESPONSES);
    }

    private void runInBackground(long examId, boolean force, Long userId) {
        synchronized (waiting) {
            waiting.remove(examId);
        }
        AnalysisStatus result;
        UsageMeter meter = new UsageMeter();
        String errorCode = null;
        try {
            analyzeNow(examId, force, meter);
            result = new AnalysisStatus("DONE", null);
        } catch (ApiException e) {
            errorCode = errorCodeOf(e);
            result = new AnalysisStatus("FAILED", e.getMessage());
        } catch (RuntimeException e) {
            log.error("결과지 분석 실패 (검사 {})", examId, e);
            errorCode = "ERROR";
            result = new AnalysisStatus("FAILED", AI_DOWN);
        }
        usage.record(AiUsage.CODING, examId, meter, errorCode);
        usage.release(AiUsage.CODING, userId);
        jobs.put(examId, result);
        progress.remove(examId);
    }

    /** 관리자 [AI 사용량]에 남기는 실패 이유 */
    private static String errorCodeOf(ApiException e) {
        if (AI_QUOTA.equals(e.getMessage())) {
            return "QUOTA";
        }
        return AI_DOWN.equals(e.getMessage()) ? "AI_UNAVAILABLE" : "RECORD_CHANGED";
    }

    /** 분석을 시작할 수 있는 상태인지. 검사 완료와 부호 검토 단계에서만 하고, force가 아니면 기존 분석 결과를 덮어쓰지 않는다. */
    private static void check(ExamDocument doc, boolean force) {
        if (doc.getState() == ExamState.WRITING) {
            throw ApiException.conflict("[검사 완료]를 누른 뒤에 분석할 수 있습니다.");
        }
        // 다시 분석하면 구조적 요약과 보고서가 지워진다. 409는 화면이 "계속할까요?"를 묻고 force로 다시 보내므로 400으로 거절한다
        if (doc.getState().atLeast(ExamState.SUMMARY)) {
            throw ApiException.badRequest("이미 구조적 요약 단계를 지난 검사입니다. 화면을 새로 고친 뒤, 다시 분석하려면 [부호 다시 고치기]를 먼저 눌러 주세요.");
        }
        if (doc.getState().atLeast(ExamState.ENCODING) && !force) {
            throw ApiException.conflict("기존 분석 결과가 지워집니다. 계속할까요?");
        }
    }

    /** 분석 본체. 반응을 AI에 요청해 부호를 제안받고 검사 기록에 저장한다. 오래 걸리므로 요청 안에서 부르지 않는다. */
    private ExamDocument analyzeNow(long examId, boolean force, UsageMeter meter) {
        ExamDocument doc = exams.get(examId);
        check(doc, force);
        // 반응을 여러 개 동시에 AI에 요청한다(inksight.ai.concurrency, 기본 10개). 반응 하나가 15초 안팎이라 차례로 하면 너무 길다
        List<Response> responses = doc.getResponses();
        List<Coding> results = new ArrayList<>();
        int threads = Math.min(aiProps.threads(), Math.max(1, responses.size()));
        AnalysisProgress p = new AnalysisProgress(aiCount(doc), threads, System.currentTimeMillis());
        progress.put(examId, p);
        meter.start(aiCount(doc));
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Coding>> jobs = new ArrayList<>();
            for (int i = 0; i < responses.size(); i++) {
                Response r = responses.get(i);
                boolean useAi = i < MAX_AI_RESPONSES;
                jobs.add(pool.submit(() -> {
                    Coding c = codeOne(doc, r, meter, useAi);
                    if (useAi) {
                        p.finished();
                    }
                    return c;
                }));
            }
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
        // 다시 분석했는데 모든 반응이 제안에 실패했으면(키 오류, AI 회사 장애 등) 기존 부호를 빈 결과로 덮어쓰지 않는다
        if (responses.stream().anyMatch(r -> r.getCoding() != null && r.getCoding().getCode() != null)
                && results.stream().allMatch(c -> c.getCode() == null)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, AI_DOWN);
        }
        // 분석하는 동안 검사 기록을 고쳤으면(다른 탭 등) 읽어 둔 옛 반응으로 덮어쓰지 않고 결과를 버린다
        if (!exams.claimRecordVersion(examId, doc.getRecordVersion())) {
            throw ApiException.conflict("분석하는 동안 검사 기록이 바뀌어 결과를 버렸습니다. 다시 분석해 주세요.");
        }
        doc.setRecordVersion(doc.getRecordVersion() + 1); // 위에서 올린 번호와 맞춘다. 안 맞추면 save()가 기록이 바뀐 것으로 보고 막는다
        for (int i = 0; i < responses.size(); i++) {
            // 일부만 실패하면 그 반응은 옛 부호를 남긴다. 분석을 시작한 뒤에는 기록을 못 고치고, 기록으로 돌아가면 부호가 지워지므로 지금 반응과 맞는다
            Coding old = responses.get(i).getCoding();
            if (results.get(i).getCode() != null || old == null || old.getCode() == null) {
                responses.get(i).setCoding(results.get(i));
                continue;
            }
            List<String> issues = new ArrayList<>(old.getRuleIssues() == null ? List.of() : old.getRuleIssues());
            if (!issues.contains(KEPT_OLD_CODE)) {
                issues.add(KEPT_OLD_CODE);
            }
            old.setRuleIssues(issues);
            old.setStatus(statusOf(old));
        }
        markPerseveration(responses).forEach(c -> c.setStatus(statusOf(c)));
        doc.setSummary(null);
        doc.setReport(null);
        doc.setState(ExamState.ENCODING);
        exams.save(doc);
        return doc;
    }

    static final String KEPT_OLD_CODE = "다시 분석: AI 제안을 받지 못해 이전 부호를 남겼습니다.";
    static final String SKIPPED_ISSUE = "AI 분석 안 함: 파일럿 운영 중이라 검사 하나에 앞의 반응 " + MAX_AI_RESPONSES
            + "개까지만 AI가 분석합니다. 부호를 직접 입력해 주세요.";
    static final String MANUAL_ISSUE = "AI 분석 안 함: 부호를 직접 입력해 주세요.";
    static final String CODE_ONE_FAILED = "프로그램 오류로 AI 제안을 정리하지 못했습니다. 부호를 직접 입력해 주세요.";

    /**
     * 반응 하나의 부호 제안. AI 서버에 연결할 수 없으면 분석 전체를 멈추지만(AiUnavailableException),
     * 그 밖의 예상치 못한 오류(규칙 검사·부호 조립 중 버그 등)는 그 반응만 "AI 제안 없음"으로 두고 나머지 반응은 계속한다.
     */
    private Coding codeOne(ExamDocument doc, Response r, UsageMeter meter, boolean useAi) {
        try {
            return suggestAndCheck(doc, r, meter, useAi);
        } catch (CodingAi.AiUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            // 반응 원문이 로그에 섞이지 않도록 오류 메시지는 빼고 반응 번호, 오류 종류, 오류가 난 코드 위치만 남긴다
            StackTraceElement[] at = e.getStackTrace();
            log.error("반응 부호 정리 실패 (반응 {}): {} at {}", r.getNo(), e.getClass().getName(),
                    at.length > 0 ? at[0] : "?");
            Coding c = new Coding();
            c.setAiModel(ai.modelName());
            c.setPromptVersion(ai.promptVersion());
            c.setRuleIssues(new ArrayList<>(List.of(CODE_ONE_FAILED)));
            c.setStatus(NO_AI);
            return c;
        }
    }

    /** AI를 부르지 않는 반응: 프로그램이 정하는 반응영역만 채우고 이유를 남긴다 */
    private Coding withoutAi(Response r, String reason) {
        Coding c = new Coding();
        List<String> issues = applyLocation(c, judge.judge(r.getCard(), r.isWholeW(), r.getMarks()));
        issues.add(reason);
        c.setStatus(AI_SKIPPED);
        c.setRuleIssues(issues);
        return c;
    }

    private static List<String> applyLocation(Coding c, LocationJudge.Result loc) {
        c.setLocation(loc.location());
        c.setAreaCodes(loc.areaCodes());
        c.setSpaceCandidate(loc.spaceCandidate());
        c.setLocationUncertain(loc.uncertain());
        return new ArrayList<>(loc.notes().stream().map(n -> "반응영역: " + n).toList());
    }

    private Coding suggestAndCheck(ExamDocument doc, Response r, UsageMeter meter, boolean useAi) {
        if (!useAi) {
            return withoutAi(r, SKIPPED_ISSUE);
        }
        Coding c = new Coding();
        LocationJudge.Result loc = judge.judge(r.getCard(), r.isWholeW(), r.getMarks());
        List<String> issues = applyLocation(c, loc);
        c.setAiModel(ai.modelName());
        c.setPromptVersion(ai.promptVersion());

        CodingAi.Suggestion s = null;
        CodingAi.Request request = new CodingAi.Request(doc.getId() == null ? 0 : doc.getId(), r.getNo(), r.getCard(),
                r.getResponse(), r.getInquiry(), loc.location(), loc.areaCodes(), loc.spaceCandidate(),
                loc.uncertain(), r.isWholeW() ? 0 : r.getMarks().size(), // W의 부분 표시는 대상 수가 아니다
                rules.fqEntries(r.getCard(), loc.location(), loc.areaCodes(), loc.spaceCandidate()),
                r.getRotation(), rules.popularEntries(r.getCard(), loc.location(), loc.areaCodes()), loc.notes());
        for (int i = 0; i < ai.maxTries() && s == null; i++) {
            try {
                s = ai.suggest(request);
                meter.answered(s.aiModel(), s.promptVersion(), s.usage());
            } catch (CodingAi.AiUnavailableException e) {
                if (e instanceof CodingAi.AiQuotaExceededException quota) {
                    meter.add(quota.usage());
                }
                throw e;
            } catch (RuntimeException e) {
                if (e instanceof CodingAi.NoSuggestionException none) {
                    meter.add(none.usage());
                }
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
        code.space = s.space() && loc.spaceCandidate();
        code.dq = s.dq();
        code.determinants = new ArrayList<>(s.determinants());
        code.fq = s.fq();
        code.pair = s.pair();
        code.contents = new ArrayList<>(s.contents());
        code.popular = s.popular();
        code.specials = new ArrayList<>(s.specials());
        issues.addAll(rules.check(r.getCard(), r.getResponse(), r.getInquiry(), loc.areaCodes(), code, s.zActivity(),
                s.fqItem()));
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
        c.setConfidence(s.confidence());
        c.setUncertainFields(s.uncertainFields() == null ? new ArrayList<>() : new ArrayList<>(s.uncertainFields()));
        c.setAlternatives(s.alternatives() == null ? new ArrayList<>() : new ArrayList<>(s.alternatives().stream().map(a -> {
            ExamDocument.Alternative x = new ExamDocument.Alternative();
            x.setField(a.field());
            x.setValue(a.value());
            return x;
        }).toList()));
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
     * 둘째 경우(앞에서 본 대상을 다시 말함)는 반응의 말에 그렇게 드러날 때만 후보로 표시한다.
     * 셋째 경우(기계적 반복)는 AI와 임상심리사가 정한다.
     */
    static List<Coding> markPerseveration(List<Response> responses) {
        List<Coding> marked = new ArrayList<>();
        for (int i = 0; i < responses.size(); i++) {
            Response cur = responses.get(i);
            Coding b = cur.getCoding();
            if (b == null || b.getAiCode() == null || b.getAiCode().contains("PSV")) {
                continue;
            }
            Response prev = i == 0 ? null : responses.get(i - 1);
            if (prev != null && prev.getCoding() != null && prev.getCoding().getAiCode() != null
                    && Objects.equals(prev.getCard(), cur.getCard())
                    && sameForPerseveration(prev.getCoding(), b)) {
                addIssue(b, "특수점수: 같은 카드의 바로 앞 반응과 채점이 같습니다(PSV 후보)");
                marked.add(b);
            } else if (cur.getResponse() != null && SEEN_BEFORE.matcher(cur.getResponse()).find()) {
                addIssue(b, "특수점수: 앞에서 본 대상을 다시 말한 것 같습니다(PSV 후보)");
                marked.add(b);
            }
        }
        return marked;
    }

    /**
     * 앞 반응을 가리키는 말. 질문 단계는 검사자가 "아까 …라고 하셨는데"처럼 늘 쓰므로 보지 않는다.
     * shortcut: 정해 둔 말투만 잡는다. 놓치는 말이 쌓이면 AI가 판단하도록 프롬프트를 바꾼다.
     */
    private static final Pattern SEEN_BEFORE = Pattern.compile(
            "아까\\s*(그|본|봤|나온|나왔|말한)|또\\s*(그거|그\\s+(?!옆|위|아래|밑|뒤|앞|안|속|밖|주변)|똑같|나왔|나타났)|앞\\s*카드");

    private static void addIssue(Coding c, String issue) {
        List<String> issues = new ArrayList<>(c.getRuleIssues() == null ? List.of() : c.getRuleIssues());
        if (!issues.contains(issue)) { // 다시 분석에서 남긴 옛 부호에는 이미 있을 수 있다
            issues.add(issue);
        }
        c.setRuleIssues(issues);
    }

    /** 같은 영역(번호)을 같은 부호로 채점했는지. AI 부호에는 영역 번호가 없어 판정한 영역을 따로 비교한다 */
    static boolean sameForPerseveration(Coding prev, Coding cur) {
        return areaSet(prev).equals(areaSet(cur)) && sameForPerseveration(prev.getAiCode(), cur.getAiCode());
    }

    private static Set<String> areaSet(Coding c) {
        return c.getAreaCodes() == null ? Set.of() : new HashSet<>(c.getAreaCodes());
    }

    /** 같은 카드 반복(PSV) 비교: 특수점수와 P를 뺀 나머지 기호가 모두 같은지. 읽을 수 없는 부호면 글자 그대로 비교 */
    static boolean sameForPerseveration(String prev, String cur) {
        try {
            // 규칙 경고가 있는 부호도 기호별로 비교해야 하므로 경고를 거절하지 않는 쪽으로 읽는다
            CodeLine a = CodeLine.parseForCalculation(prev);
            CodeLine b = CodeLine.parseForCalculation(cur);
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
        if (c.getRuleIssues() != null && c.getRuleIssues().stream().anyMatch(i -> i.startsWith("흰 공간:") || i.equals(KEPT_OLD_CODE))) {
            return CHECK;
        }
        if (c.getRuleIssues() != null && c.getRuleIssues().stream().anyMatch(i -> !i.startsWith("반응영역"))) {
            return MISMATCH;
        }
        if (c.getConfidence() != null && c.getConfidence() < aiProps.lowThreshold()) {
            return LOW;
        }
        return READY;
    }

    /** [수정]: 입력한 부호를 검토하고 확정한다. */
    public ExamDocument updateCode(long examId, String responseId, String text, String reviewedWarnings) {
        return exclusive(examId, () -> {
            ExamDocument doc = editable(examId);
            Response r = find(doc, responseId);
            return confirmCode(doc, r, text, reviewedWarnings);
        });
    }

    /** [수락]: 제안된 부호를 그대로 확정한다. */
    public ExamDocument accept(long examId, String responseId, boolean areaConfirmed, String reviewedWarnings) {
        return exclusive(examId, () -> {
            ExamDocument doc = editable(examId);
            Response r = find(doc, responseId);
            Coding c = r.getCoding();
            if (c == null || c.getCode() == null) {
                throw ApiException.badRequest("제안된 부호가 없습니다. 부호를 직접 입력해 주세요.");
            }
            if (c.isLocationUncertain() && !areaConfirmed) {
                throw ApiException.badRequest("반응영역을 확인한 뒤 [영역 확인 후 확정]을 눌러 주세요.");
            }
            return confirmCode(doc, r, c.getCode(), reviewedWarnings);
        });
    }

    private ExamDocument confirmCode(ExamDocument doc, Response r, String text, String reviewedWarnings) {
        CodeLine code;
        try {
            code = CodeLine.parseForCalculation(text);
        } catch (CodeLine.CodeFormatException e) {
            throw ApiException.badRequest("올바른 기호를 입력해 주세요. " + e.getMessage());
        }
        String formatted = code.format();
        Coding c = r.getCoding() == null ? new Coding() : r.getCoding();
        var warnings = new LinkedHashSet<>(rules.confirmationWarnings(r.getCard(), code));
        if (Objects.equals(c.getCode(), formatted) && c.getRuleIssues() != null) {
            c.getRuleIssues().stream().filter(issue -> !issue.startsWith("반응영역:")).forEach(warnings::add);
        }
        if (!warnings.isEmpty()) {
            String message = String.join("\n", warnings);
            if (!message.equals(reviewedWarnings)) {
                throw new ApiException(HttpStatus.CONFLICT, "CODING_WARNINGS", message);
            }
        }
        if (code.areaCode != null) {
            c.setAreaCodes(List.of(code.areaCode));
        } else if (!Objects.equals(c.getLocation(), code.location)) {
            c.setAreaCodes(List.of());
        }
        c.setCode(formatted);
        c.setLocation(code.location);
        c.setLocationUncertain(false);
        c.setRuleIssues(List.copyOf(warnings));
        confirm(doc, r, c);
        return save(doc);
    }

    private void confirm(ExamDocument doc, Response r, Coding c) {
        c.setConfirmed(true);
        c.setStatus(DONE);
        r.setCoding(c);
        accuracyLog.record(doc, r);
    }

    /** 확정을 취소하고 다시 고칠 수 있게 한다. */
    public ExamDocument unconfirm(long examId, String responseId) {
        return exclusive(examId, () -> {
            ExamDocument doc = editable(examId);
            Response r = find(doc, responseId);
            if (r.getCoding() != null) {
                r.getCoding().setConfirmed(false);
                r.getCoding().setStatus(statusOf(r.getCoding()));
            }
            return save(doc);
        });
    }

    /** [부호 확정]: 모든 반응이 확정되어야 한다. 구조적 요약을 계산하고 SUMMARY 단계로 넘어간다. */
    public ExamDocument confirmAll(long examId) {
        return exclusive(examId, () -> confirmAllNow(examId));
    }

    private ExamDocument confirmAllNow(long examId) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.ENCODING) {
            throw ApiException.conflict("부호 검토 단계가 아닙니다.");
        }
        long left = doc.getResponses().stream()
                .filter(r -> r.getCoding() == null || !r.getCoding().isConfirmed()).count();
        if (left > 0) {
            throw ApiException.badRequest("확정하지 않은 반응이 " + left + "개 있습니다.");
        }
        // 점수가 새로 계산되므로 번호를 올려, 옛 점수를 보는 화면이 확정하거나 덮지 못하게 한다
        if (!exams.claimRecordVersion(examId, doc.getRecordVersion())) {
            throw ApiException.conflict("그사이 검사 기록이 바뀌었습니다. 새로 고친 뒤 다시 시도해 주세요.");
        }
        doc.setRecordVersion(doc.getRecordVersion() + 1);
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
        return exclusive(examId, () -> reopenNow(examId));
    }

    private ExamDocument reopenNow(long examId) {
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
