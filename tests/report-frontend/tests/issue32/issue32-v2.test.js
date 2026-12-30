// #32 2차 수정(저장 결과 불확실성·확정 결과 복구·채움 문자·_top/_parent) 검증.
// 분석 화면 전체(page.js)를 렌더링한다. 모의 서버·모의 방식은 manual-save.test.js 와 같다(fakeServer32.js 재사용, 수정 없음).
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import React from "react";
import { render, screen, fireEvent, act, cleanup } from "@testing-library/react";
import { createServer, makeDoc } from "./fakeServer32.js";

const g = globalThis;
g.IS_REACT_ACT_ENVIRONMENT = true;
vi.mock("@/lib/api", async (importOriginal) => ({ ApiError: (await importOriginal()).ApiError, api: new Proxy({}, { get: (_, k) => g.__server.api[k] }) }));
vi.mock("@/components/Toast", () => ({ useToast: () => g.__toast }));
vi.mock("next/navigation", () => ({ usePathname: () => `/exams/${g.__id}/analysis`, useParams: () => ({ id: String(g.__id) }), useRouter: () => ({ push() {}, replace() {} }) }));
vi.mock("next/link", () => ({
  default: ({ children, href, onClick, ...p }) =>
    React.createElement("a", {
      href, ...p,
      onClick: (e) => {
        onClick?.(e);
        if (e.defaultPrevented) return;
        if (e.button !== 0 || e.ctrlKey || e.metaKey || e.shiftKey || e.altKey || (p.target && p.target !== "_self")) {
          g.__navs.push("browser:" + href);
          e.preventDefault();
          return;
        }
        e.preventDefault();
        g.__navs.push(href);
      },
    }, children),
}));
vi.mock("@/components/ReplaceWordsModal", () => ({ default: () => null }));
vi.mock("@/app/exams/[id]/analysis/CodingSection", () => ({ default: () => null }));

const { default: AnalysisPage } = await import("@/app/exams/[id]/analysis/page.js");

let server, toasts, view;
const tick = async (ms = 0) => {
  if (ms === 0) { await act(() => vi.advanceTimersByTimeAsync(0)); return; }
  for (let left = ms; left > 0; left -= 50) await act(() => vi.advanceTimersByTimeAsync(Math.min(50, left)));
};
const flush = async () => { for (let i = 0; i < 6; i++) await tick(0); };
const ta = () => screen.getByRole("textbox");
const type = (v) => act(() => { fireEvent.change(ta(), { target: { value: v } }); });
const status = () => { const el = screen.queryByRole("status"); return el ? el.textContent.trim() : null; };
const saveBtn = () => screen.getByRole("button", { name: /^(보고서 저장|저장 중\.\.\.)$/ });
const confirmBtn = () => screen.getByRole("button", { name: /^(보고서 확정|확정 중\.\.\.|확정 상태 확인|확인 중\.\.\.)$/ });
const restoreBtn = () => screen.queryByRole("button", { name: "AI 초안으로 되돌리기" });
const click = (el) => act(() => { fireEvent.click(el); });
const saves = () => server.sent("saveReport").map((l) => l.arg);
const confirms = () => server.sent("confirmReport");
const analyses = () => server.sent("getAnalysis").length;
const errToasts = () => toasts.filter((t) => t[1] === "error").map((t) => t[0]);
const okToasts = () => toasts.filter((t) => t[1] !== "error").map((t) => t[0]);
const err = (status, m) => Object.assign(new Error(m), { status });

