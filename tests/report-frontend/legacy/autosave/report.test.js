import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import React from "react";
import { render, screen, fireEvent, act, cleanup } from "@testing-library/react";
import { createServer, makeDoc } from "./fakeServer.js";

const g = globalThis;
g.IS_REACT_ACT_ENVIRONMENT = true;
vi.mock("@/lib/api", () => ({ api: new Proxy({}, { get: (_, k) => g.__server.api[k] }) }));
vi.mock("@/components/Toast", () => ({ useToast: () => g.__toast }));
vi.mock("next/navigation", () => ({ useParams: () => ({ id: String(g.__id) }) }));
vi.mock("next/link", () => ({ default: ({ children, href, ...p }) => React.createElement("a", { href, ...p }, children) }));
vi.mock("@/components/ExamSteps", () => ({ default: () => null }));
vi.mock("@/components/TopBar", () => ({ default: () => null }));
vi.mock("@/components/ReplaceWordsModal", () => ({ default: () => null }));
vi.mock("@/app/exams/[id]/analysis/CodingSection", () => ({ default: () => null }));

const { default: AnalysisPage } = await import("@/app/exams/[id]/analysis/page.js");

let server, toasts, view;
const tick = async (ms = 0) => {
  // React가 실제 브라우저처럼 중간 렌더·effect를 반영하도록 10ms 단위로 나눠 진행
  if (ms === 0) { await act(() => vi.advanceTimersByTimeAsync(0)); return; }
  for (let left = ms; left > 0; left -= 10) await act(() => vi.advanceTimersByTimeAsync(Math.min(10, left)));
};
const ta = () => screen.getByRole("textbox");
const type = (v) => act(() => { fireEvent.change(ta(), { target: { value: v } }); });
const pill = () => {
  const el = screen.queryByText(/자동 저장됨|저장 실패|저장 대기/);
  return el ? el.textContent.trim() : null;
};
const click = (name) => act(() => { fireEvent.click(screen.getByRole("button", { name })); });
const saves = () => server.sent("saveReport").map((l) => l.arg);
const errToasts = () => toasts.filter((t) => t[1] === "error").map((t) => t[0]);

async function mount(docs, id = 1) {
  server = createServer();
  docs.forEach((d) => (server.docs[d.id] = d));
  g.__server = server; g.__id = id;
  view = render(React.createElement(AnalysisPage));
  await tick(0);
}

beforeEach(() => {
  vi.useFakeTimers();
  toasts = [];
  g.__toast = (m, k = "info") => toasts.push([m, k]);
  window.confirm = vi.fn(() => true);
  window.scrollTo = () => {};
  Element.prototype.scrollIntoView = () => {};
});
afterEach(() => { cleanup(); vi.useRealTimers(); });

// ───────────── 1. 기본 자동 저장 ─────────────
describe("1. 기본 자동 저장", () => {
  it("1-1 수정 후 800ms에 저장(799ms에는 미전송)", async () => {
    await mount([makeDoc(1)]);
    await type("가");
    await tick(799);
    expect(saves()).toEqual([]);
    await tick(1);
    expect(saves()).toEqual(["가"]);
    await tick(0);
    expect(server.docs[1].report.text).toBe("가");
    expect(pill()).toBe("✓ 자동 저장됨");
  });

  it("1-2 연속 입력(300ms 간격 10회)은 마지막 입력 800ms 뒤 1회만 저장", async () => {
    await mount([makeDoc(1)]);
    let v = "";
    for (let i = 0; i < 10; i++) { v += i; await type(v); await tick(300); }
    expect(saves()).toEqual([]);
    await tick(500);
    expect(saves()).toEqual(["0123456789"]);
  });

  it("1-3 새로고침(언마운트 후 재조회) 시 저장 내용 유지", async () => {
    await mount([makeDoc(1)]);
    await type("새로고침 전 수정");
    await tick(800); await tick(0);
    cleanup();
    view = render(React.createElement(AnalysisPage));
    await tick(0);
    expect(ta().value).toBe("새로고침 전 수정");
    expect(server.sent("getAnalysis").length).toBe(2);
  });
});

