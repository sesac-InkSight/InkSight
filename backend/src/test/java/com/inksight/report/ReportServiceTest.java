package com.inksight.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import com.inksight.exam.ExamStorage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.inksight.score.ExamSummaryDto;
import com.inksight.score.ExamSummaryRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * 보고서 단계(초안 생성·저장·확정·다시 열기·요약표로 돌아가기) 상태 전이와 데이터 보존.
 * ExamService·ReportAi는 Mockito로 대신한다. 실제 DB·검사 파일·AI 서버를 쓰지 않는다.
 */
class ReportServiceTest {
    private static final long ID = 42L;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ExamService exams;
    private ReportAi ai;
    /** DB(exam_summary) 대역: 검사 파일과 같은 요약표 값을 돌려준다(기존 시험의 전제 유지) */
    private ExamSummaryRepository summaries;
    private ReportService service;

    @BeforeEach
    void setUp() {
        exams = mock(ExamService.class);
        when(exams.getForReportUpdate(ID)).thenAnswer(inv -> exams.get(ID)); // #187: 저장·확정은 잠근 뒤 같은 검사를 읽는다
        ai = mock(ReportAi.class);
        summaries = ReportSummaryTestSupport.repositoryOf(id -> exam(ExamState.SUMMARY).getSummary());
        service = new ReportService(exams, ai, summaries);
    }

    // ───────────────────────── 시험 데이터 ─────────────────────────

    /** 부호화·요약표가 끝난 검사. state만 바꿔 쓴다 */
    private static ExamDocument exam(ExamState state) {
        ExamDocument doc = new ExamDocument();
        doc.setId(ID);
        doc.setClientCode("C-001");
        doc.setExamDate("2026-12-01");
        doc.setState(state);
        doc.setResponses(new ArrayList<>(List.of(response("r1", 1, "I", "Wo Fo A P 1.0"),
                response("r2", 2, "II", "D+ Mao (2) H P 3.0"))));

        ExamSummaryDto s = new ExamSummaryDto();
        s.getCore().put("R", 17);
        s.getCore().put("L", 0.55);
        s.getMediation().put("XA%", 0.8);
        s.getAffect().put("FC:CF+C", "2:3");
        s.getSpecialIndices().put("CDI", """
        {"score":0, "positive":false, "met":[]}""");
        s.getCore().put("L", 1.2);           // 임상심리사가 고친 값
        s.getAffect().put("FC:CF+C", "1:4");
        s.setNote("Lambda 수기 확인");
        doc.setSummary(s);
        return doc;
    }

    private static ExamDocument.Response response(String id, int no, String card, String code) {
        ExamDocument.Response r = new ExamDocument.Response();
        r.setId(id);
        r.setNo(no);
        r.setCard(card);
        r.setResponse("반응 " + no);
        r.setInquiry("질문 " + no);
        ExamDocument.Coding c = new ExamDocument.Coding();
        c.setAiCode(code);
        c.setCode(code);
        c.setConfirmed(true);
        c.setAiModel("gpt-6.1-terra");
        c.setPromptVersion("4");
        c.setConfidence(0.9);
        r.setCoding(c);
        return r;
    }

    private static ExamDocument.Report report(String text, boolean confirmed) {
        ExamDocument.Report r = new ExamDocument.Report();
        r.setAiDraft("AI 초안");
        r.setText(text);
        r.getBasis().put("핵심 / R", "17");
        r.setAiModel("gpt-6.1-terra");
        r.setConfirmed(confirmed);
        return r;
    }

    private static ExamDocument withReport(ExamState state, boolean confirmed) {
        ExamDocument doc = exam(state);
        doc.getSummary().setConfirmed(true);
        doc.setReport(report("고친 보고서", confirmed));
        return doc;
    }

    private static ReportAi.Draft draft() {
        Map<String, String> basis = new LinkedHashMap<>();
        basis.put("핵심 영역 / R", "17");
        basis.put("핵심 영역 / L", "1.2");
        return new ReportAi.Draft("AI가 쓴 초안 문단", basis, "gpt-6.1-terra", "report-v4");
    }

    /** 깊은 복사(비교 기준). ExamDocument는 @Data라 equals가 내용 비교다 */
    private static ExamDocument copy(ExamDocument doc) {
        return JSON.readValue(JSON.writeValueAsString(doc), ExamDocument.class);
    }

    private void given(ExamDocument doc) {
        when(exams.get(ID)).thenReturn(doc);
    }