async function mount(docs, id = 1) {
  server = createServer();
  docs.forEach((d) => (server.docs[d.id] = d));
  g.__server = server; g.__id = id;
  window.history.replaceState(null, "", `/exams/${id}/analysis`);
  view = render(React.createElement(AnalysisPage));
  await flush();
}
const linkByText = (text) => screen.getByRole("link", { name: text });
const clickLink = async (el, init = {}) => {
  const ev = new MouseEvent("click", { bubbles: true, cancelable: true, button: 0, ...init });
  await act(async () => { el.dispatchEvent(ev); });
  return ev.defaultPrevented;
};
const fireBeforeUnload = () => {
  const ev = new Event("beforeunload", { cancelable: true });
  window.dispatchEvent(ev);
  return ev.defaultPrevented;
};
// 서버는 확정을 반영했지만 응답 도중 연결이 끊긴 상황(처리 후 오류)
const commitThenFail = () => { server.override.confirmReport = () => { throw err(502, "Bad Gateway"); }; };
// 서버 반영 전 실패(상태 REPORT 유지)
const failBeforeCommit = () => { server.mode.confirmReport = { fail: "확정 서버 오류" }; };
// 확정 결과 조회 실패
const analysisFails = () => { server.mode.getAnalysis = { fail: "네트워크 오류" }; };
const analysisOk = () => { server.mode.getAnalysis = "auto"; server.override.getAnalysis = undefined; };
const expectEditBlocked = () => {
  expect(ta().disabled).toBe(true);
  expect(saveBtn().disabled).toBe(true);
  const rb = restoreBtn();
  if (rb) expect(rb.disabled).toBe(true);
};
// 확정 결과 확인 필요 상태로 만든다(확정 POST 실패 + 조회 실패)
async function toUncertain({ committed = false, text = "확정할 글" } = {}) {
  await mount([makeDoc(1)]);
  await type(text);
  if (committed) commitThenFail(); else failBeforeCommit();
  analysisFails();
  await click(confirmBtn()); await flush();
  expect(status()).toBe("확정 결과 확인 필요");
  expect(confirmBtn().textContent).toBe("확정 상태 확인");
  server.mode.confirmReport = "auto";
  server.override.confirmReport = undefined;
}

beforeEach(() => {
  vi.useFakeTimers();
  toasts = [];
  g.__navs = [];
  g.__toast = (m, k = "info") => toasts.push([m, k]);
  window.confirm = vi.fn(() => true);
  window.scrollTo = () => {};
  Element.prototype.scrollIntoView = () => {};
});
afterEach(() => { cleanup(); vi.useRealTimers(); vi.restoreAllMocks(); });

