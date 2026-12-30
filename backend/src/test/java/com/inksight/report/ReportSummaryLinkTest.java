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
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.inksight.common.CryptoConverter;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import com.inksight.exam.ExamStorage;
import com.inksight.score.ExamSummaryDto;
import com.inksight.score.ExamSummaryRepository;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 최종 요약표 연동(ReportService가 DB exam_summary를 기준으로 AI 초안을 만들고, Word에 반영) 단위 시험.
 * ExamService·ReportAi는 Mockito, DB 저장소는 운영 코드의 ExamSummaryDto.toEntity()/from() 변환을 그대로 거치는 대역.
 * 실제 AI 서버·유료 API는 부르지 않는다.
 */
class ReportSummaryLinkTest {
    private static final long ID = 77L;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String KEY = "ZGV2LW9ubHktaW5rc2lnaHQta2V5LTMyYnl0ZXMhISE=";
    private static final List<String> SECTIONS = List.of("location", "fq", "determinants", "contents", "approach",
            "specialScores", "core", "ideation", "affect", "mediation", "processing", "interpersonal",
            "selfPerception", "specialIndices");

    private ExamService exams;
    private ReportAi ai;
    /** DB(exam_summary)에 들어 있는 요약표. null이면 DB에 행이 없다 */
    private final AtomicReference<ExamSummaryDto> db = new AtomicReference<>();
    private ExamSummaryRepository summaries;
    private ReportService service;
    /** AI가 받은 요약(깊은 복사) */
    private final List<Map<String, Object>> sent = new ArrayList<>();