// ───────────── 2. 저장 요청 충돌 ─────────────
describe("2. 저장 요청 충돌", () => {
  it("2-1/2-2 지연 중 추가 수정: 동시 전송 없이 순차 실행, 최종=최신", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("A"); await tick(800);
    expect(saves()).toEqual(["A"]);
    await type("AB"); await tick(800);
    expect(saves()).toEqual(["A"]);           // A 응답 전에는 B를 보내지 않는다
    await act(async () => server.take("saveReport").ok()); await tick(0);
    expect(saves()).toEqual(["A", "AB"]);
    await act(async () => server.take("saveReport").ok()); await tick(0);
    expect(server.maxInFlightSave).toBe(1);
    expect(server.docs[1].report.text).toBe("AB");
    expect(pill()).toBe("✓ 자동 저장됨");
  });

  it("2-3 오래된 대기 요청(B)은 건너뛰고 최신(C)만 전송", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("A"); await tick(800);
    await type("AB"); await tick(800);       // B는 큐에서 대기
    await type("ABC"); await tick(800);      // C도 큐에서 대기
    await act(async () => server.take().ok()); await tick(0);
    expect(saves()).toEqual(["A", "ABC"]);   // B는 건너뜀
    await act(async () => server.take().ok()); await tick(0);
    expect(server.docs[1].report.text).toBe("ABC");
    expect(ta().value).toBe("ABC");
  });

  it("2-4 지연 응답(자동, 2.5초)에서도 빠른 연속 수정 후 최종 내용 일치", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { delay: 2500 };
    let v = "";
    for (let i = 0; i < 20; i++) { v += "x"; await type(v); await tick(i % 3 === 0 ? 900 : 200); }
    await tick(20000);
    expect(server.maxInFlightSave).toBe(1);
    expect(server.docs[1].report.text).toBe(v);
    expect(pill()).toBe("✓ 자동 저장됨");
  });
});

// ───────────── 3. 저장 상태 표시 ─────────────
describe("3. 저장 상태 표시", () => {
  it("3-1 저장 대기 → 자동 저장됨 → 저장 실패 표시", async () => {
    await mount([makeDoc(1)]);
    expect(pill()).toBe("✓ 자동 저장됨");
    await type("A");
    expect(pill()).toBe("저장 대기");
    await tick(800); await tick(0);
    expect(pill()).toBe("✓ 자동 저장됨");
    server.mode.saveReport = { fail: "서버 오류" };
    await type("AB"); await tick(800); await tick(0);
    expect(pill()).toBe("저장 실패");
    expect(errToasts()).toEqual(["서버 오류"]);
  });

  it("3-2 이전 요청(A) 성공이 최신(B) 저장됨으로 표시되지 않음", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("A"); await tick(800);
    await type("AB");                         // B 타이머 대기 중
    await act(async () => server.take().ok()); await tick(0);
    expect(pill()).toBe("저장 대기");
    await tick(800);
    expect(pill()).toBe("저장 대기");         // B 전송 중
    await act(async () => server.take().ok()); await tick(0);
    expect(pill()).toBe("✓ 자동 저장됨");
  });

  it("3-2b 이전 요청(A) 실패는 최신(B) 진행 중에 실패로 표시/알림하지 않음", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("A"); await tick(800);
    await type("AB"); await tick(800);
    await act(async () => server.take().fail("A 실패")); await tick(0);
    expect(pill()).toBe("저장 대기");
    expect(errToasts()).toEqual([]);
    await act(async () => server.take().ok()); await tick(0);
    expect(pill()).toBe("✓ 자동 저장됨");
    expect(server.docs[1].report.text).toBe("AB");
  });

  it("3-3 저장 실패 후 다시 수정하면 정상 저장", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "네트워크 오류" };
    await type("A"); await tick(800); await tick(0);
    expect(pill()).toBe("저장 실패");
    server.mode.saveReport = "auto";
    await type("AB");
    expect(pill()).toBe("저장 대기");
    await tick(800); await tick(0);
    expect(pill()).toBe("✓ 자동 저장됨");
    expect(server.docs[1].report.text).toBe("AB");
  });

  it("3-4 (관찰) 실패 후 추가 수정이 없으면 재시도 없이 실패 상태 유지", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "네트워크 오류" };
    await type("A"); await tick(800); await tick(0);
    server.mode.saveReport = "auto";
    await tick(60000);
    expect(saves()).toEqual(["A"]);
    expect(pill()).toBe("저장 실패");
    expect(server.docs[1].report.text).toBe("AI 초안 1");
  });
});