    private static void assertConflict(Throwable e) {
        assertThat(e).isInstanceOf(ApiException.class);
        assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.CONFLICT);
    }

    /** PR #31: AI 호출 실패(일반 RuntimeException)는 503 */
    private static void assertUnavailable(Throwable e) {
        assertThat(e).isInstanceOf(ApiException.class);
        assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    /** PR #31: AI 서버 응답 검증 실패는 502 */
    private static void assertBadGateway(Throwable e) {
        assertThat(e).isInstanceOf(ApiException.class);
        assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    // ───────────────────────── 초안 생성 ─────────────────────────

    @Nested
    @DisplayName("점수 확정 → 보고서 초안 생성(confirmSummary)")
    class ConfirmSummary {

        @Test
        @DisplayName("성공: SUMMARY → REPORT, 초안·근거·모델명을 보고서에 담아 한 번 저장한다")
        void createsDraftAndSaves() {
            ExamDocument doc = exam(ExamState.SUMMARY);
            doc.getSummary().setOverridden(List.of("core.L"));
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenReturn(draft());

            ExamDocument result = service.confirmSummary(ID);

            assertThat(result).isSameAs(doc);
            assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
            assertThat(doc.getSummary().isConfirmed()).isTrue();
            assertThat(doc.getSummary().getOverridden()).containsExactly("core.L");
            ExamDocument.Report r = doc.getReport();
            assertThat(r.getAiDraft()).isEqualTo("AI가 쓴 초안 문단");
            assertThat(r.getText()).isEqualTo("AI가 쓴 초안 문단");
            assertThat(r.getBasis()).containsExactly(entry("핵심 영역 / R", "17"), entry("핵심 영역 / L", "1.2"));
            assertThat(r.getAiModel()).isEqualTo("gpt-6.1-terra");
            assertThat(r.getPromptVersion()).isEqualTo("report-v4");
            assertThat(r.isConfirmed()).isFalse();
            verify(exams).save(doc);
            verify(ai).draft(eq(ID), anyMap());
        }

        @Test
        @DisplayName("모델명은 ai.modelName()이 아니라 초안 결과의 실제 모델명을 저장한다")
        void storesModelFromDraft() {
            given(exam(ExamState.SUMMARY));
            when(ai.modelName()).thenReturn("server");
            when(ai.draft(eq(ID), anyMap())).thenReturn(
                    new ReportAi.Draft("초안", Map.of(), "claude-sonnet-5-5", "report-v4"));

            assertThat(service.confirmSummary(ID).getReport().getAiModel()).isEqualTo("claude-sonnet-5-5");
        }
        
        @Test
        @DisplayName("원본 요약표(values·overrides·notes)와 부호화 데이터는 바뀌지 않는다")
        void originalSummaryAndCodingUntouched() {
            ExamDocument doc = exam(ExamState.SUMMARY);
            ExamDocument before = copy(doc);
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenReturn(draft());

            service.confirmSummary(ID);

            assertThat(doc.getSummary().getCore()).isEqualTo(before.getSummary().getCore());
            assertThat(doc.getSummary().getAffect()).isEqualTo(before.getSummary().getAffect());
            assertThat(doc.getSummary().getNote()).isEqualTo(before.getSummary().getNote());
            assertThat(doc.getResponses()).isEqualTo(before.getResponses());
        }

        @Test
        @DisplayName("AI 쪽이 받은 맵을 고쳐도 원본 요약표에는 번지지 않는다(복사본을 넘긴다)")
        void sentMapIsACopy() {
            ExamDocument doc = exam(ExamState.SUMMARY);
            ExamDocument before = copy(doc);
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                Map<String, Object> m = inv.getArgument(1);
                m.put("R", 999);
                m.put("새 키", "x");
                m.remove("CDI");
                return draft();
            });

            service.confirmSummary(ID);

            assertThat(doc.getSummary().getCore()).isEqualTo(before.getSummary().getCore());
            assertThat(doc.getSummary().getAffect()).isEqualTo(before.getSummary().getAffect());
        }

        @Test
        @DisplayName("초안을 쓰는 동안 부호 검토로 돌아갔으면 409, 저장하지 않는다")
        void rejectedWhenReopenedWhileDrafting() {
            when(exams.get(ID)).thenReturn(exam(ExamState.SUMMARY), exam(ExamState.SUMMARY), exam(ExamState.ENCODING));
            when(ai.draft(eq(ID), anyMap())).thenReturn(draft());

            assertThatThrownBy(() -> service.confirmSummary(ID)).satisfies(ReportServiceTest::assertConflict);
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("초안을 쓰는 동안 점수가 바뀌었으면 409, 저장하지 않는다")
        void rejectedWhenScoresChangedWhileDrafting() {
            java.util.concurrent.atomic.AtomicInteger r = new java.util.concurrent.atomic.AtomicInteger(17);
            summaries = ReportSummaryTestSupport.repositoryOf(id -> {
                ExamSummaryDto s = exam(ExamState.SUMMARY).getSummary();
                s.getCore().put("R", r.get());
                return s;
            });
            service = new ReportService(exams, ai, summaries);
            given(exam(ExamState.SUMMARY));
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                r.set(18);
                return draft();
            });

            assertThatThrownBy(() -> service.confirmSummary(ID)).satisfies(ReportServiceTest::assertConflict);
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("초안을 쓰는 동안 고친 부호는 점수가 같아도 옛 값으로 덮어쓰지 않는다")
        void keepsCodesEditedWhileDrafting() {
            ExamDocument newer = exam(ExamState.SUMMARY);
            newer.getResponses().getFirst().getCoding().setCode("Wo Fo Ad 1.0");
            when(exams.get(ID)).thenReturn(exam(ExamState.SUMMARY), exam(ExamState.SUMMARY), newer);
            when(ai.draft(eq(ID), anyMap())).thenReturn(draft());

            service.confirmSummary(ID);

            ArgumentCaptor<ExamDocument> saved = ArgumentCaptor.forClass(ExamDocument.class);
            verify(exams).save(saved.capture());
            assertThat(saved.getValue().getResponses().getFirst().getCoding().getCode()).isEqualTo("Wo Fo Ad 1.0");
            assertThat(saved.getValue().getState()).isEqualTo(ExamState.REPORT);
        }

        @Test
        @DisplayName("AI 실패: 409로 막고 SUMMARY 유지, 요약표 미확정, 보고서를 만들지 않고 저장도 하지 않는다")
        void aiFailureKeepsSummaryAndSavesNothing() {
            ExamDocument doc = exam(ExamState.SUMMARY);
            ExamDocument before = copy(doc);
            given(doc);
            when(ai.draft(eq(ID), anyMap()))
                    .thenThrow(new IllegalStateException("보고서 AI 서버 응답 시간이 초과되었습니다."));

            Throwable e = org.assertj.core.api.Assertions.catchThrowable(() -> service.confirmSummary(ID));

            assertUnavailable(e);
            assertThat(e).hasMessage("분석하지 못했습니다. 잠시 후 다시 시도해 주세요.");
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            assertThat(doc.getSummary().isConfirmed()).isFalse();
            assertThat(doc.getReport()).isNull();
            assertThat(doc).isEqualTo(before);
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("AI 실패(RestClientException 등 아무 RuntimeException)도 같은 409로 막는다")
        void anyRuntimeExceptionFromAiIsConflict() {
            given(exam(ExamState.SUMMARY));
            when(ai.draft(eq(ID), anyMap()))
                    .thenThrow(new org.springframework.web.client.RestClientException("JSON parse error"));

            assertThatThrownBy(() -> service.confirmSummary(ID)).satisfies(ReportServiceTest::assertUnavailable);
            verify(exams, never()).save(any());
        }

        @ParameterizedTest(name = "{0}에서 돌아감")
        @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
        @DisplayName("요약표로 돌아간 뒤 재생성이 실패하면 이전 보고서가 되살아나지 않고 SUMMARY·미확정을 유지한다")
        void failureAfterBackToSummaryDoesNotRestorePreviousReport(ExamState from) {
            ExamDocument doc = withReport(from, from == ExamState.COMPLETE);
            ExamDocument before = copy(doc);
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenThrow(new IllegalStateException("x"));

            service.backToSummary(ID);
            ExamDocument afterBack = copy(doc);
            Throwable e = org.assertj.core.api.Assertions.catchThrowable(() -> service.confirmSummary(ID));

            assertUnavailable(e);
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            assertThat(doc.getSummary().isConfirmed()).isFalse();
            assertThat(doc.getReport()).isNull();
            assertThat(doc).isEqualTo(afterBack);                       // 실패한 재생성은 아무것도 바꾸지 않는다
            assertThat(JSON.writeValueAsString(doc)).doesNotContain("고친 보고서", "AI 초안", "핵심 / R");
            assertThat(doc.getResponses()).isEqualTo(before.getResponses());
            assertThat(doc.getSummary().getCore()).isEqualTo(before.getSummary().getCore());
            assertThat(doc.getSummary().getAffect()).isEqualTo(before.getSummary().getAffect());
            verify(exams, org.mockito.Mockito.times(1)).save(doc); // backToSummary의 저장 한 번뿐
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = ExamState.class, names = "SUMMARY", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("SUMMARY가 아니면 409, AI를 부르지 않고 저장하지 않는다")
        void rejectedOutsideSummary(ExamState state) {
            ExamDocument doc = state.atLeast(ExamState.REPORT) ? withReport(state, state == ExamState.COMPLETE)
                    : exam(state);
            ExamDocument before = copy(doc);
            given(doc);

            assertThatThrownBy(() -> service.confirmSummary(ID)).satisfies(ReportServiceTest::assertConflict);

            assertThat(doc).isEqualTo(before);
            verify(ai, never()).draft(anyLong(), anyMap());
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("SUMMARY인데 요약표가 없으면 409")
        void rejectedWithoutSummary() {
            ExamDocument doc = exam(ExamState.SUMMARY);
            doc.setSummary(null);
            given(doc);

            assertThatThrownBy(() -> service.confirmSummary(ID)).satisfies(ReportServiceTest::assertConflict);
            verify(ai, never()).draft(anyLong(), anyMap());
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("프롬프트 버전은 초안 결과의 값으로 보고서에 저장되고, 저장 JSON의 report.promptVersion에 남는다")
        void promptVersionPersisted() {
            ExamDocument doc = exam(ExamState.SUMMARY);
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenReturn(draft());
            ArgumentCaptor<ExamDocument> saved = ArgumentCaptor.forClass(ExamDocument.class);

            service.confirmSummary(ID);

            verify(exams).save(saved.capture());
            assertThat(saved.getValue().getReport().getPromptVersion()).isEqualTo("report-v4");
            String json = JSON.writeValueAsString(saved.getValue());
            assertThat(JSON.readTree(json).get("report").get("promptVersion").asString()).isEqualTo("report-v4");
            // 부호화 쪽 프롬프트 버전("4")과 섞이지 않는다
            assertThat(doc.getResponses()).allSatisfy(r -> assertThat(r.getCoding().getPromptVersion()).isEqualTo("4"));
        }

        @ParameterizedTest(name = "{0}에서 돌아감")
        @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
        @DisplayName("요약표로 돌아간 뒤 재생성에 성공하면 새 보고서(미확정)만 저장되고 이전 내용은 섞이지 않는다")
        void regenerationAfterBackToSummaryStoresNewReport(ExamState from) {
            ExamDocument doc = withReport(from, from == ExamState.COMPLETE);
            ExamDocument before = copy(doc);
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenReturn(
                    new ReportAi.Draft("새 초안", Map.of("핵심 영역 / R", "17"), "claude-sonnet-5-5", "report-v4"));

            service.backToSummary(ID);
            service.confirmSummary(ID);

            assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
            assertThat(doc.getSummary().isConfirmed()).isTrue();
            ExamDocument.Report r = doc.getReport();
            assertThat(r).isNotNull().isNotSameAs(before.getReport());
            assertThat(r.getAiDraft()).isEqualTo("새 초안");
            assertThat(r.getText()).isEqualTo("새 초안");
            assertThat(r.getBasis()).containsExactly(entry("핵심 영역 / R", "17"));   // 이전 근거 "핵심 / R" 없음
            assertThat(r.getAiModel()).isEqualTo("claude-sonnet-5-5");
            assertThat(r.isConfirmed()).isFalse();
            assertThat(doc.getResponses()).isEqualTo(before.getResponses());
            assertThat(doc.getSummary().getCore()).isEqualTo(before.getSummary().getCore());
            assertThat(doc.getSummary().getAffect()).isEqualTo(before.getSummary().getAffect());
            verify(exams, org.mockito.Mockito.times(2)).save(doc);   // 돌아가기 1번 + 재생성 1번
        }
    }

    // ───────────────────────── 실제 ServerReportAi 응답 검증과 연동 ─────────────────────────

    @Nested
    @DisplayName("ServerReportAi 응답 검증 실패 → 보고서 초안 생성 차단(모의 AI 서버)")
    class ServerReplyValidation {
        private static final String URL = "http://ai/internal/reports/draft";

        private MockRestServiceServer aiServer;

        @BeforeEach
        void useServerReportAi() {
            RestClient.Builder builder = RestClient.builder().baseUrl("http://ai");
            aiServer = MockRestServiceServer.bindTo(builder).build();
            service = new ReportService(exams, new ServerReportAi(builder.build()), summaries);
        }

        private void aiReplies(String body) {
            aiServer.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        }

        private static String reply(String evidenceScores) {
            return """
                    {"content":"AI 초안","model":"gpt-6.1-terra","promptVersion":"report-v4","evidenceScores":%s}"""
                    .formatted(evidenceScores);
        }

        @Test
        @DisplayName("정상 응답이면 REPORT로 넘어가고 근거 점수가 문자열로 저장된다")
        void validReplyCreatesReport() {
            ExamDocument doc = exam(ExamState.SUMMARY);
            given(doc);
            aiReplies(reply("""
                    [{"section":"핵심 영역","scores":[{"name":"R","value":17},{"name":"L","value":null}]},
                     {"section":"정서","scores":[{"name":"FC:CF+C","value":"1:4"},{"name":"CDI","value":false}]}]"""));

            service.confirmSummary(ID);

            assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
            assertThat(doc.getReport().getBasis()).containsExactly(
                    entry("핵심 영역 / R", "17"), entry("핵심 영역 / L", "null"),
                    entry("정서 / FC:CF+C", "1:4"), entry("정서 / CDI", "false"));
            verify(exams).save(doc);
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = {
                "빈 근거 배열",
                "빈 scores",
                "중복 근거",
                "배열 값",
                "객체 값",
                "value 누락",
                "잘못된 JSON",
                "구조 불일치"
        })
        @DisplayName("검증에 실패하면 409로 막고 SUMMARY·요약표 미확정 유지, 일부 근거도 저장하지 않는다")
        void invalidReplyKeepsSummaryAndSavesNothing(String kind) {
            ExamDocument doc = exam(ExamState.SUMMARY);
            ExamDocument before = copy(doc);
            given(doc);
            String valid = "{\"section\":\"A\",\"scores\":[{\"name\":\"R\",\"value\":17}]}";
            aiReplies(switch (kind) {
                case "빈 근거 배열" -> reply("[]");
                case "빈 scores" -> reply("[" + valid + ",{\"section\":\"B\",\"scores\":[]}]");
                case "중복 근거" -> reply("[" + valid + "," + valid + "]");
                case "배열 값" -> reply("[" + valid + ",{\"section\":\"B\",\"scores\":[{\"name\":\"X\",\"value\":[1]}]}]");
                case "객체 값" -> reply("[" + valid + ",{\"section\":\"B\",\"scores\":[{\"name\":\"X\",\"value\":{}}]}]");
                case "value 누락" -> reply("[" + valid + ",{\"section\":\"B\",\"scores\":[{\"name\":\"X\"}]}]");
                case "잘못된 JSON" -> "{\"content\":\"AI 초안\",";
                default -> reply("{\"section\":\"A\"}");
            });

            Throwable e = org.assertj.core.api.Assertions.catchThrowable(() -> service.confirmSummary(ID));

            assertBadGateway(e);
            assertThat(e.getMessage()).startsWith("보고서 ").doesNotContain("C-001", "반응", "Wo Fo");  // PR #31: ServerReportAi 메시지 그대로
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            assertThat(doc.getSummary().isConfirmed()).isFalse();
            assertThat(doc.getReport()).isNull();
            assertThat(doc).isEqualTo(before);
            verify(exams, never()).save(any());
            aiServer.verify();
        }

        @Test
        @DisplayName("요약표로 돌아간 뒤 재생성 응답이 중복 근거면 409, 이전 보고서는 되살아나지 않고 일부 근거도 저장하지 않는다")
        void invalidRegenerationDoesNotRestorePreviousReport() {
            ExamDocument doc = withReport(ExamState.COMPLETE, true);
            given(doc);
            aiReplies(reply("""
                    [{"section":"A","scores":[{"name":"R","value":17},{"name":"R","value":17}]}]"""));

            service.backToSummary(ID);
            ExamDocument afterBack = copy(doc);
            assertThatThrownBy(() -> service.confirmSummary(ID)).satisfies(ReportServiceTest::assertBadGateway);

            assertThat(doc).isEqualTo(afterBack);
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            assertThat(doc.getSummary().isConfirmed()).isFalse();
            assertThat(doc.getReport()).isNull();
            verify(exams, org.mockito.Mockito.times(1)).save(doc);   // backToSummary의 저장 한 번뿐
            aiServer.verify();
        }
    }

    // ───────────────────────── 보고서 글 저장 ─────────────────────────

    @Nested
    @DisplayName("보고서 글 저장(saveText)")
    class SaveText {

        @Test
        @DisplayName("REPORT 유지, 글만 바뀌고 AI 초안·근거·모델명·부호·요약표는 그대로다")
        void savesTextOnly() {
            ExamDocument doc = withReport(ExamState.REPORT, false);
            ExamDocument before = copy(doc);
            given(doc);

            ExamDocument result = service.saveText(ID, "임상심리사가 고친 문단");

            assertThat(result.getState()).isEqualTo(ExamState.REPORT);
            assertThat(doc.getReport().getText()).isEqualTo("임상심리사가 고친 문단");
            assertThat(doc.getReport().getAiDraft()).isEqualTo(before.getReport().getAiDraft());
            assertThat(doc.getReport().getBasis()).isEqualTo(before.getReport().getBasis());
            assertThat(doc.getReport().getAiModel()).isEqualTo(before.getReport().getAiModel());
            assertThat(doc.getReport().isConfirmed()).isFalse();
            assertThat(doc.getResponses()).isEqualTo(before.getResponses());
            assertThat(doc.getSummary()).isEqualTo(before.getSummary());
            verify(exams).save(doc);
            verify(ai, never()).draft(anyLong(), anyMap());
        }

        @Test
        @DisplayName("null 글은 빈 글로 저장한다")
        void nullTextBecomesEmpty() {
            ExamDocument doc = withReport(ExamState.REPORT, false);
            given(doc);

            service.saveText(ID, null);

            assertThat(doc.getReport().getText()).isEmpty();
            verify(exams).save(doc);
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = ExamState.class, names = "REPORT", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("REPORT가 아니면(확정된 COMPLETE 포함) 409, 글을 바꾸지 않는다")
        void rejectedOutsideReport(ExamState state) {
            ExamDocument doc = state.atLeast(ExamState.REPORT) ? withReport(state, true) : exam(state);
            ExamDocument before = copy(doc);
            given(doc);

            assertThatThrownBy(() -> service.saveText(ID, "바꾸려는 글"))
                    .satisfies(ReportServiceTest::assertConflict);

            assertThat(doc).isEqualTo(before);
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("다른 탭에서 먼저 바뀐 글은 덮지 않고 409")
        void staleTabDoesNotOverwrite() {
            ExamDocument doc = withReport(ExamState.REPORT, false);
            doc.getReport().setText("다른 탭에서 저장한 글");
            given(doc);

            assertThatThrownBy(() -> service.saveText(ID, "옛 탭의 글", "처음 글"))
                    .satisfies(ReportServiceTest::assertConflict);

            assertThat(doc.getReport().getText()).isEqualTo("다른 탭에서 저장한 글");
            verify(exams, never()).save(any());
        }

        @ParameterizedTest(name = "지금 글={0}")
        @org.junit.jupiter.params.provider.ValueSource(strings = {"처음 글", "새 글"})
        @DisplayName("고치기 시작한 글이 그대로이거나, 같은 글이 이미 저장돼 있으면(응답만 못 받은 경우) 저장한다")
        void savesWhenNothingIsLost(String current) {
            ExamDocument doc = withReport(ExamState.REPORT, false);
            doc.getReport().setText(current);
            given(doc);

            service.saveText(ID, "새 글", "처음 글");

            assertThat(doc.getReport().getText()).isEqualTo("새 글");
            verify(exams).save(doc);
        }

        @Test
        @DisplayName("REPORT인데 보고서가 없으면 409")
        void rejectedWithoutReport() {
            given(exam(ExamState.REPORT));

            assertThatThrownBy(() -> service.saveText(ID, "글")).satisfies(ReportServiceTest::assertConflict);
            verify(exams, never()).save(any());
        }
    }

    // ───────────────────────── 확정 ─────────────────────────

    @Nested
    @DisplayName("보고서 확정(confirm)")
    class Confirm {

        @Test
        @DisplayName("REPORT → COMPLETE, 보고서 확정 표시, 내용은 그대로 저장")
        void confirms() {
            ExamDocument doc = withReport(ExamState.REPORT, false);
            ExamDocument before = copy(doc);
            given(doc);

            service.confirm(ID);

            assertThat(doc.getState()).isEqualTo(ExamState.COMPLETE);
            assertThat(doc.getReport().isConfirmed()).isTrue();
            assertThat(doc.getReport().getText()).isEqualTo("고친 보고서");
            assertThat(doc.getResponses()).isEqualTo(before.getResponses());
            assertThat(doc.getSummary()).isEqualTo(before.getSummary());
            verify(exams).save(doc);
        }

        @Test
        @DisplayName("글이 비어 있으면 400, REPORT 유지, 저장하지 않는다")
        void blankTextRejected() {
            ExamDocument doc = withReport(ExamState.REPORT, false);
            doc.getReport().setText("  \n ");
            given(doc);

            Throwable e = org.assertj.core.api.Assertions.catchThrowable(() -> service.confirm(ID));

            assertThat(e).isInstanceOf(ApiException.class);
            assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
            assertThat(doc.getReport().isConfirmed()).isFalse();
            verify(exams, never()).save(any());
        }

        @ParameterizedTest(name = "U+{0}")
        @ValueSource(strings = {"200B", "2060", "FEFF", "115F", "1160", "3164", "FFA0", "2800", "00A0", "3000", "034F", "FE0F"})
        @DisplayName("보이지 않는 글자만 있어도 400, 저장하지 않는다(화면 검사와 같은 기준)")
        void invisibleOnlyTextRejected(String hex) {
            ExamDocument doc = withReport(ExamState.REPORT, false);
            doc.getReport().setText(" " + new String(Character.toChars(Integer.parseInt(hex, 16))) + "\n");
            given(doc);

            assertThatThrownBy(() -> service.confirm(ID)).satisfies(e ->
                    assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
            assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("보이지 않는 글자가 섞여 있어도 보이는 글이 있으면 확정한다")
        void visibleTextWithInvisibleAccepted() {
            ExamDocument doc = withReport(ExamState.REPORT, false);
            doc.getReport().setText("\u200B가\u3164");
            given(doc);

            service.confirm(ID);

            assertThat(doc.getState()).isEqualTo(ExamState.COMPLETE);
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = ExamState.class, names = "REPORT", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("REPORT가 아니면(이미 COMPLETE 포함) 409")
        void rejectedOutsideReport(ExamState state) {
            ExamDocument doc = state.atLeast(ExamState.REPORT) ? withReport(state, true) : exam(state);
            ExamDocument before = copy(doc);
            given(doc);

            assertThatThrownBy(() -> service.confirm(ID)).satisfies(ReportServiceTest::assertConflict);

            assertThat(doc).isEqualTo(before);
            verify(exams, never()).save(any());
        }
    }

    // ───────────────────────── 다시 열기 ─────────────────────────

    @Nested
    @DisplayName("확정 보고서 다시 열기(reopen)")
    class Reopen {

        @Test
        @DisplayName("COMPLETE → REPORT, 보고서 확정 해제, 내용·근거·요약표·부호 그대로")
        void reopens() {
            ExamDocument doc = withReport(ExamState.COMPLETE, true);
            ExamDocument before = copy(doc);
            given(doc);

            service.reopen(ID);

            assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
            assertThat(doc.getReport().isConfirmed()).isFalse();
            assertThat(doc.getReport().getText()).isEqualTo(before.getReport().getText());
            assertThat(doc.getReport().getBasis()).isEqualTo(before.getReport().getBasis());
            assertThat(doc.getSummary()).isEqualTo(before.getSummary());
            assertThat(doc.getResponses()).isEqualTo(before.getResponses());
            verify(exams).save(doc);
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = ExamState.class, names = "COMPLETE", mode = EnumSource.Mode.EXCLUDE)
        @DisplayName("COMPLETE가 아니면 409, 아무것도 바꾸지 않고 저장하지 않는다")
        void rejectedOutsideComplete(ExamState state) {
            ExamDocument doc = state.atLeast(ExamState.REPORT) ? withReport(state, false) : exam(state);
            ExamDocument before = copy(doc);
            given(doc);

            Throwable e = org.assertj.core.api.Assertions.catchThrowable(() -> service.reopen(ID));

            assertConflict(e);
            assertThat(e).hasMessage("작성 완료된 보고서가 없습니다.");
            assertThat(doc).isEqualTo(before);
            verify(exams, never()).save(any());
            verify(ai, never()).draft(anyLong(), anyMap());
        }

        @Test
        @DisplayName("COMPLETE인데 보고서 객체가 없으면 409, 상태·요약표를 바꾸지 않고 저장하지 않는다")
        void rejectedWithoutReport() {
            ExamDocument doc = exam(ExamState.COMPLETE);
            doc.getSummary().setConfirmed(true);
            ExamDocument before = copy(doc);
            given(doc);

            Throwable e = org.assertj.core.api.Assertions.catchThrowable(() -> service.reopen(ID));

            assertConflict(e);
            assertThat(doc).isEqualTo(before);
            assertThat(doc.getState()).isEqualTo(ExamState.COMPLETE);
            verify(exams, never()).save(any());
        }
    }

    // ───────────────────────── 요약표로 돌아가기 ─────────────────────────

    @Nested
    @DisplayName("요약표 단계로 돌아가기(backToSummary)")
    class BackToSummary {

        @ParameterizedTest(name = "{0} → SUMMARY")
        @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
        @DisplayName("REPORT·COMPLETE → SUMMARY, 요약표 확정 해제, 요약표 값·고친 점수·메모·부호는 그대로, 한 번 저장")
        void backToSummary(ExamState from) {
            ExamDocument doc = withReport(from, from == ExamState.COMPLETE);
            ExamDocument before = copy(doc);
            given(doc);

            ExamDocument result = service.backToSummary(ID);

            assertThat(result).isSameAs(doc);
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            assertThat(doc.getSummary().isConfirmed()).isFalse();
            assertThat(doc.getSummary().getCore()).isEqualTo(before.getSummary().getCore());
            assertThat(doc.getSummary().getMediation()).isEqualTo(before.getSummary().getMediation());
            assertThat(doc.getSummary().getNote()).isEqualTo(before.getSummary().getNote());
            assertThat(doc.getResponses()).isEqualTo(before.getResponses());   // 부호화 결과(aiCode·code·확정 등)
            assertThat(doc.getClientCode()).isEqualTo(before.getClientCode());
            assertThat(doc.getExamDate()).isEqualTo(before.getExamDate());
            verify(exams).save(doc);
            verify(ai, never()).draft(anyLong(), anyMap());
        }

        @ParameterizedTest(name = "{0}에서 돌아감")
        @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
        @DisplayName("기존 보고서를 null로 지운다: AI 초안·고친 글·근거 점수·모델명·확정 표시가 저장본에 남지 않는다")
        void deletesExistingReport(ExamState from) {
            ExamDocument doc = withReport(from, from == ExamState.COMPLETE);
            doc.getReport().setAiModel("report-only-model");    // 부호화 모델명과 구분
            given(doc);
            ArgumentCaptor<ExamDocument> saved = ArgumentCaptor.forClass(ExamDocument.class);

            service.backToSummary(ID);

            verify(exams).save(saved.capture());
            assertThat(saved.getValue().getReport()).isNull();
            assertThat(doc.getReport()).isNull();
            String json = JSON.writeValueAsString(saved.getValue());
            assertThat(JSON.readTree(json).get("report").isNull()).isTrue();
            assertThat(json).doesNotContain("AI 초안", "고친 보고서", "핵심 / R", "report-only-model");
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = ExamState.class, names = {"WRITING", "EXAMINATION", "ENCODING", "SUMMARY"})
        @DisplayName("REPORT·COMPLETE가 아니면 409, 아무것도 바꾸지 않고 저장하지 않는다")
        void rejectedOutsideReportOrComplete(ExamState state) {
            ExamDocument doc = exam(state);
            ExamDocument before = copy(doc);
            given(doc);

            Throwable e = org.assertj.core.api.Assertions.catchThrowable(() -> service.backToSummary(ID));

            assertConflict(e);
            assertThat(e).hasMessage("구조적 요약 단계로 돌아갈 수 없습니다.");
            assertThat(doc).isEqualTo(before);
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("SUMMARY에 남은 보고서가 있어도(비정상 데이터) 409로 막고 지우지 않는다")
        void rejectedInSummaryEvenWithLeftoverReport() {
            ExamDocument doc = withReport(ExamState.SUMMARY, false);
            ExamDocument before = copy(doc);
            given(doc);

            assertThatThrownBy(() -> service.backToSummary(ID)).satisfies(ReportServiceTest::assertConflict);

            assertThat(doc).isEqualTo(before);
            verify(exams, never()).save(any());
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
        @DisplayName("요약표 객체가 없으면 409, 보고서·상태를 바꾸지 않고 저장하지 않는다")
        void rejectedWithoutSummary(ExamState state) {
            ExamDocument doc = withReport(state, state == ExamState.COMPLETE);
            doc.setSummary(null);
            ExamDocument before = copy(doc);
            given(doc);

            assertThatThrownBy(() -> service.backToSummary(ID)).satisfies(ReportServiceTest::assertConflict);

            assertThat(doc).isEqualTo(before);
            assertThat(doc.getReport()).isNotNull();
            verify(exams, never()).save(any());
        }
    }

    // ───────────────────────── 오류 로그 ─────────────────────────

    @Nested
    @DisplayName("AI 보고서 생성 실패 로그")
    class FailureLog {
        private static final String SECRET = "C-001 반응 1 질문 1 Wo Fo A P 1.0 L=1.2 FC:CF+C=1:4";

        private Logger logger;
        private ListAppender<ILoggingEvent> appender;

        @BeforeEach
        void attach() {
            logger = (Logger) LoggerFactory.getLogger(ReportService.class);
            appender = new ListAppender<>();
            appender.start();
            logger.addAppender(appender);
        }

        @AfterEach
        void detach() {
            logger.detachAppender(appender);
            appender.stop();
        }

        private List<ILoggingEvent> failureLogs() {
            return appender.list.stream().filter(ev -> ev.getMessage().startsWith("보고서 초안 생성 실패")).toList();
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"IllegalStateException", "RestClientException", "IllegalArgumentException"})
        @DisplayName("WARN 한 줄에 검사 ID와 예외 클래스명만 남고, 예외 메시지·검사 데이터·스택 추적은 남지 않는다")
        void logsIdAndTypeOnly(String type) {
            ExamDocument doc = exam(ExamState.SUMMARY);
            given(doc);
            RuntimeException cause = new RuntimeException("원인 " + SECRET);
            RuntimeException ex = switch (type) {
                case "IllegalStateException" -> new IllegalStateException("AI 오류: " + SECRET, cause);
                case "RestClientException" ->
                        new org.springframework.web.client.RestClientException("AI 오류: " + SECRET, cause);
                default -> new IllegalArgumentException("AI 오류: " + SECRET, cause);
            };
            when(ai.draft(eq(ID), anyMap())).thenThrow(ex);

            assertThatThrownBy(() -> service.confirmSummary(ID)).satisfies(ReportServiceTest::assertUnavailable);

            List<ILoggingEvent> logs = failureLogs();
            assertThat(logs).hasSize(1);
            ILoggingEvent ev = logs.get(0);
            assertThat(ev.getLevel()).isEqualTo(Level.WARN);
            assertThat(ev.getFormattedMessage())
                    .isEqualTo("보고서 초안 생성 실패: examId=" + ID + ", errorType=" + type);
            assertThat(ev.getThrowableProxy()).as("스택 추적이 붙지 않아야 한다").isNull();
            assertThat(ev.getArgumentArray()).containsExactly(ID, type);
            for (ILoggingEvent any : appender.list) {     // 이 클래스의 어떤 로그에도 민감 정보가 없어야 한다
                assertThat(any.getFormattedMessage()).doesNotContain("C-001", "반응 1", "질문 1", "Wo Fo", "1:4", "AI 오류", "원인");
                assertThat(any.getThrowableProxy()).isNull();
            }
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            assertThat(doc.getSummary().isConfirmed()).isFalse();
            assertThat(doc.getReport()).isNull();
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("요약표로 돌아간 뒤 재생성 실패도 같은 형식으로 남고 SUMMARY를 유지한다")
        void logsAfterBackToSummary() {
            ExamDocument doc = withReport(ExamState.COMPLETE, true);
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenThrow(new IllegalStateException("AI 오류: " + SECRET));

            service.backToSummary(ID);
            assertThatThrownBy(() -> service.confirmSummary(ID)).satisfies(ReportServiceTest::assertUnavailable);

            assertThat(failureLogs()).singleElement().satisfies(ev -> {
                assertThat(ev.getFormattedMessage())
                        .isEqualTo("보고서 초안 생성 실패: examId=42, errorType=IllegalStateException");
                assertThat(ev.getThrowableProxy()).isNull();
            });
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            assertThat(doc.getReport()).isNull();
        }

        @Test
        @DisplayName("성공하면 실패 로그를 남기지 않는다")
        void noFailureLogOnSuccess() {
            given(exam(ExamState.SUMMARY));
            when(ai.draft(eq(ID), anyMap())).thenReturn(draft());

            service.confirmSummary(ID);

            assertThat(failureLogs()).isEmpty();
        }
    }

    // ───────────────────────── 프롬프트 버전 ─────────────────────────

    @Nested
    @DisplayName("보고서 프롬프트 버전(promptVersion) 저장·보존")
    class PromptVersion {

        /** 실제 검사 파일 저장소(ExamStorage)를 임시 폴더에 띄운다. 실제 data 폴더는 건드리지 않는다 */
        private ExamStorage storage(Path dir) {
            return new ExamStorage(new AppProperties(dir.toString(), null, null, null, null), new com.inksight.common.CryptoConverter("ZGV2LW9ubHktaW5rc2lnaHQta2V5LTMyYnl0ZXMhISE="));
        }

        /** 실제 저장소로 썼다가 다시 읽은 문서 */
        private ExamDocument roundTrip(ExamStorage storage, ExamDocument doc) {
            String file = ExamStorage.fileNameOf(doc.getClientName(), doc.getClientCode(), doc.getId());
            storage.write(file, doc);
            return storage.read(file);
        }

        private ExamDocument withVersionedReport(ExamState state, boolean confirmed, String version) {
            ExamDocument doc = withReport(state, confirmed);
            doc.getReport().setPromptVersion(version);
            return doc;
        }

        @Test
        @DisplayName("직렬화→역직렬화(테스트 매퍼·실제 ExamStorage 모두)에서 프롬프트 버전과 보고서 내용이 그대로 유지된다")
        void survivesJsonRoundTrip(@TempDir Path dir) throws Exception {
            ExamDocument doc = exam(ExamState.SUMMARY);
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenReturn(draft());
            service.confirmSummary(ID);

            ExamDocument viaMapper = copy(doc);
            ExamDocument viaStorage = roundTrip(storage(dir), doc);

            for (ExamDocument read : List.of(viaMapper, viaStorage)) {
                assertThat(read.getReport().getPromptVersion()).isEqualTo("report-v4");
                assertThat(read.getReport()).isEqualTo(doc.getReport());
                assertThat(read.getState()).isEqualTo(ExamState.REPORT);
            }
            String file = Files.readString(dir.resolve("exams").resolve(
                    ExamStorage.fileNameOf(null, "C-001", ID)), StandardCharsets.UTF_8);
            assertThat(file).startsWith("enc:v1:").doesNotContain("report-v4");
            assertThat(JSON.readTree(new com.inksight.common.CryptoConverter("ZGV2LW9ubHktaW5rc2lnaHQta2V5LTMyYnl0ZXMhISE=").decrypt(file)).get("report").get("promptVersion").asString()).isEqualTo("report-v4");
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
        @DisplayName("promptVersion 항목이 없는 기존 JSON도 읽히고(null), 나머지 보고서 값은 그대로이며 그대로 이어서 작업할 수 있다")
        void legacyJsonWithoutPromptVersion(ExamState state, @TempDir Path dir) throws Exception {
            String legacy = """
                    {"id":42,"clientCode":"C-001","examDate":"2026-12-01","state":"%s","responses":[],
                     "summary":{"values":{"R":17},"overrides":{},"notes":[],"confirmed":true},
                     "report":{"aiDraft":"옛 초안","text":"옛 글","basis":{"핵심 / R":"17"},
                               "confirmed":%s,"aiModel":"gpt-old"}}"""
                    .formatted(state, state == ExamState.COMPLETE);
            assertThat(JSON.readTree(legacy).get("report").has("promptVersion")).isFalse();

            // 테스트 매퍼와 실제 저장소 둘 다로 읽는다
            ExamDocument viaMapper = JSON.readValue(legacy, ExamDocument.class);
            Files.createDirectories(dir.resolve("exams"));
            Files.writeString(dir.resolve("exams").resolve("C-001-42.json"), legacy, StandardCharsets.UTF_8);
            ExamDocument viaStorage = storage(dir).read("C-001-42.json");

            for (ExamDocument read : List.of(viaMapper, viaStorage)) {
                assertThat(read.getReport().getPromptVersion()).isNull();
                assertThat(read.getReport().getAiDraft()).isEqualTo("옛 초안");
                assertThat(read.getReport().getText()).isEqualTo("옛 글");
                assertThat(read.getReport().getBasis()).containsExactly(entry("핵심 / R", "17"));
                assertThat(read.getReport().getAiModel()).isEqualTo("gpt-old");
                assertThat(read.getState()).isEqualTo(state);
            }

            // 옛 문서로 다시 고치기·저장·확정이 그대로 된다(버전은 null 유지, 다른 값으로 채워지지 않음)
            given(viaStorage);
            if (state == ExamState.COMPLETE) {
                service.reopen(ID);
            }
            service.saveText(ID, "옛 문서 수정");
            service.confirm(ID);
            assertThat(viaStorage.getState()).isEqualTo(ExamState.COMPLETE);
            assertThat(viaStorage.getReport().getText()).isEqualTo("옛 문서 수정");
            assertThat(viaStorage.getReport().getPromptVersion()).isNull();
            assertThat(roundTrip(storage(dir), viaStorage).getReport().getPromptVersion()).isNull();
            verify(ai, never()).draft(anyLong(), anyMap());
        }

        @Test
        @DisplayName("수정(saveText)·저장·확정(confirm)·다시 고치기(reopen)를 거쳐도 프롬프트 버전이 바뀌지 않는다(매 단계 저장본 포함)")
        void keptThroughEditConfirmReopen(@TempDir Path dir) {
            ExamStorage storage = storage(dir);
            ExamDocument doc = exam(ExamState.SUMMARY);
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenReturn(draft());
            ArgumentCaptor<ExamDocument> saved = ArgumentCaptor.forClass(ExamDocument.class);

            List<Runnable> steps = List.of(
                    () -> service.confirmSummary(ID),
                    () -> service.saveText(ID, "1차 수정"),
                    () -> service.confirm(ID),
                    () -> service.reopen(ID),
                    () -> service.saveText(ID, "2차 수정"),
                    () -> service.confirm(ID));
            for (Runnable step : steps) {
                step.run();
                assertThat(doc.getReport().getPromptVersion()).isEqualTo("report-v4");
                assertThat(roundTrip(storage, doc).getReport().getPromptVersion()).isEqualTo("report-v4");
            }

            verify(exams, org.mockito.Mockito.times(steps.size())).save(saved.capture());
            assertThat(saved.getAllValues()).allSatisfy(d ->
                    assertThat(d.getReport().getPromptVersion()).isEqualTo("report-v4"));
            assertThat(doc.getState()).isEqualTo(ExamState.COMPLETE);
            assertThat(doc.getReport().getText()).isEqualTo("2차 수정");
            verify(ai, org.mockito.Mockito.times(1)).draft(anyLong(), anyMap());
        }

        @Test
        @DisplayName("확정(COMPLETE) 보고서에 대한 수정·재확정 요청이 거부돼도 프롬프트 버전은 바뀌지 않는다")
        void rejectedRequestsKeepVersion() {
            ExamDocument doc = withVersionedReport(ExamState.COMPLETE, true, "report-v3");
            given(doc);

            assertThatThrownBy(() -> service.saveText(ID, "x")).satisfies(ReportServiceTest::assertConflict);
            assertThatThrownBy(() -> service.confirm(ID)).satisfies(ReportServiceTest::assertConflict);

            assertThat(doc.getReport().getPromptVersion()).isEqualTo("report-v3");
        }

        @ParameterizedTest(name = "{0}에서 돌아감")
        @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
        @DisplayName("요약표로 돌아가 기존 보고서를 지우면 옛 버전이 사라지고, 재생성하면 새 버전만 저장된다")
        void regenerationStoresNewVersion(ExamState from, @TempDir Path dir) {
            ExamStorage storage = storage(dir);
            ExamDocument doc = withVersionedReport(from, from == ExamState.COMPLETE, "report-v3");
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenReturn(
                    new ReportAi.Draft("새 초안", Map.of("핵심 영역 / R", "17"), "claude-sonnet-5-5", "report-v5"));

            service.backToSummary(ID);
            ExamDocument afterBack = roundTrip(storage, doc);
            assertThat(afterBack.getReport()).isNull();
            assertThat(JSON.writeValueAsString(afterBack)).doesNotContain("report-v3");

            service.confirmSummary(ID);

            assertThat(doc.getReport().getPromptVersion()).isEqualTo("report-v5");
            assertThat(doc.getReport().getAiModel()).isEqualTo("claude-sonnet-5-5");
            ExamDocument reread = roundTrip(storage, doc);
            assertThat(reread.getReport().getPromptVersion()).isEqualTo("report-v5");
            assertThat(JSON.writeValueAsString(reread)).doesNotContain("report-v3");
        }

        @ParameterizedTest(name = "{0}에서 돌아감")
        @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
        @DisplayName("재생성 결과의 버전이 null이면 옛 버전을 이어받지 않고 null로 저장된다")
        void regenerationWithNullVersionDoesNotInheritOld(ExamState from) {
            ExamDocument doc = withVersionedReport(from, from == ExamState.COMPLETE, "report-v3");
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenReturn(new ReportAi.Draft("새 초안", Map.of(), "dummy", null));

            service.backToSummary(ID);
            service.confirmSummary(ID);

            assertThat(doc.getReport().getPromptVersion()).isNull();
            assertThat(JSON.writeValueAsString(doc)).doesNotContain("report-v3");
        }

        @Test
        @DisplayName("DummyReportAi(버전 null)로 초안 생성·수정·확정·다시 고치기·저장/읽기가 모두 정상이고 버전은 null로 남는다")
        void dummyAiNullVersion(@TempDir Path dir) {
            DummyReportAi dummy = new DummyReportAi();
            service = new ReportService(exams, dummy, summaries);
            ExamStorage storage = storage(dir);
            ExamDocument doc = exam(ExamState.SUMMARY);
            given(doc);

            ReportAi.Draft d = dummy.draft(ID, Map.of("R", 17, "L", 1.2));
            assertThat(d.promptVersion()).isNull();
            assertThat(d.model()).isEqualTo("dummy");

            service.confirmSummary(ID);
            assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
            assertThat(doc.getReport().getAiModel()).isEqualTo("dummy");
            assertThat(doc.getReport().getPromptVersion()).isNull();
            assertThat(doc.getReport().getText()).isNotBlank();

            String json = JSON.writeValueAsString(doc);
            assertThat(JSON.readTree(json).get("report").get("promptVersion").isNull()).isTrue();
            assertThat(roundTrip(storage, doc).getReport().getPromptVersion()).isNull();

            service.saveText(ID, "더미 수정");
            service.confirm(ID);
            service.reopen(ID);
            service.confirm(ID);
            ExamDocument reread = roundTrip(storage, doc);
            assertThat(reread.getState()).isEqualTo(ExamState.COMPLETE);
            assertThat(reread.getReport().getText()).isEqualTo("더미 수정");
            assertThat(reread.getReport().getPromptVersion()).isNull();
        }
    }

    // ───────────────────────── 전체 흐름 ─────────────────────────

    @Test
    @DisplayName("전체 흐름: 초안 생성 → 글 수정 → 확정 → 다시 열기 → 다시 확정, 부호·요약표는 끝까지 그대로")
    void fullFlowKeepsCodingAndSummary() {
        ExamDocument doc = exam(ExamState.SUMMARY);
        ExamDocument before = copy(doc);
        given(doc);
        when(ai.draft(eq(ID), anyMap())).thenReturn(draft());

        service.confirmSummary(ID);
        service.saveText(ID, "1차 수정");
        service.confirm(ID);
        assertThat(doc.getState()).isEqualTo(ExamState.COMPLETE);
        service.reopen(ID);
        assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
        service.saveText(ID, "2차 수정");
        service.confirm(ID);

        assertThat(doc.getState()).isEqualTo(ExamState.COMPLETE);
        assertThat(doc.getReport().getText()).isEqualTo("2차 수정");
        assertThat(doc.getReport().getAiDraft()).isEqualTo("AI가 쓴 초안 문단");
        assertThat(doc.getReport().getAiModel()).isEqualTo("gpt-6.1-terra");
        assertThat(doc.getReport().getPromptVersion()).isEqualTo("report-v4");
        assertThat(doc.getResponses()).isEqualTo(before.getResponses());
        assertThat(doc.getSummary().getCore()).isEqualTo(before.getSummary().getCore());
        assertThat(doc.getSummary().getAffect()).isEqualTo(before.getSummary().getAffect());
        verify(ai, org.mockito.Mockito.times(1)).draft(anyLong(), anyMap());
    }
}