    @BeforeEach
    void setUp() {
        exams = mock(ExamService.class);
        when(exams.getForReportUpdate(ID)).thenAnswer(inv -> exams.get(ID)); // #187: 저장·확정은 잠근 뒤 같은 검사를 읽는다
        ai = mock(ReportAi.class);
        summaries = ReportSummaryTestSupport.repositoryOf(id -> id == ID ? deepCopy(db.get()) : null);
        service = new ReportService(exams, ai, summaries);
        when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
            sent.add(JSON.readValue(JSON.writeValueAsString(inv.getArgument(1)), Map.class));
            return new ReportAi.Draft("AI 초안", Map.of("핵심 / R", "14"), "fake-model", "report-v6");
        });
    }

    // ───────────────────────── 시험 데이터 ─────────────────────────

    /** 계산기 출력과 같은 모양: 정수·실수·정수값 실수(1.0)·문자열·불리언·null·목록·중첩 맵이 14개 영역에 고루 있다 */
    static ExamSummaryDto calculated() {
        ExamSummaryDto s = new ExamSummaryDto();
        Map<String, Object> dq = new LinkedHashMap<>();
        dq.put("+", 3);
        dq.put("o", 10);
        dq.put("v/+", 0);
        dq.put("v", 1);
        s.getLocation().put("Zf", 12);
        s.getLocation().put("ZSum", 38.5);
        s.getLocation().put("ZEst", 38.0);
        s.getLocation().put("W", 5);
        s.getLocation().put("D", 7);
        s.getLocation().put("Dd", 2);
        s.getLocation().put("S", 1);
        s.getLocation().put("DQ", dq);
        for (String g : List.of("FQx", "MQual", "W+D")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("+", 0);
            m.put("o", g.equals("MQual") ? 2 : 8);
            m.put("u", 3);
            m.put("-", 2);
            m.put("none", 1);
            s.getFq().put(g, m);
        }
        s.getDeterminants().put("blends", new ArrayList<>(List.of("M.FC", "FM.C'F")));
        Map<String, Object> single = new LinkedHashMap<>();
        single.put("M", 2);
        single.put("FM", 1);
        single.put("F", 6);
        s.getDeterminants().put("single", single);
        s.getDeterminants().put("pair", 4);
        s.getContents().put("H", 2);
        s.getContents().put("(H)", 1);
        s.getContents().put("A", 5);
        s.getApproach().put("I", "W.D");
        s.getApproach().put("II", "D.S");
        s.getSpecialScores().put("DV1", 1);
        s.getSpecialScores().put("Sum6", 3);
        s.getSpecialScores().put("WSum6", 7);
        s.getCore().put("R", 14);
        s.getCore().put("L", 0.4);
        s.getCore().put("EB", ratio(3, 2.5));
        s.getCore().put("EA", "5.5");
        s.getCore().put("EBPer", "N/A");
        s.getCore().put("D", "+1");
        s.getCore().put("Adj D", "-");
        s.getIdeation().put("a:p", "4:2");
        s.getIdeation().put("MOR", 1);
        s.getAffect().put("FC:CF+C", "2:1");
        s.getAffect().put("Afr", 0.55);
        s.getAffect().put("CP", 0);
        s.getMediation().put("XA%", 0.86);
        s.getMediation().put("X-%", 1.0);    // 정수값 실수: 1로 바뀌면 자료형 손실
        s.getMediation().put("P", 5);
        s.getProcessing().put("Zd", "+0.5");
        s.getProcessing().put("PSV", 0);
        s.getInterpersonal().put("COP", 1);
        s.getInterpersonal().put("GHR:PHR", "3:1");
        s.getInterpersonal().put("Fd", null);
        s.getSelfPerception().put("3r+(2)/R", 0.43);
        s.getSelfPerception().put("Fr+rF", 0);
        Map<String, Object> depi = new LinkedHashMap<>();
        depi.put("score", 5);
        depi.put("positive", true);
        depi.put("met", new ArrayList<>(List.of("FV+VF+V+FD>2", "Col-Shd Blends>0")));
        Map<String, Object> hvi = new LinkedHashMap<>();
        hvi.put("positive", false);
        hvi.put("met", new ArrayList<>());
        s.getSpecialIndices().put("DEPI", depi);
        s.getSpecialIndices().put("HVI", hvi);
        s.setNote("계산표 주석: Lambda 수기 확인");
        return s;
    }

    /** EB 처럼 왼쪽:오른쪽으로 나뉘는 값 */
    static Map<String, Object> ratio(Object left, Object right) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("left", left);
        m.put("right", right);
        return m;
    }

    /** DB에서 임상심리사가 고친 값(운영 코드 ExamSummaryDto.update로 일부만 덮어쓴다) */
    static ExamSummaryDto edited() {
        ExamSummaryDto dto = calculated();
        ExamSummaryDto overrides = new ExamSummaryDto();
        overrides.getCore().put("R", 20);
        overrides.getCore().put("EB", ratio(7, 4));
        overrides.getMediation().put("XA%", 0.12);
        Map<String, Object> depi = new LinkedHashMap<>();
        depi.put("score", 6);
        depi.put("positive", true);
        depi.put("met", new ArrayList<>(List.of("수정됨")));
        overrides.getSpecialIndices().put("DEPI", depi);
        dto.update(overrides);
        dto.setNote(null);              // DB에는 confirmed 칼럼이 없다
        return dto;
    }

    private static ExamDocument summaryExam() {
        ExamDocument doc = new ExamDocument();
        doc.setId(ID);
        doc.setClientCode("C-077");
        doc.setExamDate("2026-12-17");
        doc.setState(ExamState.SUMMARY);
        doc.setSummary(calculated());   // 검사 파일: 계산 당시 값(고치기 전)
        return doc;
    }

    private static ExamSummaryDto deepCopy(ExamSummaryDto dto) {
        return dto == null ? null : JSON.readValue(JSON.writeValueAsString(dto), ExamSummaryDto.class);
    }

    private static ExamDocument copy(ExamDocument doc) {
        return JSON.readValue(JSON.writeValueAsString(doc), ExamDocument.class);
    }

    private void given(ExamDocument doc) {
        when(exams.get(ID)).thenReturn(doc);
    }

    private static HttpStatus status(Throwable e) {
        assertThat(e).isInstanceOf(ApiException.class);
        return ((ApiException) e).getStatus();
    }

    /** 값과 자료형(Java 클래스)이 모든 깊이에서 같은지 */
    @SuppressWarnings("unchecked")
    static void assertSameValuesAndTypes(Object expected, Object actual, String path) {
        if (expected == null) {
            assertThat(actual).as(path).isNull();
            return;
        }
        assertThat(actual).as(path).isNotNull();
        if (!(expected instanceof Map) && !(expected instanceof List)) {
            assertThat(actual.getClass()).as(path + " 자료형").isEqualTo(expected.getClass());
        }
        if (expected instanceof Map<?, ?> em) {
            assertThat(actual).as(path).isInstanceOf(Map.class);
            Map<String, Object> am = (Map<String, Object>) actual;
            assertThat(new ArrayList<>(am.keySet())).as(path + " 키·순서").isEqualTo(new ArrayList<>(em.keySet()));
            em.forEach((k, v) -> assertSameValuesAndTypes(v, am.get(k), path + "." + k));
        } else if (expected instanceof List<?> el) {
            assertThat(actual).as(path).isInstanceOf(List.class);
            List<Object> al = (List<Object>) actual;
            assertThat(al).as(path + " 길이").hasSameSizeAs(el);
            for (int i = 0; i < el.size(); i++) {
                assertSameValuesAndTypes(el.get(i), al.get(i), path + "[" + i + "]");
            }
        } else {
            assertThat(actual).as(path).isEqualTo(expected);
        }
    }

    private static int leafCount(Object v) {
        if (v instanceof Map<?, ?> m) {
            return m.values().stream().mapToInt(ReportSummaryLinkTest::leafCount).sum();
        }
        return 1;
    }

    private static Map<String, Object> sectionsOf(ExamSummaryDto dto) {
        return new LinkedHashMap<>(dto.sections());
    }

    private static String wordText(ExamDocument doc) throws Exception {
        byte[] bytes = new DocxExporter(new CardImageRenderer(Path.of("../frontend/public/cards"))).export(doc);
        try (XWPFDocument d = new XWPFDocument(new ByteArrayInputStream(bytes));
             XWPFWordExtractor x = new XWPFWordExtractor(d)) {
            return x.getText();
        }
    }

    // ───────────────────────── 2·3·4: AI로 가는 값 ─────────────────────────

    @Nested
    @DisplayName("2·3·4. AI 서버로 보내는 요약표")
    class SentToAi {

        @Test
        @DisplayName("2. DB에서 조회한 수정 점수(R·EB·XA%·DEPI)가 AI에 전달되고, 검사 파일의 옛 값은 가지 않는다")
        void editedScoresFromDbAreSent() {
            db.set(edited());
            given(summaryExam());

            service.confirmSummary(ID);

            assertThat(sent).hasSize(1);
            Map<String, Object> m = sent.getFirst();
            assertThat((Map<String, Object>) m.get("core")).containsEntry("R", 20).containsEntry("EB", ratio(7, 4.0));
            assertThat((Map<String, Object>) m.get("mediation")).containsEntry("XA%", 0.12);
            Map<String, Object> depi = (Map<String, Object>) ((Map<String, Object>) m.get("specialIndices")).get("DEPI");
            assertThat(depi).containsEntry("score", 6).containsEntry("met", List.of("수정됨"));
            assertThat((Map<String, Object>) m.get("core")).doesNotContainEntry("R", 14).doesNotContainEntry("EB", ratio(3, 2.5));
            verify(summaries, times(2)).findByExamId(ID); // AI에 보내기 전, 저장 전 비교
        }

        @Test
        @DisplayName("3. 고치지 않은 지표도 빠짐없이 같은 값으로 전달된다(잎 개수·모든 값 비교)")
        void untouchedIndicatorsAreAllSent() {
            ExamSummaryDto edited = edited();
            db.set(edited);
            given(summaryExam());

            service.confirmSummary(ID);

            Map<String, Object> m = sent.getFirst();
            Map<String, Object> expected = JSON.readValue(JSON.writeValueAsString(sectionsOf(edited)), Map.class);
            assertThat(leafCount(m)).isEqualTo(leafCount(expected)).isEqualTo(leafCount(sectionsOf(calculated())));
            assertThat(m).isEqualTo(expected);
            // 고치지 않은 지표 몇 개를 직접 확인
            assertThat((Map<String, Object>) m.get("core")).containsEntry("L", 0.4).containsEntry("EBPer", "N/A")
                    .containsEntry("Adj D", "-");
            assertThat((Map<String, Object>) m.get("interpersonal")).containsKey("Fd").containsEntry("Fd", null);
            assertThat((Map<String, Object>) ((Map<String, Object>) m.get("fq")).get("MQual")).containsEntry("o", 2);
            assertThat((Map<String, Object>) ((Map<String, Object>) m.get("specialIndices")).get("HVI"))
                    .containsEntry("positive", false).containsEntry("met", List.of());
        }

        @Test
        @DisplayName("4. 14개 영역이 선언 순서대로 모두 가고, 영역 밖 키(note·confirmed·summaryId·examId)는 섞이지 않는다")
        void fourteenSectionsInOrder() {
            db.set(edited());
            given(summaryExam());
            AtomicReference<Map<String, Object>> raw = new AtomicReference<>();
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                raw.set(inv.getArgument(1));
                return new ReportAi.Draft("AI 초안", Map.of("핵심 / R", "20"), "fake-model", "report-v6");
            });

            service.confirmSummary(ID);

            assertThat(new ArrayList<>(raw.get().keySet())).isEqualTo(SECTIONS);
            assertThat(raw.get()).doesNotContainKeys("note", "confirmed", "summaryId", "examId");
        }

        @Test
        @DisplayName("4. DB 왕복(toEntity→JSON 칼럼→from) 뒤에도 14개 영역의 값과 Java 자료형이 그대로다(정수값 실수 1.0 포함)")
        void typesSurviveDbRoundTrip() {
            ExamSummaryDto source = calculated();
            db.set(source);
            given(summaryExam());
            AtomicReference<Map<String, Object>> raw = new AtomicReference<>();
            when(ai.draft(eq(ID), anyMap())).thenAnswer(inv -> {
                raw.set(inv.getArgument(1));
                return new ReportAi.Draft("AI 초안", Map.of("핵심 / R", "14"), "fake-model", "report-v6");
            });

            service.confirmSummary(ID);

            Map<String, Object> expected = sectionsOf(calculated());
            for (String sec : SECTIONS) {
                assertSameValuesAndTypes(expected.get(sec), raw.get().get(sec), sec);
            }
            assertThat(((Map<String, Object>) raw.get().get("mediation")).get("X-%")).isInstanceOf(Double.class);
            assertThat(((Map<String, Object>) raw.get().get("core")).get("R")).isInstanceOf(Integer.class);
        }

        @Test
        @DisplayName("4. 실제 ServerReportAi가 보내는 HTTP 본문에서도 14개 영역의 JSON 자료형(정수·실수·문자열·불리언·null·배열·객체)이 유지된다")
        void httpBodyKeepsJsonTypes() {
            RestClient.Builder b = RestClient.builder().baseUrl("http://ai");
            MockRestServiceServer server = MockRestServiceServer.bindTo(b).build();
            AtomicReference<String> body = new AtomicReference<>();
            server.expect(requestTo("http://ai/internal/reports/draft")).andExpect(req -> body.set(
                    ((org.springframework.mock.http.client.MockClientHttpRequest) req).getBodyAsString()))
                    .andRespond(withSuccess("""
                            {"content":"AI 초안","model":"m","promptVersion":"report-v6",
                             "evidenceScores":[{"section":"핵심","scores":[{"name":"R","value":20}]}]}""",
                            MediaType.APPLICATION_JSON));
            service = new ReportService(exams, new ServerReportAi(b.build()), summaries);
            db.set(edited());
            given(summaryExam());

            service.confirmSummary(ID);

            server.verify();
            JsonNode summary = JSON.readTree(body.get()).get("summary");
            JsonNode expected = JSON.valueToTree(sectionsOf(edited()));
            assertThat(summary).isEqualTo(expected);
            assertThat(summary.propertyNames()).containsExactlyElementsOf(SECTIONS);
            assertThat(summary.get("core").get("R").isInt()).isTrue();
            assertThat(summary.get("mediation").get("XA%").isDouble()).isTrue();
            assertThat(summary.get("mediation").get("X-%").isDouble()).isTrue();
            assertThat(summary.get("core").get("EB").isObject()).isTrue();
            assertThat(summary.get("core").get("EB").get("left").isInt()).isTrue();
            assertThat(summary.get("core").get("EB").get("right").isDouble()).isTrue();
            assertThat(summary.get("interpersonal").get("Fd").isNull()).isTrue();
            assertThat(summary.get("specialIndices").get("DEPI").get("positive").isBoolean()).isTrue();
            assertThat(summary.get("determinants").get("blends").isArray()).isTrue();
            assertThat(summary.get("fq").get("FQx").isObject()).isTrue();
        }
    }

    // ───────────────────────── 5·6·7·8: 저장·실패·DB 없음·note ─────────────────────────

    @Nested
    @DisplayName("5·6·7·8. 검사 파일 저장, 실패 시 보존, DB 요약표 없음, note·confirmed")
    class Persisting {

        @Test
        @DisplayName("5. 성공하면 AI에 보낸 최종 요약표가 검사 문서에 들어가 한 번 저장되고, 실제 암호화 파일로 읽어도 같다")
        void successStoresFinalSummaryInExamFile(@TempDir Path dir) {
            db.set(edited());
            ExamDocument doc = summaryExam();
            given(doc);
            ExamStorage storage = new ExamStorage(new AppProperties(dir.toString(), null, null, null, null),
                    new CryptoConverter(KEY));
            org.mockito.Mockito.doAnswer(inv -> {
                ExamDocument d = inv.getArgument(0);
                storage.write(ExamStorage.fileNameOf(null, d.getClientCode(), d.getId()), d);
                return null;
            }).when(exams).save(any());

            service.confirmSummary(ID);

            verify(exams, times(1)).save(doc);
            assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
            assertThat(sectionsOf(doc.getSummary())).isEqualTo(sent.getFirst());
            assertThat(doc.getSummary().isConfirmed()).isTrue();
            assertThat(doc.getSummary().getExamId()).isEqualTo(ID);
            assertThat(doc.getSummary().getSummaryId()).isEqualTo(1000L + ID);

            ExamDocument read = storage.read(ExamStorage.fileNameOf(null, "C-077", ID));
            Map<String, Object> expected = sectionsOf(edited());
            for (String sec : SECTIONS) {
                assertSameValuesAndTypes(expected.get(sec), read.getSummary().sections().get(sec), "file." + sec);
            }
            assertThat(read.getSummary().isConfirmed()).isTrue();
            assertThat(read.getSummary().getNote()).isEqualTo("계산표 주석: Lambda 수기 확인");
            assertThat(read.getReport().getText()).isEqualTo("AI 초안");
        }

        @Test
        @DisplayName("6. AI가 실패(RuntimeException→503)하면 검사 파일의 옛 요약표·상태·note·미확정이 그대로이고 저장하지 않는다")
        void aiFailureKeepsEverything() {
            db.set(edited());
            ExamDocument doc = summaryExam();
            ExamDocument before = copy(doc);
            given(doc);
            when(ai.draft(eq(ID), anyMap())).thenThrow(new IllegalStateException("timeout"));

            Throwable e = catchThrowable(() -> service.confirmSummary(ID));

            assertThat(status(e)).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(doc).isEqualTo(before);
            assertThat(doc.getSummary().getCore()).containsEntry("R", 14).containsEntry("EB", ratio(3, 2.5));
            assertThat(doc.getSummary().isConfirmed()).isFalse();
            assertThat(doc.getSummary().getNote()).isEqualTo("계산표 주석: Lambda 수기 확인");
            assertThat(doc.getReport()).isNull();
            assertThat(doc.getState()).isEqualTo(ExamState.SUMMARY);
            verify(exams, never()).save(any());
        }

        @ParameterizedTest(name = "AI 서버 {0}")
        @EnumSource(value = HttpStatus.class, names = {"INTERNAL_SERVER_ERROR", "OK"})
        @DisplayName("6. 실제 ServerReportAi 실패(서버 500 / 검증 실패 응답)도 검사 파일을 바꾸지 않고 잠금을 풀어 다시 시도할 수 있다")
        void serverFailureKeepsEverythingAndReleasesLock(HttpStatus kind) {
            RestClient.Builder b = RestClient.builder().baseUrl("http://ai");
            MockRestServiceServer server = MockRestServiceServer.bindTo(b).build();
            if (kind == HttpStatus.OK) {
                server.expect(requestTo("http://ai/internal/reports/draft")).andRespond(withSuccess("""
                        {"content":"AI 초안","model":"m","promptVersion":"v","evidenceScores":[]}""",
                        MediaType.APPLICATION_JSON));
            } else {
                server.expect(requestTo("http://ai/internal/reports/draft")).andRespond(withServerError());
            }
            server.expect(requestTo("http://ai/internal/reports/draft")).andRespond(withSuccess("""
                    {"content":"두 번째 초안","model":"m","promptVersion":"v",
                     "evidenceScores":[{"section":"핵심","scores":[{"name":"R","value":20}]}]}""",
                    MediaType.APPLICATION_JSON));
            service = new ReportService(exams, new ServerReportAi(b.build()), summaries);
            db.set(edited());
            ExamDocument doc = summaryExam();
            ExamDocument before = copy(doc);
            given(doc);

            Throwable e = catchThrowable(() -> service.confirmSummary(ID));
            assertThat(status(e)).isIn(HttpStatus.BAD_GATEWAY, HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(doc).isEqualTo(before);
            verify(exams, never()).save(any());

            service.confirmSummary(ID);   // 잠금이 풀려 있어야 한다
            assertThat(doc.getReport().getText()).isEqualTo("두 번째 초안");
            assertThat(doc.getSummary().getCore()).containsEntry("R", 20);
            server.verify();
        }

        @Test
        @DisplayName("7. DB에 요약표가 없으면 404, AI를 부르지 않고 검사 파일을 바꾸지 않으며 잠금을 푼다")
        void missingDbSummaryIs404WithoutAi() {
            db.set(null);
            ExamDocument doc = summaryExam();
            ExamDocument before = copy(doc);
            given(doc);

            Throwable e = catchThrowable(() -> service.confirmSummary(ID));

            assertThat(status(e)).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(e).hasMessage("저장된 구조적 요약을 찾을 수 없습니다.");
            verify(ai, never()).draft(anyLong(), anyMap());
            verify(exams, never()).save(any());
            assertThat(doc).isEqualTo(before);

            db.set(edited());              // 잠금이 남아 있으면 409가 난다
            service.confirmSummary(ID);
            assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
        }

        @Test
        @DisplayName("8. 성공 시 검사 파일의 note는 유지, confirmed는 true. DB 값에는 note가 없어도 지워지지 않는다")
        void noteKeptConfirmedTrue() {
            db.set(edited());
            ExamDocument doc = summaryExam();
            given(doc);

            service.confirmSummary(ID);

            assertThat(doc.getSummary().getNote()).isEqualTo("계산표 주석: Lambda 수기 확인");
            assertThat(doc.getSummary().isConfirmed()).isTrue();
            assertThat(sent.getFirst()).doesNotContainKeys("note", "confirmed");
        }

        @Test
        @DisplayName("8. 요약표로 돌아갔다가 다시 생성해도 note가 이어지고, 돌아가면 confirmed=false, 재생성하면 true")
        void noteSurvivesBackAndRegenerate() {
            db.set(edited());
            ExamDocument doc = summaryExam();
            given(doc);

            service.confirmSummary(ID);
            service.backToSummary(ID);
            assertThat(doc.getSummary().isConfirmed()).isFalse();
            assertThat(doc.getSummary().getNote()).isEqualTo("계산표 주석: Lambda 수기 확인");
            service.confirmSummary(ID);

            assertThat(doc.getSummary().getNote()).isEqualTo("계산표 주석: Lambda 수기 확인");
            assertThat(doc.getSummary().isConfirmed()).isTrue();
        }

        @Test
        @DisplayName("8. 검사 파일 note가 null이면 null로 남는다(빈 값을 지어내지 않는다)")
        void nullNoteStaysNull() {
            db.set(edited());
            ExamDocument doc = summaryExam();
            doc.getSummary().setNote(null);
            given(doc);

            service.confirmSummary(ID);

            assertThat(doc.getSummary().getNote()).isNull();
        }
    }

    // ───────────────────────── 9·10: Word ─────────────────────────

    @Nested
    @DisplayName("9·10. Word 내려받기의 요약표 출처")
    class Download {

        @Test
        @DisplayName("9. SUMMARY 단계: DB 최신 점수로 Word를 만든다. note·미확정은 유지, 저장은 하지 않는다")
        void summaryStageUsesDb() throws Exception {
            db.set(edited());
            ExamDocument doc = summaryExam();
            given(doc);

            ExamDocument out = service.forDownload(ID);

            assertThat(out.getSummary().getCore()).containsEntry("R", 20).containsEntry("EB", ratio(7, 4.0));
            assertThat(out.getSummary().getNote()).isEqualTo("계산표 주석: Lambda 수기 확인");
            assertThat(out.getSummary().isConfirmed()).isFalse();
            verify(exams, never()).save(any());
            verify(summaries, never()).save(any());

            String text = wordText(out);
            assertThat(text).containsPattern("EB\\s+7:4").containsPattern("XA%\\s+0\\.12").contains("계산표 주석: Lambda 수기 확인");
            assertThat(text).doesNotContain("3:2.5").doesNotContain("0.86");
        }

        // [정책 변경 2026-12-18, PR #44 리뷰 반영] 이전 이름 summaryStageWithoutDbIs404, 이전 기대: 404.
        //   DB 요약표가 없는 기존 검사(V6 이전 생성)는 Word를 내려받을 수 있게 검사 문서의 요약표를 그대로 쓴다.
        //   같은 준비(SUMMARY, DB 행 없음)에서 404 대신 '검사 문서 값 사용 + 아무것도 바꾸지 않음'을 확인한다.
        @Test
        @DisplayName("9. [정책 변경] SUMMARY 단계인데 DB 요약표가 없으면 검사 문서의 요약표로 Word를 만든다(404 아님). 저장·AI 호출 없음")
        void summaryStageWithoutDbUsesExamFileSummary() throws Exception {
            db.set(null);
            ExamDocument doc = summaryExam();
            ExamDocument before = copy(doc);
            given(doc);

            ExamDocument out = service.forDownload(ID);

            assertThat(out).isSameAs(doc);
            assertThat(out).isEqualTo(before);                       // 검사 문서 전체가 그대로(상태·요약표·note·미확정)
            assertThat(out.getState()).isEqualTo(ExamState.SUMMARY);
            assertThat(out.getSummary().getCore()).containsEntry("R", 14).containsEntry("EB", ratio(3, 2.5));
            assertThat(out.getSummary().getNote()).isEqualTo("계산표 주석: Lambda 수기 확인");
            assertThat(out.getSummary().isConfirmed()).isFalse();
            assertThat(out.getReport()).isNull();
            verify(summaries, times(1)).findByExamId(ID);
            verify(summaries, never()).save(any());
            verify(exams, never()).save(any());
            verify(ai, never()).draft(anyLong(), anyMap());

            String text = wordText(out);
            assertThat(text).containsPattern("EB\\s+3:2\\.5").containsPattern("XA%\\s+0\\.86")
                    .contains("계산표 주석: Lambda 수기 확인");
            assertThat(text).doesNotContain("7:4").doesNotContain("0.12");
        }

        @Test
        @DisplayName("9. [정책 변경] DB 요약표 없이 Word를 받은 뒤에도 점수 확정(AI 보고서 생성)은 그대로 404, AI 호출·저장 없음")
        void fallbackDownloadDoesNotChangeConfirm404() throws Exception {
            db.set(null);
            ExamDocument doc = summaryExam();
            ExamDocument before = copy(doc);
            given(doc);

            service.forDownload(ID);
            Throwable e = catchThrowable(() -> service.confirmSummary(ID));

            assertThat(status(e)).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(e).hasMessage("저장된 구조적 요약을 찾을 수 없습니다.");
            verify(ai, never()).draft(anyLong(), anyMap());
            verify(exams, never()).save(any());
            assertThat(doc).isEqualTo(before);
        }

        @Test
        @DisplayName("9. [정책 변경] 대체는 그 요청에만: 나중에 DB 요약표가 생기면 다음 Word부터 DB 최신 값을 쓴다")
        void fallbackIsNotStickyWhenDbAppears() throws Exception {
            db.set(null);
            given(summaryExam());
            assertThat(wordText(service.forDownload(ID))).containsPattern("EB\\s+3:2\\.5");

            db.set(edited());
            given(summaryExam());                                      // 검사 파일을 새로 읽는 것과 같다
            assertThat(wordText(service.forDownload(ID))).containsPattern("EB\\s+7:4").doesNotContain("3:2.5");
            verify(exams, never()).save(any());
        }

        @Test
        @DisplayName("9. [정책 변경] DB 조회 예외는 숨기지 않고 그대로 전파한다(검사 문서 값으로 대체하지 않음, 저장 없음)")
        void dbLookupErrorPropagates() {
            ExamDocument doc = summaryExam();
            ExamDocument before = copy(doc);
            given(doc);
            RuntimeException boom = new org.springframework.dao.DataAccessResourceFailureException("H2 연결 끊김(시험)");
            when(summaries.findByExamId(ID)).thenThrow(boom);

            Throwable e = catchThrowable(() -> service.forDownload(ID));

            assertThat(e).isSameAs(boom);
            assertThat(e).isNotInstanceOf(ApiException.class);
            assertThat(doc).isEqualTo(before);
            verify(exams, never()).save(any());
            verify(ai, never()).draft(anyLong(), anyMap());
        }

        @Test
        @DisplayName("9. [정책 변경] DB 행은 있는데 JSON 칼럼 변환이 실패하면 예외를 전파한다(404로 바꾸거나 검사 문서 값으로 대체하지 않음)")
        void conversionErrorPropagates() {
            ExamDocument doc = summaryExam();
            ExamDocument before = copy(doc);
            given(doc);
            com.inksight.score.ExamSummary broken = ReportSummaryTestSupport.entityOf(ID, edited());
            broken.setCore("{깨진 JSON");
            when(summaries.findByExamId(ID)).thenReturn(broken);

            Throwable e = catchThrowable(() -> service.forDownload(ID));

            assertThat(e).as("변환 예외가 그대로 나와야 한다").isNotNull().isNotInstanceOf(ApiException.class);
            assertThat(doc).isEqualTo(before);
            verify(exams, never()).save(any());
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
        @DisplayName("10. REPORT/COMPLETE: 생성 뒤 DB 요약표가 사라져도 DB를 조회하지 않고 AI 생성 당시 스냅샷으로 Word를 만든다")
        void reportStagesIgnoreMissingDb(ExamState target) throws Exception {
            db.set(edited());
            ExamDocument doc = summaryExam();
            given(doc);
            service.confirmSummary(ID);
            if (target == ExamState.COMPLETE) {
                service.confirm(ID);
            }
            ExamDocument snapshot = copy(doc);
            db.set(null);
            org.mockito.Mockito.clearInvocations(summaries, exams, ai);

            ExamDocument out = service.forDownload(ID);

            assertThat(out).isEqualTo(snapshot);
            verify(summaries, never()).findByExamId(anyLong());
            verify(exams, never()).save(any());
            verify(ai, never()).draft(anyLong(), anyMap());
            assertThat(wordText(out)).containsPattern("EB\\s+7:4").containsPattern("XA%\\s+0\\.12");
        }

        @Test
        @DisplayName("9. SUMMARY 단계라도 검사 문서에 요약표가 없으면 DB를 조회하지 않는다(기존 조건 유지)")
        void summaryStageWithoutFileSummarySkipsDb() {
            db.set(edited());
            ExamDocument doc = summaryExam();
            doc.setSummary(null);
            given(doc);

            ExamDocument out = service.forDownload(ID);

            assertThat(out.getSummary()).isNull();
            verify(summaries, never()).findByExamId(anyLong());
            verify(exams, never()).save(any());
        }

        @ParameterizedTest(name = "{0}")
        @EnumSource(value = ExamState.class, names = {"REPORT", "COMPLETE"})
        @DisplayName("10. REPORT/COMPLETE: AI 생성 당시의 최종 점수로 Word를 만든다(그 뒤 DB가 바뀌어도, DB를 조회하지 않는다)")
        void reportStagesUseScoresAtGeneration(ExamState target) throws Exception {
            db.set(edited());                 // AI 생성 당시: EB 7:4, XA% 0.12
            ExamDocument doc = summaryExam();
            given(doc);
            service.confirmSummary(ID);
            if (target == ExamState.COMPLETE) {
                service.confirm(ID);
            }
            ExamSummaryDto later = edited();  // 생성 뒤 DB가 바뀜
            later.getCore().put("EB", ratio(9, 9));
            later.getMediation().put("XA%", 0.33);
            db.set(later);
            org.mockito.Mockito.clearInvocations(summaries);

            ExamDocument out = service.forDownload(ID);

            assertThat(out.getState()).isEqualTo(target);
            assertThat(out.getSummary().getCore()).containsEntry("EB", ratio(7, 4.0));
            assertThat(sectionsOf(out.getSummary())).isEqualTo(sent.getFirst());
            verify(summaries, never()).findByExamId(anyLong());
            String text = wordText(out);
            assertThat(text).containsPattern("EB\\s+7:4").containsPattern("XA%\\s+0\\.12").doesNotContain("9:9").doesNotContain("0.33");
        }

        @Test
        @DisplayName("10. 확정 해제(COMPLETE→REPORT)한 뒤에도 AI 생성 당시 점수를 유지한다")
        void reopenKeepsScoresAtGeneration() throws Exception {
            db.set(edited());
            ExamDocument doc = summaryExam();
            given(doc);
            service.confirmSummary(ID);
            service.confirm(ID);
            service.reopen(ID);
            ExamSummaryDto later = edited();
            later.getCore().put("EB", ratio(9, 9));
            db.set(later);

            assertThat(wordText(service.forDownload(ID))).containsPattern("EB\\s+7:4").doesNotContain("9:9");
        }

        @Test
        @DisplayName("9. 요약표로 돌아가면(SUMMARY) 다시 DB 최신 점수를 쓴다")
        void backToSummaryUsesDbAgain() throws Exception {
            db.set(edited());
            ExamDocument doc = summaryExam();
            given(doc);
            service.confirmSummary(ID);
            service.backToSummary(ID);
            ExamSummaryDto later = edited();
            later.getCore().put("EB", ratio(9, 9));
            db.set(later);

            assertThat(wordText(service.forDownload(ID))).containsPattern("EB\\s+9:9").doesNotContain("7:4");
        }
    }

    // ───────────────────────── 11: 회귀 ─────────────────────────

    @Nested
    @DisplayName("11. 보고서 저장·확정·재개 회귀")
    class Regression {

        @Test
        @DisplayName("저장·확정·재개·다시 저장 동안 DB를 조회하지 않고, 요약표(생성 당시 값)·note·confirmed가 바뀌지 않는다")
        void saveConfirmReopenDoNotTouchSummary() {
            db.set(edited());
            ExamDocument doc = summaryExam();
            given(doc);
            service.confirmSummary(ID);
            ExamSummaryDto atGeneration = deepCopy(doc.getSummary());
            org.mockito.Mockito.clearInvocations(summaries, exams);

            service.saveText(ID, "고친 보고서");
            service.confirm(ID);
            assertThat(doc.getState()).isEqualTo(ExamState.COMPLETE);
            assertThat(doc.getReport().isConfirmed()).isTrue();
            service.reopen(ID);
            assertThat(doc.getState()).isEqualTo(ExamState.REPORT);
            assertThat(doc.getReport().isConfirmed()).isFalse();
            service.saveText(ID, "다시 고친 보고서");

            assertThat(doc.getReport().getText()).isEqualTo("다시 고친 보고서");
            assertThat(doc.getReport().getAiDraft()).isEqualTo("AI 초안");
            assertThat(doc.getSummary()).isEqualTo(atGeneration);
            assertThat(doc.getSummary().isConfirmed()).isTrue();
            verify(summaries, never()).findByExamId(anyLong());
            verify(exams, times(4)).save(doc);
        }

        @Test
        @DisplayName("REPORT 단계 검사에 다시 confirmSummary를 부르면 409이고 DB도 AI도 건드리지 않는다")
        void confirmSummaryOutsideSummaryStillConflict() {
            db.set(edited());
            ExamDocument doc = summaryExam();
            given(doc);
            service.confirmSummary(ID);
            org.mockito.Mockito.clearInvocations(summaries, ai);

            assertThat(status(catchThrowable(() -> service.confirmSummary(ID)))).isEqualTo(HttpStatus.CONFLICT);
            verify(summaries, never()).findByExamId(anyLong());
            verify(ai, never()).draft(anyLong(), anyMap());
        }
    }
}