// ───────────── 4. 보고서 확정 ─────────────
describe("4. 보고서 확정", () => {
  it("4-1/4-2 자동 저장 진행 중 확정: 기존 저장 완료 후 최신 저장 → 확정", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual"; server.mode.confirmReport = "manual";
    await type("A"); await tick(800);         // A 전송 중
    await type("AB");                         // 타이머 대기
    await click("보고서 확정");
    await tick(2000);                         // 타이머는 지워져 있어야 함
    expect(saves()).toEqual(["A"]);
    expect(server.sent("confirmReport")).toHaveLength(0);
    expect(ta().disabled).toBe(true);
    await act(async () => server.take("saveReport").ok()); await tick(0);
    expect(saves()).toEqual(["A", "AB"]);
    expect(server.sent("confirmReport")).toHaveLength(0);
    await act(async () => server.take("saveReport").ok()); await tick(0);
    expect(server.sent("confirmReport")).toHaveLength(1);
    await act(async () => server.take("confirmReport").ok()); await tick(0);
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(server.docs[1].report.text).toBe("AB");
    expect(screen.getByText("AB")).toBeTruthy();         // 읽기 화면
    expect(toasts.some(([m]) => m.includes("확정했습니다"))).toBe(true);
    const order = server.log.filter((l) => l.t === "send").map((l) => l.name + ":" + (l.arg ?? ""));
    expect(order).toEqual(["getAnalysis:", "saveReport:A", "saveReport:AB", "confirmReport:"]);
  });

  it("4-1b 큐에 대기 중인 오래된 요청은 확정 시 건너뜀", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("A"); await tick(800);
    await type("AB"); await tick(800);        // B 큐 대기
    await type("ABC");
    await click("보고서 확정");
    await act(async () => server.take().ok()); await tick(0);
    await act(async () => server.take().ok()); await tick(0);
    expect(saves()).toEqual(["A", "ABC"]);
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(server.docs[1].report.text).toBe("ABC");
  });

  it("4-3 최종 저장 실패 시 확정 요청을 보내지 않음, 4-5 입력 다시 가능", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "저장 실패함" };
    await type("최종");
    await click("보고서 확정");
    await tick(0); await tick(0);
    expect(server.sent("confirmReport")).toHaveLength(0);
    expect(server.docs[1].state).toBe("REPORT");
    expect(pill()).toBe("저장 실패");
    expect(errToasts()).toEqual(["저장 실패함"]);
    expect(ta().disabled).toBe(false);
    await type("최종 수정");                   // 확정 실패 후 입력 가능
    expect(ta().value).toBe("최종 수정");
  });

  it("4-4 확정 실패 후 재시도 성공", async () => {
    await mount([makeDoc(1)]);
    server.mode.confirmReport = { fail: "확정 서버 오류" };
    await type("본문");
    await click("보고서 확정"); await tick(0); await tick(0);
    expect(server.docs[1].state).toBe("REPORT");
    expect(server.docs[1].report.text).toBe("본문");      // 저장은 성공
    const pillAfterConfirmFail = pill();
    server.mode.confirmReport = "auto";
    await click("보고서 확정"); await tick(0); await tick(0);
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(server.docs[1].report.text).toBe("본문");
    // 관찰용 기록
    g.__obs = { pillAfterConfirmFail };
    expect(pillAfterConfirmFail).toBe("저장 실패");       // 실제 표시값 기록(아래 리포트 참고)
  });

  it("4-5 확정 진행 중 입력창·버튼 비활성화, 입력 무시, 중복 확정 방지", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("X");
    await click("보고서 확정");
    expect(ta().disabled).toBe(true);
    expect(screen.getByRole("button", { name: "보고서 확정" }).disabled).toBe(true);
    await act(() => { fireEvent.change(ta(), { target: { value: "확정 중 입력" } }); });
    expect(ta().value).toBe("X");
    await act(() => { fireEvent.click(screen.getByRole("button", { name: "보고서 확정" })); });
    await act(async () => server.take().ok()); await tick(0); await tick(0);
    expect(server.sent("confirmReport")).toHaveLength(1);
    expect(server.docs[1].report.text).toBe("X");
  });
});