// ───────────── A. 저장 결과 불확실성 ─────────────
describe("A. 저장 결과 불확실성", () => {
  it("A1 저장 실패(500) → 작성 내용 유지, '저장 실패', 저장 버튼 활성, 오류 알림", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "서버 오류" };
    await type("작성 중인 긴 보고서");
    await click(saveBtn()); await flush();
    expect(ta().value).toBe("작성 중인 긴 보고서");
    expect(status()).toBe("저장 실패");
    expect(saveBtn().disabled).toBe(false);
    expect(errToasts()).toContain("보고서를 저장하지 못했습니다. 작성 내용은 유지됩니다. 다시 저장해 주세요.");
    expect(server.docs[1].report.text).toBe("AI 초안 1");
  });

  const mismatches = {
    "내용 다름": (r) => ({ ...r, report: { ...r.report, text: "서버가 바꾼 글" } }),
    "다른 검사 id": (r) => ({ ...r, id: 99 }),
    "상태 COMPLETE": (r) => ({ ...r, state: "COMPLETE" }),
    "응답 null": () => null,
    "report 없음": (r) => ({ ...r, report: null }),
  };
  for (const [label, fn] of Object.entries(mismatches)) {
    it(`A2 서버 저장 성공 + 응답 불일치(${label}) → 저장 실패 처리, 화면은 작성 내용·편집 유지, 완료 표시 안 함`, async () => {
      await mount([makeDoc(1)]);
      server.override.saveReport = fn;
      await type("새 글");
      await click(saveBtn()); await flush();
      expect(server.docs[1].report.text).toBe("새 글"); // 서버엔 저장됨
      expect(ta().value).toBe("새 글");
      expect(status()).toBe("저장 실패");
      expect(status()).not.toBe("✓ 저장 완료");
      expect(saveBtn().disabled).toBe(false);
      expect(screen.queryByText("보고서 다시 고치기")).toBeNull();
    });
  }

  it("A3 응답 불일치 후 기존 내용으로 되돌려도 저장 완료로 표시 안 함, 수동 저장 가능 → 서버·화면 일치", async () => {
    await mount([makeDoc(1)]);
    server.override.saveReport = (r) => ({ ...r, report: { ...r.report, text: "엉뚱" } });
    await type("새 글"); await click(saveBtn()); await flush();
    await type("AI 초안 1"); // 처음 불러온(=savedText) 내용으로 되돌림
    expect(status()).toBe("저장 결과 확인 필요 · 다시 저장");
    expect(saveBtn().disabled).toBe(false);
    server.override = {};
    await click(saveBtn()); await flush();
    expect(saves()).toEqual(["새 글", "AI 초안 1"]);
    expect(server.docs[1].report.text).toBe("AI 초안 1");
    expect(ta().value).toBe(server.docs[1].report.text);
    expect(status()).toBe("✓ 저장 완료");
    expect(saveBtn().disabled).toBe(true);
    expect(okToasts()).toContain("보고서를 저장했습니다.");
  });

  it("A3b 저장 요청 자체 실패(서버 미반영) 후 되돌려도 저장 가능 상태 유지(불필요한 1회 재저장은 허용되는 정책)", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "네트워크" };
    await type("x"); await click(saveBtn()); await flush();
    await type("AI 초안 1");
    expect(status()).toBe("저장 결과 확인 필요 · 다시 저장");
    server.mode.saveReport = "auto";
    await click(saveBtn()); await flush();
    expect(server.docs[1].report.text).toBe("AI 초안 1");
    expect(status()).toBe("✓ 저장 완료");
  });

  it("A3c 실패 후 다른 내용을 입력하면 '저장 실패' 대신 '저장 결과 확인 필요 · 다시 저장'", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "오류" };
    await type("1차"); await click(saveBtn()); await flush();
    expect(status()).toBe("저장 실패");
    await type("2차");
    expect(status()).toBe("저장 결과 확인 필요 · 다시 저장");
  });

  it("A4 재저장 성공 후 서버·화면 내용 일치, 이동 경고 해제", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "오류" };
    await type("최종본"); await click(saveBtn()); await flush();
    server.mode.saveReport = "auto";
    await click(saveBtn()); await flush();
    expect(server.docs[1].report.text).toBe("최종본");
    expect(ta().value).toBe("최종본");
    expect(status()).toBe("✓ 저장 완료");
    expect(fireBeforeUnload()).toBe(false);
  });

  it("A5 저장 결과 불확실 상태(되돌린 뒤)에서 beforeunload·내부 링크 경고 유지(취소 시 이동 안 함)", async () => {
    await mount([makeDoc(1)]);
    server.override.saveReport = () => null;
    await type("새 글"); await click(saveBtn()); await flush();
    await type("AI 초안 1");
    expect(fireBeforeUnload()).toBe(true);
    window.confirm = vi.fn(() => false);
    const prevented = await clickLink(linkByText("내담자 리스트"));
    expect(window.confirm).toHaveBeenCalledWith("저장하지 않은 보고서 수정 내용이 있습니다. 저장하지 않고 이동할까요?");
    expect(prevented).toBe(true);
    expect(g.__navs).toEqual([]);
  });

  it("A6 저장 실패 상태에서 확정 → 저장(PUT) 먼저, 성공 후 확정(POST)", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "오류" };
    await type("확정본"); await click(saveBtn()); await flush();
    server.mode.saveReport = "auto";
    await click(confirmBtn()); await flush();
    const order = server.log.filter((l) => /Report$/.test(l.name)).map((l) => `${l.name}:${l.t}`);
    expect(order).toEqual(["saveReport:send", "saveReport:fail", "saveReport:send", "saveReport:done", "confirmReport:send", "confirmReport:done"]);
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(server.docs[1].report.text).toBe("확정본");
  });

  it("A6b 응답 불일치 후 되돌린 상태(text==savedText)에서 확정 → 되돌린 내용을 먼저 저장 후 확정", async () => {
    await mount([makeDoc(1)]);
    server.override.saveReport = () => null;
    await type("새 글"); await click(saveBtn()); await flush();
    await type("AI 초안 1");
    server.override = {};
    await click(confirmBtn()); await flush();
    expect(saves()).toEqual(["새 글", "AI 초안 1"]);
    expect(confirms().length).toBe(1);
    expect(server.docs[1].report.text).toBe("AI 초안 1");
    expect(server.docs[1].state).toBe("COMPLETE");
  });

  it("A6c 저장 실패 상태에서 확정 시 재저장도 실패 → 확정 POST 0회, 내용 유지", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "오류" };
    await type("확정본"); await click(saveBtn()); await flush();
    await click(confirmBtn()); await flush();
    expect(saves()).toEqual(["확정본", "확정본"]);
    expect(confirms().length).toBe(0);
    expect(ta().value).toBe("확정본");
    expect(status()).toBe("저장 실패");
    expect(errToasts()).toContain("보고서를 저장하지 못해 확정하지 않았습니다. 다시 시도해 주세요.");
  });
});

