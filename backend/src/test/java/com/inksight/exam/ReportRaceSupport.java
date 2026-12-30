package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** #187 독립 검증용 공통 도구. 먼저 온 요청을 검사를 읽은 직후 멈춰 두고 다른 요청을 보낸다. */
abstract class ReportRaceSupport extends ExamReportTestSupport {
    static final String NEXT = "나중에 저장한 본문";
    static final long HOLD_MS = 700; // H2 잠금 대기(2초)보다 충분히 짧게

    @MockitoSpyBean ExamService spied;

    record Req(String method, String path, Object body) {}
    record Res(int status, String body) {}
    /** waited: 앞 요청이 멈춘 동안 뒤 요청이 끝나지 못했다 */
    record Pair(Res first, Res second, boolean waited) {
        List<Integer> codes() { return List.of(first.status(), second.status()); }
    }

    static Req save(String text) { return new Req("PUT", "/report", Map.of("text", text, "baseText", DRAFT)); }
    static Req post(String path) { return new Req("POST", path, null); }
    static final Req CONFIRM = post("/report/confirm");

    Res send(long id, Req r) {
        try {
            MockHttpServletResponse res = call(owner, r.method(), "/api/exams/" + id + r.path(), r.body());
            return new Res(res.getStatus(), res.getContentAsString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    CompletableFuture<Res> async(long id, Req r) {
        return CompletableFuture.supplyAsync(() -> send(id, r), t -> new Thread(t).start());
    }

    final AtomicReference<Thread> slow = new AtomicReference<>();

    Pair overlap(long id, Req first, Req second) throws Exception {
        AtomicBoolean held = new AtomicBoolean();
        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        Mockito.doAnswer(call -> {
            Object doc = call.callRealMethod();
            if (Thread.currentThread() == slow.get() && held.compareAndSet(false, true)) {
                read.countDown();
                go.await(10, TimeUnit.SECONDS);
            }
            return doc;
        }).when(spied).get(id);
        CompletableFuture<Res> a = CompletableFuture.supplyAsync(() -> {
            slow.set(Thread.currentThread());
            return send(id, first);
        }, t -> new Thread(t).start());
        assertThat(read.await(10, TimeUnit.SECONDS)).as("먼저 온 요청이 검사를 읽었다").isTrue();
        CompletableFuture<Res> b = async(id, second);
        boolean waited = false;
        try {
            b.get(HOLD_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            waited = true;
        }
        go.countDown();
        return new Pair(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS), waited);
    }

    /** DB, 다시 조회한 화면 자료, 기록 파일이 모두 같은 결과를 말하는지 */
    void assertFinal(long id, ExamState state, String text, boolean confirmed) throws Exception {
        assertThat(state(id)).isEqualTo(state);
        ExamDocument.Report r = reports.find(id).orElseThrow();
        assertThat(r.getText()).isEqualTo(text);
        assertThat(r.isConfirmed()).isEqualTo(confirmed);
        assertThat(r.getAiDraft()).isEqualTo(DRAFT);
        assertThat(count(id)).isEqualTo(1);
        var seen = analysis(id);
        assertThat(seen.get("state").asString()).isEqualTo(state.name());
        assertThat(seen.get("report").get("text").asString()).isEqualTo(text);
        assertThat(fileJson(id).get("state").asString()).as("기록 파일의 단계").isEqualTo(state.name());
        assertThat(fileJson(id).get("report").isNull()).isTrue();
    }
}