// ───────────── 5. 상태 변경 ─────────────
describe("5. 상태 변경", () => {
  it("5-1 다른 검사로 이동(id 변경, 페이지 유지): 예약된 저장 제거", async () => {
    await mount([makeDoc(1), makeDoc(2)]);
    await type("1번 검사 수정");
    g.__id = 2;
    view.rerender(React.createElement(AnalysisPage));
    await tick(0);
    expect(ta().value).toBe("AI 초안 2");
    await tick(3000);
    expect(saves()).toEqual([]);              // 1번·2번 어느 쪽도 저장 안 됨
    expect(server.docs[1].report.text).toBe("AI 초안 1");   // ← 800ms 안 입력은 유실
    expect(server.docs[2].report.text).toBe("AI 초안 2");
  });

  it("5-1b 이동 직전 진행 중이던 저장은 원래 검사(1번)에만 반영, 새 화면 상태 영향 없음", async () => {
    await mount([makeDoc(1), makeDoc(2)]);
    server.mode.saveReport = "manual";
    await type("1번 수정"); await tick(800);
    g.__id = 2; view.rerender(React.createElement(AnalysisPage)); await tick(0);
    await act(async () => server.take().fail("늦은 실패")); await tick(0);
    expect(errToasts()).toEqual([]);
    expect(pill()).toBe("✓ 자동 저장됨");
    expect(server.sent("saveReport")[0].id).toBe(1);
  });

  it("5-2 요약표 복귀: 예약·대기 저장 무효화, 늦은 409 응답 알림 없음", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("A"); await tick(800);         // A 전송 중(서버 미처리)
    await type("AB"); await tick(800);        // B 큐 대기
    await type("ABC");                        // C 타이머 대기
    await click("점수 다시 고치기"); await tick(0);
    expect(server.docs[1].state).toBe("SUMMARY");
    expect(screen.queryByRole("textbox")).toBeNull();
    await act(async () => server.take().ok()); await tick(3000);   // A는 서버에서 409
    expect(saves()).toEqual(["A"]);           // B, C 미전송
    expect(errToasts()).toEqual([]);
    expect(server.log.find((l) => l.t === "fail")?.msg).toBe("보고서 작성 단계가 아닙니다.");
  });

  it("5-3 보고서 재생성 후: 이전 세션 저장 요청이 새 초안 화면·상태에 영향 없음", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("옛 보고서"); await tick(800);  // 전송됐지만 서버 처리 지연
    await click("점수 다시 고치기"); await tick(0);
    await click("점수 확정"); await tick(0);
    expect(ta().value).toBe("새 AI 초안 #1");
    expect(pill()).toBe("✓ 자동 저장됨");
    await act(async () => server.take().ok()); await tick(0);   // 지연된 옛 요청이 이제 서버에 도착
    expect(ta().value).toBe("새 AI 초안 #1");                  // 화면은 그대로
    expect(errToasts()).toEqual([]);
    g.__obs53 = server.docs[1].report.text;   // 서버 저장값 관찰
  });

  it("5-3b 재생성 후 새로 쓴 내용은 정상 저장", async () => {
    await mount([makeDoc(1)]);
    await click("점수 다시 고치기"); await tick(0);
    await click("점수 확정"); await tick(0);
    await type("새 초안 수정"); await tick(800); await tick(0);
    expect(server.docs[1].report.text).toBe("새 초안 수정");
    expect(pill()).toBe("✓ 자동 저장됨");
  });

  it("5-4 언마운트(화면 이동) 시 타이머 제거, 이후 저장·setState 없음", async () => {
    const err = vi.spyOn(console, "error").mockImplementation(() => {});
    await mount([makeDoc(1)]);
    await type("떠나기 직전 입력");
    expect(vi.getTimerCount()).toBeGreaterThan(0);
    cleanup();
    await tick(5000);
    expect(saves()).toEqual([]);
    expect(vi.getTimerCount()).toBe(0);
    expect(err).not.toHaveBeenCalled();
    err.mockRestore();
  });

  it("5-4b 언마운트 시 진행 중 요청 응답은 무시(알림 없음)", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("A"); await tick(800);
    cleanup();
    await act(async () => server.take().fail("x")); await tick(0);
    expect(errToasts()).toEqual([]);
  });

  it("5-5 진행 중 저장과 요약표 복귀 요청이 동시에 서버로 나감(프런트에서 직렬화 안 됨)", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual"; server.mode.reopenSummary = "manual";
    await type("A"); await tick(800);
    await act(() => { fireEvent.click(screen.getByRole("button", { name: "점수 다시 고치기" })); });
    await tick(0);
    const outstanding = server.pending.map((p) => p.name).sort();
    expect(outstanding).toEqual(["reopenSummary", "saveReport"]);
    // 서버가 reopen → save 순으로 처리하면 save는 409, save → reopen 순이면 정상: 순서는 서버/네트워크에 달림
    await act(async () => server.take("reopenSummary").ok()); await tick(0);
    await act(async () => server.take("saveReport").ok()); await tick(0);
    expect(server.docs[1].state).toBe("SUMMARY");
  });

  it("5-5b 타이머 대기 중 요약 복귀 요청이 길어지면, 복귀 요청 진행 중에 자동 저장이 발사됨", async () => {
    await mount([makeDoc(1)]);
    server.mode.reopenSummary = "manual";
    server.mode.saveReport = "manual";
    await type("A");                          // 타이머 대기
    await click("점수 다시 고치기");          // busy=true 이지만 타이머는 살아 있음
    await tick(800);
    g.__obs55b = saves();
    await act(async () => server.take("reopenSummary").ok()); await tick(0);
    await act(async () => server.pending.length && server.take("saveReport").ok()); await tick(0);
    expect(server.docs[1].state).toBe("SUMMARY");
  });
});

