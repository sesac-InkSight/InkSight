package com.inksight.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.inksight.common.ApiException;
import com.inksight.common.GlobalExceptionHandler;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import com.inksight.score.ExamSummaryDto;
import com.inksight.score.ExamSummaryRepository;
import com.inksight.score.ScoreService;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.AbstractSet;
import java.util.Iterator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

/** PR #31 리뷰 반영분 격리 시험: 중복 생성 방지, 오류 상태 코드, 비노출. 실제 AI 서버·OpenAI는 부르지 않는다. */
class ReportPr31ReviewTest {
    private static final long ID = 42L;
    private static final long OTHER = 43L;
    private static final String SECRET = "SECRET-SUMMARY-C-001-Wo-Fo";
    private static final String BODY_SECRET = "REPORT-BODY-SECRET-8812";
    private static final String TOKEN = "internal-token-SECRET-77";
    private static final String DUP_MSG = "이미 보고서를 생성하고 있습니다. 잠시 후 다시 시도해 주세요.";
    private static final String AUTH_FAILED_MSG = "AI 서비스 연결에 문제가 발생했습니다. 관리자에게 문의해 주세요.";
    private static final String QUOTA_MSG = "AI 사용 한도를 초과했습니다. 관리자에게 문의해 주세요.";
    private static final String UNAVAILABLE_MSG = "현재 보고서 AI 서비스를 사용할 수 없습니다. 잠시 후 다시 시도하거나 관리자에게 문의해 주세요.";

    private ExamService exams;
    private ReportAi ai;
    /** DB(exam_summary) 대역: 검사 파일과 같은 요약표 값을 돌려준다(기존 시험의 전제 유지) */
    private ExamSummaryRepository summaries;
    private ReportService service;

    @BeforeEach
    void setUp() {
        exams = mock(ExamService.class);
        ai = mock(ReportAi.class);
        summaries = ReportSummaryTestSupport.repositoryOf(id -> exam(id, ExamState.SUMMARY).getSummary());
        service = new ReportService(exams, ai, summaries);
    }

    private static ExamDocument exam(long id, ExamState state) {
        ExamDocument doc = new ExamDocument();
        doc.setId(id);
        doc.setClientCode("C-001");
        doc.setExamDate("2026-12-01");
        doc.setState(state);
        doc.setResponses(new ArrayList<>());
        ExamSummaryDto s = new ExamSummaryDto();
        s.getCore().put("R", 17);
//        s.put("NOTE", SECRET);
        doc.setSummary(s);
        return doc;
    }

    private static ReportAi.Draft draft(String text) {
        Map<String, String> basis = new LinkedHashMap<>();
        basis.put("핵심 / R", "17");
        return new ReportAi.Draft(text, basis, "fake-report", "v4");
    }

    private static HttpStatus status(Throwable e) {
        assertThat(e).isInstanceOf(ApiException.class);
        return ((ApiException) e).getStatus();
    }

    // ───────────────────── 중복 생성 방지 ─────────────────────

    @Nested
    @DisplayName("보고서 중복 생성 방지")
    class Duplicate {
        private final ExecutorService pool = Executors.newFixedThreadPool(8);

        @AfterEach
        void stop() {
            pool.shutdownNow();
        }

        @Test
        @DisplayName("같은 검사 동시 요청: AI 1번, 나머지는 409(메시지에 검사 정보 없음)")
        void sameExamConcurrentOnlyOneAiCall() throws Exception {
            ExamDocument doc = exam(ID, ExamState.SUMMARY);
            when(exams.get(ID)).thenReturn(doc);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger aiCalls = new AtomicInteger();
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                aiCalls.incrementAndGet();
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
                return draft("초안");
            });