// ───────────── B. 확정 결과 복구 ─────────────
describe("B. 확정 결과 복구", () => {
  it("B1 확정 POST 오류 → getAnalysis 1회 호출", async () => {
    await mount([makeDoc(1)]);
    const before = analyses();
    failBeforeCommit();
    await type("글"); await click(confirmBtn()); await flush();
    expect(analyses() - before).toBe(1);
    const iConfirmFail = server.log.findIndex((l) => l.name === "confirmReport" && l.t === "fail");
    const iGet = server.log.findIndex((l, i) => i > iConfirmFail && l.name === "getAnalysis" && l.t === "send");
    expect(iConfirmFail).toBeGreaterThan(-1);
    expect(iGet).toBeGreaterThan(iConfirmFail);
  });

  it("B2 확정 POST 오류인데 서버는 실제 COMPLETE → 정상 완료 화면, 성공 알림, 오류 알림 없음", async () => {
    await mount([makeDoc(1)]);
    commitThenFail();
    await type("이미 확정된 글"); await click(confirmBtn()); await flush();
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(screen.getByText("보고서 다시 고치기")).toBeTruthy();
    expect(screen.getByRole("button", { name: /Word/ })).toBeTruthy(); // PR #36: 링크 → 버튼
    expect(screen.getByText("이미 확정된 글")).toBeTruthy();
    expect(okToasts()).toContain("보고서가 확정된 것을 확인했습니다.");
    expect(errToasts()).toEqual([]);
    expect(confirms().length).toBe(1);
    expect(fireBeforeUnload()).toBe(false);
  });

  it("B3 확정 POST 오류 + 서버 실제 REPORT → '저장 완료 · 확정 실패', 버튼 '보고서 확정', 재시도 성공", async () => {
    await mount([makeDoc(1)]);
    failBeforeCommit();
    await type("재시도 글"); await click(confirmBtn()); await flush();
    expect(status()).toBe("저장 완료 · 확정 실패");
    expect(confirmBtn().textContent).toBe("보고서 확정");
    expect(ta().disabled).toBe(false);
    expect(errToasts()).toContain("보고서 내용은 저장되었지만 확정하지 못했습니다. 다시 시도해 주세요.");
    expect(fireBeforeUnload()).toBe(false); // 저장은 완료(서버와 일치)라 이동 경고 대상 아님
    server.mode.confirmReport = "auto";
    await click(confirmBtn()); await flush();
    expect(saves()).toEqual(["재시도 글"]); // 재저장 없음
    expect(confirms().length).toBe(2);
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(screen.getByText("보고서 다시 고치기")).toBeTruthy();
  });

  it("B4 확정 응답 불일치 + 서버 실제 REPORT(응답만 COMPLETE로 위조) → 확정 실패, 재시도 가능", async () => {
    await mount([makeDoc(1)]);
    // 서버는 확정하지 않고(상태 되돌림) 응답만 이상하게
    server.override.confirmReport = (r, [id]) => { server.docs[id].state = "REPORT"; return { ...r, report: { ...r.report, text: "다른 글" } }; };
    await type("글"); await click(confirmBtn()); await flush();
    expect(status()).toBe("저장 완료 · 확정 실패");
    expect(confirmBtn().textContent).toBe("보고서 확정");
    server.override = {};
    await click(confirmBtn()); await flush();
    expect(server.docs[1].state).toBe("COMPLETE");
  });

  it("B5 확정 오류 + 상태 조회도 실패 → '확정 결과 확인 필요', 버튼 '확정 상태 확인', 안내 문구, 오류 알림", async () => {
    await toUncertain();
    expect(errToasts()).toContain("보고서 확정 결과를 확인하지 못했습니다. 확정 상태를 다시 확인하거나 화면을 새로고침해 주세요.");
    expect(screen.getByText("확정 상태를 확인한 뒤 보고서를 수정하거나 확정해 주세요.")).toBeTruthy();
    expect(ta().value).toBe("확정할 글");
  });

  it("B6 불확실 상태: 편집·저장·초안 복원 차단(UI 비활성 + 이벤트 강제 발생해도 반영 안 됨)", async () => {
    await toUncertain();
    expectEditBlocked();
    expect(restoreBtn()).toBeTruthy(); // 초안과 다르므로 버튼은 보이되 비활성
    // 강제로 change 이벤트를 보내도 무시
    await act(() => { fireEvent.change(ta(), { target: { value: "몰래 수정" } }); });
    expect(ta().value).toBe("확정할 글");
    await click(saveBtn()); await click(restoreBtn()); await flush();
    expect(window.confirm).not.toHaveBeenCalled();
    expect(ta().value).toBe("확정할 글");
    const putsBefore = saves().length;
    expect(putsBefore).toBe(1); // 확정 직전 저장 1회뿐
  });

  it("B6b 불확실 상태에서 DOM disabled 를 강제로 풀고 눌러도 저장·초안 복원 없음(React 가 disabled prop 기준으로 차단 — 핸들러 자체 가드는 이 방법으로 관찰 불가)", async () => {
    await toUncertain();
    const sb = saveBtn(); sb.disabled = false;
    const rb = restoreBtn(); rb.disabled = false;
    await click(sb); await click(rb); await flush();
    expect(saves().length).toBe(1);
    expect(window.confirm).not.toHaveBeenCalled();
    expect(ta().value).toBe("확정할 글");
  });

  it("B7 '확정 상태 확인'은 조회만: 서버 COMPLETE(실제로는 확정됨) → 완료 화면, 확정 POST 추가 0", async () => {
    await toUncertain({ committed: true });
    expect(server.docs[1].state).toBe("COMPLETE");
    const posts = confirms().length, puts = saves().length;
    analysisOk();
    await click(confirmBtn()); await flush();
    expect(confirms().length).toBe(posts);
    expect(saves().length).toBe(puts);
    expect(screen.getByText("보고서 다시 고치기")).toBeTruthy();
    expect(okToasts()).toContain("보고서가 확정된 것을 확인했습니다.");
    expect(fireBeforeUnload()).toBe(false);
  });

  it("B8 '확정 상태 확인' → 서버 REPORT → 확정 실패 표시, 편집 재개, 버튼 '보고서 확정', POST 추가 0", async () => {
    await toUncertain({ committed: false });
    const posts = confirms().length;
    analysisOk();
    await click(confirmBtn()); await flush();
    expect(confirms().length).toBe(posts);
    expect(status()).toBe("저장 완료 · 확정 실패");
    expect(confirmBtn().textContent).toBe("보고서 확정");
    expect(ta().disabled).toBe(false);
    expect(errToasts()).toContain("보고서가 아직 확정되지 않았습니다. 다시 확정해 주세요.");
    // 다시 확정은 이제 POST
    await click(confirmBtn()); await flush();
    expect(confirms().length).toBe(posts + 1);
    expect(server.docs[1].state).toBe("COMPLETE");
  });

  it("B9 '확정 상태 확인' 조회 재실패 → 불확실 유지, POST 0, 이후 재시도 성공 → 정상 복구", async () => {
    await toUncertain({ committed: true });
    const posts = confirms().length;
    await click(confirmBtn()); await flush(); // 여전히 조회 실패
    expect(status()).toBe("확정 결과 확인 필요");
    expect(errToasts()).toContain("보고서 확정 결과를 확인하지 못했습니다. 다시 확인하거나 화면을 새로고침해 주세요.");
    expect(confirms().length).toBe(posts);
    analysisOk();
    await click(confirmBtn()); await flush();
    expect(confirms().length).toBe(posts);
    expect(screen.getByText("보고서 다시 고치기")).toBeTruthy();
  });

  const reconcileMismatch = {
    "다른 검사 id": (r) => ({ ...r, id: 2 }),
    "보고서 내용 다름": (r) => ({ ...r, report: { ...r.report, text: "다른 사람이 고친 글" } }),
    "AI 초안 다름": (r) => ({ ...r, report: { ...r.report, aiDraft: "재생성된 초안" } }),
    "report 없음(요약 단계로 돌아감)": (r) => ({ ...r, state: "SUMMARY", report: null }),
    "응답 null": () => null,
    "알 수 없는 상태값": (r) => ({ ...r, state: "WEIRD" }),
  };
  for (const [label, fn] of Object.entries(reconcileMismatch)) {
    it(`B10 조회 응답 불일치(${label}) → 불확실 유지, 화면 교체 안 함, POST·PUT 0`, async () => {
      await toUncertain({ committed: true });
      const posts = confirms().length, puts = saves().length;
      server.mode.getAnalysis = "auto";
      server.override.getAnalysis = fn;
      await click(confirmBtn()); await flush();
      expect(status()).toBe("확정 결과 확인 필요");
      expect(ta().value).toBe("확정할 글");
      expect(screen.queryByText("보고서 다시 고치기")).toBeNull();
      expect(confirms().length).toBe(posts);
      expect(saves().length).toBe(puts);
      expectEditBlocked();
    });
  }

  it("B10b 확정 직후 조회 응답이 불일치면(POST 오류 직후) 바로 불확실 상태", async () => {
    await mount([makeDoc(1)]);
    commitThenFail();
    server.override.getAnalysis = (r) => ({ ...r, report: { ...r.report, text: "다른 글" } });
    await type("글"); await click(confirmBtn()); await flush();
    expect(status()).toBe("확정 결과 확인 필요");
  });

  it("B11 불확실 상태에서 이동 경고: beforeunload, 내부 링크는 '확정 결과 확인되지 않음' 문구, 취소 시 이동 안 함", async () => {
    await toUncertain();
    expect(fireBeforeUnload()).toBe(true);
    window.confirm = vi.fn(() => false);
    const prevented = await clickLink(linkByText("공지사항"));
    expect(window.confirm).toHaveBeenCalledWith("보고서 확정 결과가 확인되지 않았습니다. 이 화면에서 이동할까요?");
    expect(prevented).toBe(true);
    expect(g.__navs).toEqual([]);
    window.confirm = vi.fn(() => true);
    await clickLink(linkByText("공지사항"));
    expect(g.__navs).toEqual(["/notices"]);
  });

  it("B11b 저장은 일치·확정만 불확실(text==savedText)이어도 이동 경고(needsProtection)", async () => {
    await mount([makeDoc(1)]);
    commitThenFail(); analysisFails();
    await click(confirmBtn()); await flush(); // 수정 없이 바로 확정 → PUT 0
    expect(saves()).toEqual([]);
    expect(status()).toBe("확정 결과 확인 필요");
    expect(fireBeforeUnload()).toBe(true);
  });

  it("B12 상태 확인 중: 버튼 '확인 중...', 연타해도 조회 1회, 링크 이동은 '처리 중' 알림으로 차단", async () => {
    await toUncertain({ committed: true });
    server.mode.getAnalysis = "manual";
    const before = analyses();
    await click(confirmBtn()); await tick(0);
    expect(confirmBtn().textContent).toBe("확인 중...");
    for (let i = 0; i < 4; i++) await click(confirmBtn());
    expect(analyses() - before).toBe(1);
    const prevented = await clickLink(linkByText("내담자 리스트"));
    expect(prevented).toBe(true);
    expect(window.confirm).not.toHaveBeenCalled();
    expect(errToasts()).toContain("보고서 처리 중입니다. 잠시 후 이동해 주세요.");
    server.take("getAnalysis").ok(); await flush();
    expect(screen.getByText("보고서 다시 고치기")).toBeTruthy();
    expect(confirms().length).toBe(1);
  });

  it("B13 확정 POST 오류 후 조회 대기 중 확정 연타 → POST 1회, 조회 1회", async () => {
    await mount([makeDoc(1)]);
    failBeforeCommit();
    server.mode.getAnalysis = "manual";
    await type("글"); await click(confirmBtn()); await flush();
    for (let i = 0; i < 4; i++) await click(confirmBtn());
    await click(saveBtn());
    expect(confirms().length).toBe(1);
    expect(server.pending.filter((p) => p.name === "getAnalysis").length).toBe(1);
    expect(ta().disabled).toBe(true);
    server.take("getAnalysis").ok(); await flush();
    expect(status()).toBe("저장 완료 · 확정 실패");
  });

  it("B14 조회 대기 중 화면 이동(언마운트) → 늦은 응답 무시, 알림·오류 없음", async () => {
    await mount([makeDoc(1)]);
    commitThenFail();
    server.mode.getAnalysis = "manual";
    await type("글"); await click(confirmBtn()); await flush();
    const n = toasts.length;
    const consoleErr = vi.spyOn(console, "error");
    view.unmount();
    server.take("getAnalysis").ok(); await flush();
    expect(toasts.length).toBe(n);
    expect(consoleErr).not.toHaveBeenCalled();
  });

  it("B15 상태 확인으로 COMPLETE 복구 후 다시 고치기 → 정상 편집 화면(불확실 상태 남지 않음)", async () => {
    await toUncertain({ committed: true });
    analysisOk();
    await click(confirmBtn()); await flush();
    await click(screen.getByText("보고서 다시 고치기")); await flush();
    expect(status()).toBe("✓ 저장 완료");
    expect(ta().disabled).toBe(false);
    expect(confirmBtn().textContent).toBe("보고서 확정");
    expect(fireBeforeUnload()).toBe(false);
  });

  it("B16 확정 POST 409(이미 확정) + 서버 COMPLETE → 완료 화면(예전 '갇힘' 해소)", async () => {
    await mount([makeDoc(1)]);
    await type("글"); await click(saveBtn()); await flush();
    server.docs[1].state = "COMPLETE"; // 다른 탭에서 이미 확정
    await click(confirmBtn()); await flush();
    expect(server.log.filter((l) => l.name === "confirmReport" && l.t === "fail").length).toBe(1);
    expect(screen.getByText("보고서 다시 고치기")).toBeTruthy();
  });
});