// ───────────── 6. 회귀 ─────────────
describe("6. 기존 기능 회귀", () => {
  it("6-1 AI 초안 복원(확인 → 초안으로, 자동 저장 / 취소 → 변화 없음 / 같으면 버튼 숨김)", async () => {
    await mount([makeDoc(1)]);
    expect(screen.queryByRole("button", { name: "AI 초안으로 되돌리기" })).toBeNull();
    await type("고친 글"); await tick(800); await tick(0);
    window.confirm = vi.fn(() => false);
    await click("AI 초안으로 되돌리기");
    expect(ta().value).toBe("고친 글");
    window.confirm = vi.fn(() => true);
    await click("AI 초안으로 되돌리기");
    expect(ta().value).toBe("AI 초안 1");
    expect(pill()).toBe("저장 대기");
    await tick(800); await tick(0);
    expect(server.docs[1].report.text).toBe("AI 초안 1");
    expect(screen.queryByRole("button", { name: "AI 초안으로 되돌리기" })).toBeNull();
  });

  it("6-2 보고서 확정(빈 글은 버튼 비활성)", async () => {
    await mount([makeDoc(1)]);
    await type("   ");
    expect(screen.getByRole("button", { name: "보고서 확정" }).disabled).toBe(true);
    await type("내용");
    await click("보고서 확정"); await tick(0); await tick(0);
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(screen.queryByRole("textbox")).toBeNull();
  });

  it("6-3 보고서 다시 고치기 → 편집 가능, 저장된 글 표시, 자동 저장 동작", async () => {
    await mount([makeDoc(1, { state: "COMPLETE", report: { aiDraft: "초안", text: "확정된 글", basis: {}, confirmed: true } })]);
    expect(screen.getByText("확정된 글")).toBeTruthy();
    await click("보고서 다시 고치기"); await tick(0);
    expect(server.docs[1].state).toBe("REPORT");
    expect(ta().value).toBe("확정된 글");
    expect(pill()).toBe("✓ 자동 저장됨");
    await type("확정된 글 + 수정"); await tick(800); await tick(0);
    expect(server.docs[1].report.text).toBe("확정된 글 + 수정");
  });

  it("6-4 Word 다운로드 링크", async () => {
    await mount([makeDoc(7, { state: "COMPLETE" })], 7);
    const a = screen.getByText(/Word \(\.docx\) 내려받기/).closest("a");
    expect(a.getAttribute("href")).toBe("http://localhost:8080/api/exams/7/report.docx");
  });
});

afterAll(() => { console.log("OBS", JSON.stringify({ obs: g.__obs, obs53: g.__obs53, obs55b: g.__obs55b })); });
import { afterAll } from "vitest";