            Future<ExamDocument> first = pool.submit(() -> service.confirmSummary(ID));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            int n = 6;
            List<Future<Throwable>> dups = new ArrayList<>();
            CyclicBarrier barrier = new CyclicBarrier(n);
            for (int i = 0; i < n; i++) {
                dups.add(pool.submit(() -> {
                    barrier.await();
                    return catchThrowable(() -> service.confirmSummary(ID));
                }));
            }
            for (Future<Throwable> f : dups) {
                Throwable e = f.get(5, TimeUnit.SECONDS);
                assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT);
                assertThat(e.getMessage()).startsWith("이미 보고서를 생성하고 있습니다.")  // 정확한 문구는 duplicateMessageText
                        .doesNotContain("C-001", SECRET, String.valueOf(ID));
            }
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).getState()).isEqualTo(ExamState.REPORT);
            assertThat(aiCalls.get()).isEqualTo(1);
            verify(exams, times(1)).save(doc);
            // PR #31 추가 수정: 잠금 전 조회 1번(모든 요청) + 잠금 후 재조회 1번 + AI 응답 뒤 재조회 1번(첫 요청만)
            //  → 첫 요청 3번 + 중복 요청 n개 × 1번. 중복 요청은 잠금 뒤 재조회까지 가지 않는다.
            verify(exams, times(3 + n)).get(ID);
        }

        @Test
        @DisplayName("중복 생성 409 문구는 다른 안내 문구와 같은 띄어쓰기('시도해 주세요')")
        void duplicateMessageText() throws Exception {
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY));
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
                return draft("초안");
            });
            Future<ExamDocument> first = pool.submit(() -> service.confirmSummary(ID));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            Throwable e = catchThrowable(() -> service.confirmSummary(ID));
            release.countDown();
            first.get(5, TimeUnit.SECONDS);
            assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getMessage()).isEqualTo(DUP_MSG);
        }

        @Test
        @DisplayName("동시 시작 경쟁(배리어 20개, 50회 반복): 매번 AI 정확히 1번, 성공 1·409 나머지")
        void raceAtStart() throws Exception {
            for (int round = 0; round < 50; round++) {
                ExamService ex = mock(ExamService.class);
                ReportAi a = mock(ReportAi.class);
                ReportService svc = new ReportService(ex, a, summaries);
                ExamDocument shared = exam(ID, ExamState.SUMMARY); // 같은 객체: 첫 생성 후 REPORT가 보인다
                when(ex.get(ID)).thenReturn(shared);
                AtomicInteger calls = new AtomicInteger();
                when(a.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                    calls.incrementAndGet();
                    Thread.sleep(30);
                    return draft("초안");
                });
                int n = 8;
                CyclicBarrier barrier = new CyclicBarrier(n);
                List<Future<Throwable>> fs = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    fs.add(pool.submit(() -> {
                        barrier.await();
                        return catchThrowable(() -> svc.confirmSummary(ID));
                    }));
                }
                int ok = 0, conflict = 0;
                for (Future<Throwable> f : fs) {
                    Throwable e = f.get(10, TimeUnit.SECONDS);
                    if (e == null) ok++;
                    else if (status(e) == HttpStatus.CONFLICT) conflict++;
                }
                assertThat(calls.get()).as("round %d", round).isEqualTo(1);
                assertThat(ok).as("round %d", round).isEqualTo(1);
                assertThat(conflict).as("round %d", round).isEqualTo(n - 1);
            }
        }

        @Test
        @DisplayName("서로 다른 검사는 동시에 생성된다(두 AI 호출이 겹쳐서 진행)")
        void differentExamsInParallel() throws Exception {
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY));
            when(exams.get(OTHER)).thenReturn(exam(OTHER, ExamState.SUMMARY));
            CyclicBarrier bothInside = new CyclicBarrier(2);
            when(ai.draft(anyLong(), anyMap())).thenAnswer(inv -> {
                bothInside.await(5, TimeUnit.SECONDS); // 둘 다 AI 호출 안에 있어야 통과
                return draft("초안 " + inv.getArgument(0));
            });

            Future<ExamDocument> a = pool.submit(() -> service.confirmSummary(ID));
            Future<ExamDocument> b = pool.submit(() -> service.confirmSummary(OTHER));

            assertThat(a.get(10, TimeUnit.SECONDS).getState()).isEqualTo(ExamState.REPORT);
            assertThat(b.get(10, TimeUnit.SECONDS).getState()).isEqualTo(ExamState.REPORT);
            verify(ai, times(2)).draft(anyLong(), anyMap());
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource({"RUNTIME", "API_503", "API_502"})
        @DisplayName("생성 실패 후 다시 요청 가능, 실패 동안 SUMMARY·미확정·보고서 없음·저장 없음")
        void retryAfterFailure(String kind) {
            ExamDocument doc = exam(ID, ExamState.SUMMARY);
            when(exams.get(ID)).thenReturn(doc);
            RuntimeException err = switch (kind) {
                case "RUNTIME" -> new IllegalStateException("x " + SECRET);
                case "API_503" -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "보고서 AI 서버와 통신하지 못했습니다.");
                default -> new ApiException(HttpStatus.BAD_GATEWAY, "보고서 AI 서버가 오류를 반환했습니다.");
            };
            when(ai.draft(eq(ID), anyMap())).thenThrow(err).thenReturn(draft("두 번째 초안"));

            Throwable e = catchThrowable(() -> service.confirmSummary(ID));
            assertThat(status(e)).isIn(HttpStatus.SERVICE_UNAVAILABLE, HttpStatus.BAD_GATEWAY);
            assertThat(e.getMessage()).doesNotContain(SECRET);
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            assertThat(doc.getSummary().isConfirmed()).isFalse();
            assertThat(doc.getReport()).isNull();
            verify(exams, never()).save(any());

            ExamDocument done = service.confirmSummary(ID);
            assertThat(done.getState()).isEqualTo(ExamState.REPORT);
            assertThat(done.getReport().getText()).isEqualTo("두 번째 초안");
        }

        @Test
        @DisplayName("검사 없음(404)·상태 충돌(409) 뒤에도 잠금이 풀린다")
        void lockReleasedOnEarlyErrors() {
            // PR #31 추가 수정: 요청마다 잠금 전 조회 + 잠금 후 재조회(404는 잠금 전에서 끝), 성공한 요청은 AI 뒤에 한 번 더
            when(exams.get(ID)).thenThrow(ApiException.notFound("검사를 찾을 수 없습니다."))
                    .thenReturn(exam(ID, ExamState.ENCODING), exam(ID, ExamState.ENCODING))
                    .thenReturn(exam(ID, ExamState.SUMMARY), exam(ID, ExamState.SUMMARY));
            when(ai.draft(eq(ID), anyMap())).thenReturn(draft("초안"));

            assertThat(status(catchThrowable(() -> service.confirmSummary(ID)))).isEqualTo(HttpStatus.NOT_FOUND);
            Throwable c = catchThrowable(() -> service.confirmSummary(ID));
            assertThat(status(c)).isEqualTo(HttpStatus.CONFLICT);
            assertThat(c.getMessage()).isEqualTo("구조적 요약 단계가 아닙니다.");
            assertThat(service.confirmSummary(ID).getState()).isEqualTo(ExamState.REPORT);
            verify(exams, times(6)).get(ID);
            verify(ai, times(1)).draft(eq(ID), anyMap());
        }

        @Test
        @DisplayName("잠금 후 재조회에서 404가 나도 잠금이 풀린다")
        void lockReleasedWhenRereadFails() {
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY))
                    .thenThrow(ApiException.notFound("검사를 찾을 수 없습니다."))
                    .thenReturn(exam(ID, ExamState.SUMMARY));
            when(ai.draft(eq(ID), anyMap())).thenReturn(draft("초안"));
            assertThat(status(catchThrowable(() -> service.confirmSummary(ID)))).isEqualTo(HttpStatus.NOT_FOUND);
            verify(ai, never()).draft(anyLong(), anyMap());
            assertThat(service.confirmSummary(ID).getState()).isEqualTo(ExamState.REPORT);
        }

        @Test
        @DisplayName("생성 중인 검사가 있어도 다른(없는) 검사 요청은 404 — 다른 검사의 생성 상태가 드러나지 않는다")
        void otherExamDoesNotSeeGeneratingState() throws Exception {
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY));
            when(exams.get(999L)).thenThrow(ApiException.notFound("검사를 찾을 수 없습니다."));
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
                return draft("초안");
            });
            Future<ExamDocument> first = pool.submit(() -> service.confirmSummary(ID));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            Throwable e = catchThrowable(() -> service.confirmSummary(999L));
            assertThat(status(e)).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(e.getMessage()).doesNotContain("생성", String.valueOf(ID));
            release.countDown();
            first.get(5, TimeUnit.SECONDS);
        }
    }

    // ───────────────────── ServerReportAi 오류 상태 ─────────────────────

    @Nested
    @DisplayName("ServerReportAi → ReportService 오류 상태 코드(모의 AI 서버)")
    class ServerErrors {
        private MockRestServiceServer aiServer;
        private Logger aiLog;
        private Logger svcLog;
        private ListAppender<ILoggingEvent> appender;

        @BeforeEach
        void useServer() {
            RestClient.Builder b = RestClient.builder().baseUrl("http://ai")
                    .defaultHeader("X-Internal-Token", TOKEN);
            aiServer = MockRestServiceServer.bindTo(b).build();
            service = new ReportService(exams, new ServerReportAi(b.build()), summaries);
            appender = new ListAppender<>();
            appender.start();
            aiLog = (Logger) LoggerFactory.getLogger(ServerReportAi.class);
            svcLog = (Logger) LoggerFactory.getLogger(ReportService.class);
            aiLog.addAppender(appender);
            svcLog.addAppender(appender);
        }

        @AfterEach
        void detach() {
            aiLog.detachAppender(appender);
            svcLog.detachAppender(appender);
        }

        private void assertNoLeak(Throwable e) {
            assertThat(e.getMessage()).doesNotContain(SECRET, BODY_SECRET, TOKEN, "sk-");
            for (ILoggingEvent ev : appender.list) {
                assertThat(ev.getFormattedMessage()).doesNotContain(SECRET, BODY_SECRET, TOKEN, "sk-");
                assertThat(ev.getThrowableProxy()).isNull();
            }
        }

        @ParameterizedTest(name = "Python {0} {1} → Spring {2} {3}")
        @CsvSource({
                "401, UNAUTHORIZED, 503, AI_SERVER_AUTH_FAILED",
                "503, QUOTA_EXCEEDED, 503, QUOTA_EXCEEDED",
                "503, LLM_CALL_FAILED, 503, ",
                "429, RATE, 503, ",
                "502, LLM_CALL_FAILED, 502, ",
                "502, OUTPUT_CHECK_FAILED, 502, ",
                "422, INVALID_SUMMARY, 502, ",
                "500, INTERNAL, 502, ",
        })
        void pythonStatusMapping(int py, String code, int expected, String springCode) {
            ExamDocument doc = exam(ID, ExamState.SUMMARY);
            when(exams.get(ID)).thenReturn(doc);
            String body = "{\"error\":{\"code\":\"" + code + "\",\"message\":\"sk-live-key " + BODY_SECRET + " " + SECRET + "\"}}";
            aiServer.expect(requestTo("http://ai/internal/reports/draft"))
                    .andRespond(withStatus(HttpStatus.valueOf(py)).contentType(MediaType.APPLICATION_JSON).body(body));

            Throwable e = catchThrowable(() -> service.confirmSummary(ID));

            assertThat(status(e).value()).isEqualTo(expected);
            assertThat(((ApiException) e).getCode()).isEqualTo(springCode);
            if (py == 401) {
                // PR #31 추가 수정: 사용자에게는 관리자 문의만, 설정 안내는 로그에만
                assertThat(e.getMessage()).isEqualTo(AUTH_FAILED_MSG).doesNotContain(TOKEN, "AI_SERVER_TOKEN");
                assertThat(appender.list).anySatisfy(ev -> assertThat(ev.getFormattedMessage()).contains("AI_SERVER_TOKEN"));
            }
            if ("QUOTA_EXCEEDED".equals(springCode)) {
                assertThat(e.getMessage()).isEqualTo(QUOTA_MSG);
            }
            if (expected == 503 && springCode == null) {
                assertThat(e.getMessage()).isEqualTo(UNAVAILABLE_MSG);
            }
            assertNoLeak(e);
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            assertThat(doc.getReport()).isNull();
            verify(exams, never()).save(any());
            aiServer.verify(); // 정확히 1번 요청(재시도 없음)
        }

        @Test
        @DisplayName("Spring은 AI 서버 503(QUOTA)에 재시도하지 않는다(요청 1번)")
        void quotaNotRetriedBySpring() {
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY));
            aiServer.expect(org.springframework.test.web.client.ExpectedCount.once(),
                            requestTo("http://ai/internal/reports/draft"))
                    .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.APPLICATION_JSON)
                            .body("{\"error\":{\"code\":\"QUOTA_EXCEEDED\",\"message\":\"x\"}}"));
            Throwable e = catchThrowable(() -> service.confirmSummary(ID));
            assertThat(status(e)).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(((ApiException) e).getCode()).isEqualTo("QUOTA_EXCEEDED");
            aiServer.verify();
        }

        @ParameterizedTest(name = "AI 서버 503 본문 [{0}] → 일반 503, 코드 없음, 미노출")
        @CsvSource(delimiter = '|', value = {
                "EMPTY|",
                "BAD_JSON|{\"error\":{\"code\":\"QUOTA_EXCEEDED\" SECRET-SUMMARY-C-001-Wo-Fo",
                "OTHER_CODE|{\"error\":{\"code\":\"LLM_CALL_FAILED\",\"message\":\"internal-token-SECRET-77\"}}",
                "PLAIN|Service Unavailable REPORT-BODY-SECRET-8812",
        })
        void generic503NoCode(String kind, String body) {
            ExamDocument doc = exam(ID, ExamState.SUMMARY);
            when(exams.get(ID)).thenReturn(doc);
            var resp = withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                    .contentType(kind.equals("PLAIN") ? MediaType.TEXT_PLAIN : MediaType.APPLICATION_JSON);
            if (body != null) {
                resp = resp.body(body);
            }
            aiServer.expect(requestTo("http://ai/internal/reports/draft")).andRespond(resp);
            Throwable e = catchThrowable(() -> service.confirmSummary(ID));
            assertThat(status(e)).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(((ApiException) e).getCode()).isNull();
            assertThat(e.getMessage()).isEqualTo(UNAVAILABLE_MSG);
            assertNoLeak(e);
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            verify(exams, never()).save(any());
            aiServer.verify();
        }

        @Test
        @DisplayName("응답 검증 실패(근거 점수 중복) → 502, 본문 미노출")
        void invalidReply502() {
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY));
            String v = "{\"section\":\"A\",\"scores\":[{\"name\":\"R\",\"value\":17}]}";
            aiServer.expect(requestTo("http://ai/internal/reports/draft")).andRespond(withSuccess(
                    "{\"content\":\"" + BODY_SECRET + "\",\"model\":\"m\",\"promptVersion\":\"v4\",\"evidenceScores\":[" + v + "," + v + "]}",
                    MediaType.APPLICATION_JSON));
            Throwable e = catchThrowable(() -> service.confirmSummary(ID));
            assertThat(status(e)).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertNoLeak(e);
        }

        @Test
        @DisplayName("근거 점수 이름·값·자료형이 유지되어 저장된다")
        void evidenceKept() {
            ExamDocument doc = exam(ID, ExamState.SUMMARY);
            when(exams.get(ID)).thenReturn(doc);
            aiServer.expect(requestTo("http://ai/internal/reports/draft")).andRespond(withSuccess(
                    "{\"content\":\"초안\",\"model\":\"m\",\"promptVersion\":\"v4\",\"evidenceScores\":"
                            + "[{\"section\":\"A\",\"scores\":[{\"name\":\"R\",\"value\":17},{\"name\":\"L\",\"value\":0.5},"
                            + "{\"name\":\"CDI\",\"value\":false},{\"name\":\"EB\",\"value\":\"3:2\"},{\"name\":\"X\",\"value\":null}]}]}",
                    MediaType.APPLICATION_JSON));
            service.confirmSummary(ID);
            assertThat(doc.getReport().getBasis()).containsExactly(
                    Map.entry("A / R", "17"), Map.entry("A / L", "0.5"), Map.entry("A / CDI", "false"),
                    Map.entry("A / EB", "3:2"), Map.entry("A / X", "null"));
            assertThat(doc.getReport().getPromptVersion()).isEqualTo("v4");
        }
    }

    @Nested
    @DisplayName("실제 소켓: 연결 실패·응답 시간 초과 → 503")
    class RealSocket {
        private ServerReportAi aiAt(String url, Duration readTimeout) {
            JdkClientHttpRequestFactory f = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(2)).build());
            f.setReadTimeout(readTimeout);
            return new ServerReportAi(RestClient.builder().baseUrl(url).requestFactory(f).build());
        }

        @Test
        @DisplayName("연결 거부 → 503 '통신하지 못했습니다'")
        void connectionRefused() throws Exception {
            int port;
            try (ServerSocket s = new ServerSocket(0)) {
                port = s.getLocalPort();
            }
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY));
            service = new ReportService(exams, aiAt("http://127.0.0.1:" + port, Duration.ofSeconds(2)), summaries);
            Throwable e = catchThrowable(() -> service.confirmSummary(ID));
            assertThat(status(e)).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(e.getMessage()).isEqualTo("보고서 AI 서버와 통신하지 못했습니다.");
        }

        @Test
        @DisplayName("응답 없음(읽기 시간 초과) → 503 '응답 시간이 초과'")
        void readTimeout() throws Exception {
            try (ServerSocket s = new ServerSocket()) {
                s.bind(new InetSocketAddress("127.0.0.1", 0));
                List<Socket> held = new ArrayList<>();
                Thread acceptor = new Thread(() -> {
                    try {
                        held.add(s.accept()); // 받기만 하고 응답하지 않는다
                    } catch (Exception ignored) {
                    }
                });
                acceptor.start();
                when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY));
                service = new ReportService(exams, aiAt("http://127.0.0.1:" + s.getLocalPort(), Duration.ofMillis(700)), summaries);
                long t = System.nanoTime();
                Throwable e = catchThrowable(() -> service.confirmSummary(ID));
                assertThat(status(e)).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                assertThat(e.getMessage()).isEqualTo("보고서 AI 서버 응답 시간이 초과되었습니다.");
                assertThat(Duration.ofNanos(System.nanoTime() - t)).isLessThan(Duration.ofSeconds(5));
                for (Socket h : held) h.close();
            }
        }
    }

    // ───────────────────── HTTP 계층(MockMvc + 공통 오류 처리기) ─────────────────────

    @Nested
    @DisplayName("HTTP 응답: 상태 코드와 본문 비노출")
    class Http {
        private MockMvc mvc;

        @BeforeEach
        void mvc() {
            mvc = MockMvcBuilders.standaloneSetup(new ReportController(service, mock(ScoreService.class), mock(DocxExporter.class), mock(HwpxExporter.class)))
                    .setControllerAdvice(new GlobalExceptionHandler()).build();
        }

        @ParameterizedTest(name = "{0} → {1}")
        @CsvSource({"SVC_UNAVAILABLE, 503", "BAD_GATEWAY, 502", "RUNTIME, 503", "STATE, 409"})
        void statusOverHttp(String kind, int expected) throws Exception {
            ExamDocument doc = exam(ID, kind.equals("STATE") ? ExamState.REPORT : ExamState.SUMMARY);
            when(exams.get(ID)).thenReturn(doc);
            switch (kind) {
                case "SVC_UNAVAILABLE" -> when(ai.draft(eq(ID), anyMap()))
                        .thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "보고서 AI 서버와 통신하지 못했습니다."));
                case "BAD_GATEWAY" -> when(ai.draft(eq(ID), anyMap()))
                        .thenThrow(new ApiException(HttpStatus.BAD_GATEWAY, "보고서 AI 서버가 오류를 반환했습니다."));
                case "RUNTIME" -> when(ai.draft(eq(ID), anyMap())).thenThrow(new IllegalStateException(SECRET + TOKEN));
                default -> { }
            }
            MvcResult r = mvc.perform(post("/api/exams/{id}/summary/confirm", ID)).andReturn();
            String body = r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(r.getResponse().getStatus()).isEqualTo(expected);
            assertThat(body).doesNotContain(SECRET, TOKEN, BODY_SECRET, "Exception", "at com.");
        }

        @ParameterizedTest(name = "AI 서버 {0} → HTTP {2}, code={3}")
        @CsvSource(delimiter = '|', value = {
                "401|{\"message\":\"인증이 필요합니다.\"}|503|AI_SERVER_AUTH_FAILED",
                "503|{\"error\":{\"code\":\"QUOTA_EXCEEDED\",\"message\":\"m\"}}|503|QUOTA_EXCEEDED",
                "503|{\"error\":{\"code\":\"LLM_CALL_FAILED\"}}|503|",
                "503|{broken|503|",
                "503||503|",
                "502|{\"error\":{\"code\":\"OUTPUT_CHECK_FAILED\"}}|502|",
        })
        void errorCodeOverHttp(int py, String pyBody, int expected, String code) throws Exception {
            RestClient.Builder b = RestClient.builder().baseUrl("http://ai").defaultHeader("X-Internal-Token", TOKEN);
            MockRestServiceServer aiServer = MockRestServiceServer.bindTo(b).build();
            ReportService real = new ReportService(exams, new ServerReportAi(b.build()), summaries);
            MockMvc m = MockMvcBuilders.standaloneSetup(new ReportController(real, mock(ScoreService.class), mock(DocxExporter.class), mock(HwpxExporter.class)))
                    .setControllerAdvice(new GlobalExceptionHandler()).build();
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY));
            var resp = withStatus(HttpStatus.valueOf(py)).contentType(MediaType.APPLICATION_JSON);
            if (pyBody != null) {
                resp = resp.body(pyBody);
            }
            aiServer.expect(requestTo("http://ai/internal/reports/draft")).andRespond(resp);

            MvcResult r = m.perform(post("/api/exams/{id}/summary/confirm", ID)).andReturn();
            String body = r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(r.getResponse().getStatus()).isEqualTo(expected);
            JsonNode json = JsonMapper.builder().build().readTree(body);
            if (code == null) {
                assertThat(json.path("code").isMissingNode() || json.path("code").isNull()).as(body).isTrue();
            } else {
                assertThat(json.path("code").asString()).isEqualTo(code);
            }
            String expectedMsg = switch (code == null ? (expected == 503 ? "U" : "G") : code) {
                case "AI_SERVER_AUTH_FAILED" -> AUTH_FAILED_MSG;
                case "QUOTA_EXCEEDED" -> QUOTA_MSG;
                case "U" -> UNAVAILABLE_MSG;
                default -> "보고서 AI 서버가 오류를 반환했습니다.";
            };
            assertThat(json.path("message").asString()).isEqualTo(expectedMsg);
            assertThat(json.path("status").intValue()).isEqualTo(expected);
            assertThat(body).doesNotContain(SECRET, TOKEN, "AI_SERVER_TOKEN", "Exception", "at com.");
            aiServer.verify();
        }

        @Test
        @DisplayName("동시 중복 요청 → HTTP 409")
        void duplicateIs409() throws Exception {
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY));
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
                return draft("초안");
            });
            ExecutorService one = Executors.newSingleThreadExecutor();
            try {
                Future<MvcResult> first = one.submit(() -> mvc.perform(post("/api/exams/{id}/summary/confirm", ID)).andReturn());
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                MvcResult dup = mvc.perform(post("/api/exams/{id}/summary/confirm", ID)).andReturn();
                assertThat(dup.getResponse().getStatus()).isEqualTo(409);
                release.countDown();
                assertThat(first.get(5, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
            } finally {
                one.shutdownNow();
            }
        }
    }

    // ───────────────────── PR #31 추가 수정: 잠금 전 조회·잠금 후 재조회 ─────────────────────

    /** generatingExamIds 자리에 넣어 add/remove 호출을 기록하는 집합 */
    static final class RecordingSet extends AbstractSet<Long> {
        final Set<Long> inner = ConcurrentHashMap.newKeySet();
        final List<String> events;

        RecordingSet(List<String> events) {
            this.events = events;
        }

        @Override
        public boolean add(Long id) {
            boolean ok = inner.add(id);
            events.add("lock.add(" + id + ")=" + ok);
            return ok;
        }

        @Override
        public boolean remove(Object id) {
            events.add("lock.remove(" + id + ")");
            return inner.remove(id);
        }

        @Override
        public boolean contains(Object o) {
            return inner.contains(o);
        }

        @Override
        public Iterator<Long> iterator() {
            return inner.iterator();
        }

        @Override
        public int size() {
            return inner.size();
        }
    }

    private static RecordingSet installRecordingLock(ReportService svc, List<String> events) throws Exception {
        java.lang.reflect.Field f = ReportService.class.getDeclaredField("generatingExamIds");
        f.setAccessible(true);
        RecordingSet rs = new RecordingSet(events);
        f.set(svc, rs);
        return rs;
    }

    @Nested
    @DisplayName("PR #31 추가 수정: 잠금 전 검사 조회와 잠금 후 최신 상태 재조회")
    class PreLockRead {
        private final ExecutorService pool = Executors.newFixedThreadPool(4);
        private final List<String> events = Collections.synchronizedList(new ArrayList<>());
        private RecordingSet lock;

        @BeforeEach
        void install() throws Exception {
            lock = installRecordingLock(service, events);
        }

        @AfterEach
        void stop() {
            pool.shutdownNow();
        }

        @ParameterizedTest(name = "잠금 전 조회 {0} → AI 호출·잠금 없음")
        @CsvSource({"404", "403"})
        void preLockReadFailureTakesNoLockAndNoAi(int code) {
            ApiException err = code == 404
                    ? ApiException.notFound("검사를 찾을 수 없습니다.")
                    : new ApiException(HttpStatus.FORBIDDEN, "접근 권한이 없습니다.");
            when(exams.get(ID)).thenThrow(err);

            Throwable e = catchThrowable(() -> service.confirmSummary(ID));

            assertThat(status(e).value()).isEqualTo(code);
            assertThat(events).as("잠금 획득·해제 시도 없음").isEmpty();
            assertThat(lock.inner).isEmpty();
            verify(exams, times(1)).get(ID);
            verify(ai, never()).draft(anyLong(), anyMap());
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("조회 → 잠금 → 재조회 → AI 순서, AI에는 재조회한 최신 문서의 요약이 간다")
        void rereadsLatestAfterLock() {
            ExamDocument stale = exam(ID, ExamState.SUMMARY);
            stale.getSummary().getCore().put("R", 1);
            ExamDocument fresh = exam(ID, ExamState.SUMMARY);
            fresh.getSummary().getCore().put("R", 99);
            fresh.getSummary().getCore().put("L", 0.7);
            AtomicInteger reads = new AtomicInteger();
            when(exams.get(ID)).thenAnswer(inv -> {
                events.add("get#" + reads.incrementAndGet());
                return reads.get() == 1 ? stale : fresh;
            });
            // 요약표 연동 이후 AI 입력의 기준은 DB(exam_summary)다. DB도 최신 값(R=99, L=0.7)을 갖고 있고,
            // 잠금·재조회 뒤에 읽어야 한다.
            when(summaries.findByExamId(ID)).thenAnswer(inv -> {
                events.add("summary.find");
                return ReportSummaryTestSupport.entityOf(ID, fresh.getSummary());
            });
            AtomicReference<Map<String, Object>> sent = new AtomicReference<>();
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                events.add("ai.draft");
                sent.set(new LinkedHashMap<>(inv.getArgument(1)));
                return draft("초안");
            });

            ExamDocument out = service.confirmSummary(ID);

            assertThat(events).containsExactly("get#1", "lock.add(42)=true", "get#2", "summary.find", "ai.draft",
                    "get#3", "summary.find", "lock.remove(42)");
            assertThat((Map<String, Object>)sent.get().get("core")).containsEntry("R", 99).containsEntry("L", 0.7);
            assertThat(out).isSameAs(fresh);
            verify(exams, times(1)).save(fresh);
            verify(exams, never()).save(stale);
            assertThat(stale.getReport()).isNull();
            assertThat(lock.inner).isEmpty();
        }

        @Test
        @DisplayName("잠금 전 조회 뒤 상태가 REPORT로 바뀌었으면 409, AI 호출·저장 없음, 잠금 해제")
        void stateChangedToReportBetweenReads() {
            ExamDocument done = exam(ID, ExamState.REPORT);
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY)).thenReturn(done);

            Throwable e = catchThrowable(() -> service.confirmSummary(ID));

            assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getMessage()).isEqualTo("구조적 요약 단계가 아닙니다.");
            verify(ai, never()).draft(anyLong(), anyMap());
            verify(exams, never()).save(any());
            verify(exams, times(2)).get(ID);
            assertThat(events).containsExactly("lock.add(42)=true", "lock.remove(42)");
        }

        @Test
        @DisplayName("요약이 사라졌으면(재조회 summary=null) 409, AI 호출 없음")
        void summaryGoneBetweenReads() {
            ExamDocument noSummary = exam(ID, ExamState.SUMMARY);
            noSummary.setSummary(null);
            when(exams.get(ID)).thenReturn(exam(ID, ExamState.SUMMARY)).thenReturn(noSummary);
            assertThat(status(catchThrowable(() -> service.confirmSummary(ID)))).isEqualTo(HttpStatus.CONFLICT);
            verify(ai, never()).draft(anyLong(), anyMap());
        }

        @Test
        @DisplayName("실제 경쟁: B가 SUMMARY를 본 뒤 A가 REPORT로 끝내면, B는 잠금 후 재조회에서 409(중복 AI 호출 없음)")
        void staleFirstReadDoesNotCauseSecondAiCall() throws Exception {
            // 저장소 흉내: 상태를 하나 두고 get은 매번 새 문서를 만든다(실제 ExamService처럼 복사본)
            AtomicReference<ExamState> db = new AtomicReference<>(ExamState.SUMMARY);
            CountDownLatch bReadOnce = new CountDownLatch(1);
            CountDownLatch aFinished = new CountDownLatch(1);
            AtomicInteger bReads = new AtomicInteger();
            when(exams.get(ID)).thenAnswer(inv -> {
                ExamDocument d = exam(ID, db.get());
                if (Thread.currentThread().getName().equals("B") && bReads.incrementAndGet() == 1) {
                    bReadOnce.countDown();
                    assertThat(aFinished.await(10, TimeUnit.SECONDS)).isTrue(); // B는 SUMMARY를 들고 A가 끝날 때까지 대기
                }
                return d;
            });
            org.mockito.Mockito.doAnswer(inv -> {
                db.set(((ExamDocument) inv.getArgument(0)).getState());
                return null;
            }).when(exams).save(any());
            AtomicInteger aiCalls = new AtomicInteger();
            CountDownLatch aiEntered = new CountDownLatch(1);
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                aiCalls.incrementAndGet();
                aiEntered.countDown();
                assertThat(bReadOnce.await(10, TimeUnit.SECONDS)).isTrue(); // B가 잠금 전 조회(SUMMARY)를 마친 뒤 A가 끝난다
                return draft("A 초안");
            });

            Thread a = new Thread(() -> {
                try {
                    service.confirmSummary(ID);
                } finally {
                    aFinished.countDown();
                }
            }, "A");
            AtomicReference<Throwable> bErr = new AtomicReference<>();
            Thread b = new Thread(() -> bErr.set(catchThrowable(() -> service.confirmSummary(ID))), "B");
            a.start();
            assertThat(aiEntered.await(5, TimeUnit.SECONDS)).isTrue();
            b.start();
            a.join(10_000);
            b.join(10_000);

            assertThat(aiCalls.get()).as("AI는 A의 1번만").isEqualTo(1);
            assertThat(db.get()).isEqualTo(ExamState.REPORT);
            assertThat(status(bErr.get())).isEqualTo(HttpStatus.CONFLICT);
            assertThat(bErr.get().getMessage()).isEqualTo("구조적 요약 단계가 아닙니다.");
            verify(exams, times(1)).save(any());
            assertThat(lock.inner).isEmpty();
        }

        @ParameterizedTest(name = "생성 중에 접근 권한 없는 요청 {0} → {0}(409 아님), 생성 상태 미노출")
        @CsvSource({"403", "404"})
        void accessErrorBeatsDuplicate(int code) throws Exception {
            ExamDocument doc = exam(ID, ExamState.SUMMARY);
            when(exams.get(ID)).thenAnswer(inv -> {
                if (Thread.currentThread().getName().startsWith("intruder")) {
                    throw code == 403 ? new ApiException(HttpStatus.FORBIDDEN, "접근 권한이 없습니다.")
                            : ApiException.notFound("검사를 찾을 수 없습니다.");
                }
                return doc;
            });
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
                return draft("초안");
            });
            Future<ExamDocument> owner = pool.submit(() -> service.confirmSummary(ID));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(lock.inner).containsExactly(ID); // 생성 중(잠금 보유)

            AtomicReference<Throwable> err = new AtomicReference<>();
            Thread t = new Thread(() -> err.set(catchThrowable(() -> service.confirmSummary(ID))), "intruder-" + code);
            t.start();
            t.join(5_000);

            assertThat(status(err.get()).value()).isEqualTo(code);
            assertThat(err.get().getMessage()).doesNotContain("생성", "이미", String.valueOf(ID), "C-001");
            assertThat(lock.inner).containsExactly(ID); // 침입 요청이 남의 잠금을 풀지 않는다
            release.countDown();
            assertThat(owner.get(5, TimeUnit.SECONDS).getState()).isEqualTo(ExamState.REPORT);
            verify(ai, times(1)).draft(eq(ID), anyMap());
            assertThat(lock.inner).isEmpty();
        }

        @Test
        @DisplayName("HTTP: 생성 중 접근 권한 없는 요청은 403(409 아님)")
        void accessErrorBeatsDuplicateOverHttp() throws Exception {
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new ReportController(service, mock(ScoreService.class), mock(DocxExporter.class), mock(HwpxExporter.class)))
                    .setControllerAdvice(new GlobalExceptionHandler()).build();
            ExamDocument doc = exam(ID, ExamState.SUMMARY);
            when(exams.get(ID)).thenAnswer(inv -> {
                if (Thread.currentThread().getName().startsWith("intruder")) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "접근 권한이 없습니다.");
                }
                return doc;
            });
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
                return draft("초안");
            });
            Future<MvcResult> first = pool.submit(() -> mvc.perform(post("/api/exams/{id}/summary/confirm", ID)).andReturn());
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            AtomicReference<MvcResult> got = new AtomicReference<>();
            AtomicReference<Throwable> err = new AtomicReference<>();
            Thread t = new Thread(() -> {
                try {
                    got.set(mvc.perform(post("/api/exams/{id}/summary/confirm", ID)).andReturn());
                } catch (Throwable x) {
                    err.set(x);
                }
            }, "intruder-http");
            t.start();
            t.join(5_000);
            assertThat(err.get()).isNull();
            assertThat(got.get().getResponse().getStatus()).isEqualTo(403);
            assertThat(got.get().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                    .doesNotContain("이미 보고서를 생성");
            // 같은 사용자의 중복 요청은 여전히 409
            MvcResult dup = mvc.perform(post("/api/exams/{id}/summary/confirm", ID)).andReturn();
            assertThat(dup.getResponse().getStatus()).isEqualTo(409);
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
        }
    }
}