// ───────────── C. 보이지 않는 문자 ─────────────
describe("C. 보이지 않는 문자", () => {
  const fillers = {
    "U+3164": "\u3164",
    "U+115F": "\u115F",
    "U+1160": "\u1160",
    "U+2800": "\u2800",
    "U+FFA0": "\uFFA0",
    "채움 문자 반복": "\u3164\u3164\u3164",
    "채움+공백+제어+ZWSP+NBSP 혼합": " \u3164\n\u115F\t\u1160\u2800\u200B\u00A0\uFFA0\u0001\uFEFF\u3000",
  };
  for (const [label, value] of Object.entries(fillers)) {
    it(`C1 ${label}만 있는 보고서 → 확정 버튼 비활성, 저장·확정 API 0`, async () => {
      await mount([makeDoc(1)]);
      await type(value);
      expect(confirmBtn().disabled).toBe(true);
      const b = confirmBtn(); b.disabled = false; // 강제 클릭에도 핸들러가 막는지
      await click(b); await flush();
      expect(confirms().length).toBe(0);
      expect(saves().length).toBe(0);
    });
  }

  it("C2 서버에 채움 문자만 저장된 보고서로 열어도 확정 비활성", async () => {
    await mount([makeDoc(1, { report: { aiDraft: "초안", text: "\uFFA0\u3164", basis: {}, aiModel: "m" } })]);
    expect(confirmBtn().disabled).toBe(true);
  });

  const visible = {
    "정상 한글 문장": "수검자는 형태 질이 양호합니다.",
    "채움 문자 섞인 한글": "\u3164\u3164수검자는 양호\u2800",
    "호환 자모 ㄱ(U+3131)": "\u3131",
    "조합형 첫가끝 가(U+1100 U+1161)": "\u1100\u1161",
    "숫자 하나": "1",
    "영문": "ok",
    "이모지": "✅",
  };
  for (const [label, value] of Object.entries(visible)) {
    it(`C3 보이는 내용(${label}) → 확정 버튼 활성(과잉 차단 없음)`, async () => {
      await mount([makeDoc(1)]);
      await type(value);
      expect(confirmBtn().disabled).toBe(false);
    });
  }

  it("C4 정상 한글 보고서 확정 성공 → 원문 그대로 저장·COMPLETE", async () => {
    await mount([makeDoc(1)]);
    const body = "수검자는 전체 반응에서 형태 질이 양호하며,\n대인 관계 지표는 평균 범위입니다.";
    await type(body);
    await click(confirmBtn()); await flush();
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(server.docs[1].report.text).toBe(body);
  });
});

// ───────────── D. 이동 보호 ─────────────
describe("D. 이동 보호(target)", () => {
  const addLink = (html) => {
    const host = document.createElement("div");
    host.innerHTML = html;
    document.body.appendChild(host);
    const a = host.querySelector("a");
    a.addEventListener("click", (e) => e.preventDefault()); // jsdom 실제 이동 방지(버블 단계라 가드 뒤)
    return { a, host };
  };
  const guarded = ["_top", "_parent", "_TOP", "_Parent", "_self"];
  for (const t of guarded) {
    it(`D1 target="${t}" 내부 링크: 미저장이면 확인창, 취소 시 막힘 / 확인 시 통과`, async () => {
      await mount([makeDoc(1)]);
      await type("미저장");
      const { a, host } = addLink(`<a href="/admin" target="${t}">x</a>`);
      window.confirm = vi.fn(() => false);
      // preventDefault 리스너가 있으므로 defaultPrevented 대신 가드의 stopPropagation 으로 판정
      let reached = false;
      a.addEventListener("click", () => { reached = true; });
      await clickLink(a);
      expect(window.confirm).toHaveBeenCalledTimes(1);
      expect(reached).toBe(false); // 캡처 단계에서 stopPropagation → 링크 처리까지 못 감
      window.confirm = vi.fn(() => true);
      await clickLink(a);
      expect(window.confirm).toHaveBeenCalledTimes(1);
      expect(reached).toBe(true);
      host.remove();
    });
  }

  it("D2 target=_top/_parent 도 저장 완료 상태면 확인창 없음", async () => {
    await mount([makeDoc(1)]);
    for (const t of ["_top", "_parent"]) {
      const { a, host } = addLink(`<a href="/admin" target="${t}">x</a>`);
      await clickLink(a);
      host.remove();
    }
    expect(window.confirm).not.toHaveBeenCalled();
  });

  const notGuarded = [
    ['target="_blank"', '<a href="/admin" target="_blank">x</a>'],
    ['이름 있는 target="report"', '<a href="/admin" target="report">x</a>'],
    ["download", '<a href="/admin" target="_top" download>x</a>'],
    ["외부 사이트 _top(beforeunload 기본 경고에 맡김)", '<a href="https://example.com/" target="_top">x</a>'],
    ["같은 페이지 해시 _top", '<a href="/exams/1/analysis#report" target="_top">x</a>'],
    ["mailto _top", '<a href="mailto:a@b.c" target="_top">x</a>'],
  ];
  for (const [label, html] of notGuarded) {
    it(`D3 ${label} → 확인창 없음`, async () => {
      await mount([makeDoc(1)]);
      await type("미저장");
      const { a, host } = addLink(html);
      await clickLink(a);
      expect(window.confirm).not.toHaveBeenCalled();
      host.remove();
    });
  }

  it("D4 _top 링크 + 수정키(Ctrl) → 확인창 없음(새 탭)", async () => {
    await mount([makeDoc(1)]);
    await type("미저장");
    const { a, host } = addLink('<a href="/admin" target="_top">x</a>');
    await clickLink(a, { ctrlKey: true });
    expect(window.confirm).not.toHaveBeenCalled();
    host.remove();
  });

  it("D5 확정 결과 불확실 상태에서 _top/_parent 링크 → 확정 불확실 문구로 확인창", async () => {
    await toUncertain();
    for (const t of ["_top", "_parent"]) {
      window.confirm = vi.fn(() => false);
      const { a, host } = addLink(`<a href="/notices" target="${t}">x</a>`);
      await clickLink(a);
      expect(window.confirm).toHaveBeenCalledWith("보고서 확정 결과가 확인되지 않았습니다. 이 화면에서 이동할까요?");
      host.remove();
    }
  });

  it("D6 (관찰) 수정 없는 보고서 확정 POST 대기 중엔 이동 보호가 없음(needsProtection=false라 리스너 미등록)", async () => {
    await mount([makeDoc(1)]);
    server.mode.confirmReport = "manual";
    await click(confirmBtn()); await tick(0);
    const prevented = await clickLink(linkByText("내담자 리스트"));
    expect(window.confirm).not.toHaveBeenCalled();
    expect(fireBeforeUnload()).toBe(false);
    expect(g.__navs).toEqual(["/"]); // 이동됨(Next Link 클라이언트 이동). 서버 확정은 계속 진행
    expect(prevented).toBe(true); // Next Link 흉내가 preventDefault 후 클라이언트 이동
  });
});
