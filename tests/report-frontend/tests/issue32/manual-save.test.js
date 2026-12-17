// #32 보고서 수동 저장·확정 안정성 — 분석 화면 전체(page.js)를 렌더링해 검증한다.
// 실제 컴포넌트: page.js, ReportSection.js, SummarySection.js, TopBar.js, ExamSteps.js
// 모의: lib/api(모의 서버), Toast(알림 기록), next/link(Next Link의 클릭 처리 흉내), CodingSection(null)
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import React from "react";
import { render, screen, fireEvent, act, cleanup, within } from "@testing-library/react";
import { createServer, makeDoc } from "./fakeServer32.js";

const g = globalThis;
g.IS_REACT_ACT_ENVIRONMENT = true;
vi.mock("@/lib/api", async (importOriginal) => ({ ApiError: (await importOriginal()).ApiError, api: new Proxy({}, { get: (_, k) => g.__server.api[k] }) }));
vi.mock("@/components/Toast", () => ({ useToast: () => g.__toast }));
vi.mock("next/navigation", () => ({ usePathname: () => `/exams/${g.__id}/analysis`, useParams: () => ({ id: String(g.__id) }), useRouter: () => ({ push() {}, replace() {} }) }));
// Next Link 흉내: 사용자 onClick → 수정키/새 탭이면 브라우저에 맡김 → 아니면 preventDefault 후 클라이언트 이동 기록
vi.mock("next/link", () => ({
  default: ({ children, href, onClick, ...p }) =>
    React.createElement("a", {
      href, ...p,
      onClick: (e) => {
        onClick?.(e);
        if (e.defaultPrevented) return;
        if (e.button !== 0 || e.ctrlKey || e.metaKey || e.shiftKey || e.altKey || (p.target && p.target !== "_self")) {
          g.__navs.push("browser:" + href);
          e.preventDefault(); // jsdom 은 실제 새 탭을 못 여므로 기록만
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
const flush = async () => { for (let i = 0; i < 5; i++) await tick(0); };
const ta = () => screen.getByRole("textbox");
const type = (v) => act(() => { fireEvent.change(ta(), { target: { value: v } }); });
const status = () => { const el = screen.queryByRole("status"); return el ? el.textContent.trim() : null; };
const btn = (name) => screen.getByRole("button", { name });
const saveBtn = () => screen.getByRole("button", { name: /^(보고서 저장|저장 중\.\.\.)$/ });
const confirmBtn = () => screen.getByRole("button", { name: /^(보고서 확정|확정 중\.\.\.)$/ });
const click = (el) => act(() => { fireEvent.click(el); });
const saves = () => server.sent("saveReport").map((l) => l.arg);
const confirms = () => server.sent("confirmReport");
const errToasts = () => toasts.filter((t) => t[1] === "error").map((t) => t[0]);
const okToasts = () => toasts.filter((t) => t[1] !== "error").map((t) => t[0]);

async function mount(docs, id = 1, { login = "user" } = {}) {
  server = createServer();
  // PR #39: 관리자 로그인 상태(임상심리사 로그인 아님)에서만 TopBar에 '관리자' 링크가 보인다
  if (login === "admin") {
    server.api.accountMe = async () => ({ loggedIn: false });
    server.api.me = async () => ({ loggedIn: true, loginId: "admin-e2e" });
  }
  docs.forEach((d) => (server.docs[d.id] = d));
  g.__server = server; g.__id = id;
  // 실제 화면 주소와 같게(jsdom 기본 주소는 "/" 라 "/" 링크가 같은 페이지로 취급됨)
  window.history.replaceState(null, "", `/exams/${id}/analysis`);
  view = render(React.createElement(AnalysisPage));
  await flush();
}
const linkByText = (text) => screen.getByRole("link", { name: text });
// 실제 브라우저와 같은 left-click MouseEvent 를 발생시킨다. 반환값 = 기본 동작이 막혔는지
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

// ───────────── 1. 자동 저장 제거 ─────────────
describe("1. 자동 저장 제거", () => {
  it("1-1 입력 후 800ms·5초·60초 경과해도 저장 API 0회", async () => {
    await mount([makeDoc(1)]);
    await type("가");
    await tick(800); expect(saves()).toEqual([]);
    await tick(4200); expect(saves()).toEqual([]);
    for (let i = 0; i < 10; i++) { await type("가" + "나".repeat(i)); await tick(300); }
    await act(() => { fireEvent.blur(ta()); });
    await tick(60000);
    expect(saves()).toEqual([]);
    expect(server.docs[1].report.text).toBe("AI 초안 1");
  });

  it("1-2 수동 저장 버튼: PUT 1회, 최신 내용 전송, 서버 반영, 성공 알림", async () => {
    await mount([makeDoc(1)]);
    await type("수정본 1"); await type("수정본 2");
    await click(saveBtn()); await flush();
    expect(saves()).toEqual(["수정본 2"]);
    expect(server.docs[1].report.text).toBe("수정본 2");
    expect(status()).toBe("✓ 저장 완료");
    expect(okToasts()).toContain("보고서를 저장했습니다.");
    await tick(10000);
    expect(saves()).toEqual(["수정본 2"]);
  });

  it("1-3 변경 없으면 저장 버튼 비활성(최초 로딩, 같은 값으로 되돌림, 저장 직후)", async () => {
    await mount([makeDoc(1)]);
    expect(saveBtn().disabled).toBe(true);
    expect(status()).toBe("✓ 저장 완료");
    await type("바꿈"); expect(saveBtn().disabled).toBe(false);
    await type("AI 초안 1"); expect(saveBtn().disabled).toBe(true);
    await type("바꿈"); await click(saveBtn()); await flush();
    expect(saveBtn().disabled).toBe(true);
    await click(saveBtn()); await flush();
    expect(saves()).toEqual(["바꿈"]);
  });
});

// ───────────── 2. 저장 상태 및 데이터 일관성 ─────────────
describe("2. 저장 상태 및 데이터 일관성", () => {
  it("2-1 수정 시 '미저장 변경 사항' 표시", async () => {
    await mount([makeDoc(1)]);
    await type("수정");
    expect(status()).toBe("미저장 변경 사항");
  });

  it("2-2 저장 중 '저장 중' 표시, 버튼 '저장 중...', 입력·확정 비활성", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("수정"); await click(saveBtn()); await tick(0);
    expect(status()).toBe("저장 중");
    expect(saveBtn().textContent).toBe("저장 중...");
    expect(saveBtn().disabled).toBe(true);
    expect(confirmBtn().disabled).toBe(true);
    expect(ta().disabled).toBe(true);
    await act(async () => server.take("saveReport").ok()); await flush();
    expect(status()).toBe("✓ 저장 완료");
    expect(ta().disabled).toBe(false);
  });

  it("2-4 저장 실패: 작성 내용 유지, '저장 실패' 표시, 오류 알림, 저장 버튼 다시 활성, 자동 재시도 없음", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "서버 오류" };
    await type("잃으면 안 되는 글"); await click(saveBtn()); await flush();
    expect(ta().value).toBe("잃으면 안 되는 글");
    expect(status()).toBe("저장 실패");
    expect(errToasts().some((m) => m.includes("작성 내용은 유지"))).toBe(true);
    expect(saveBtn().disabled).toBe(false);
    expect(server.docs[1].report.text).toBe("AI 초안 1");
    await tick(30000);
    expect(saves().length).toBe(1);
  });

  it("2-5 저장 실패 후 재시도 성공", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "서버 오류" };
    await type("재시도 글"); await click(saveBtn()); await flush();
    server.mode.saveReport = "auto";
    await click(saveBtn()); await flush();
    expect(saves()).toEqual(["재시도 글", "재시도 글"]);
    expect(server.docs[1].report.text).toBe("재시도 글");
    expect(status()).toBe("✓ 저장 완료");
    expect(saveBtn().disabled).toBe(true);
  });

  const mismatches = {
    "응답 null": () => null,
    "다른 검사 id": (r) => ({ ...r, id: 999 }),
    "상태 COMPLETE": (r) => ({ ...r, state: "COMPLETE" }),
    "보고서 내용 다름(서버 정규화)": (r) => ({ ...r, report: { ...r.report, text: r.report.text.trim() } }),
    "report 없음": (r) => ({ ...r, report: null }),
  };
  for (const [label, fn] of Object.entries(mismatches)) {
    it(`2-6 서버 반환 불일치(${label}) → 저장 실패 처리, 내용 유지, 저장 완료로 표시 안 함`, async () => {
      await mount([makeDoc(1)]);
      server.override.saveReport = fn;
      await type(" 끝에 공백이 있는 글 "); await click(saveBtn()); await flush();
      expect(status()).toBe("저장 실패");
      expect(ta().value).toBe(" 끝에 공백이 있는 글 ");
      expect(saveBtn().disabled).toBe(false);
      expect(errToasts().length).toBe(1);
      // 화면은 편집 중 그대로(다른 검사·완료 화면으로 바뀌지 않음)
      expect(screen.queryByText("보고서 다시 고치기")).toBeNull();
    });
  }

  // [v2 정책 변경] 이전: 되돌리면 '✓ 저장 완료'+저장 비활성. 변경 근거: 저장 실패 후엔 서버 반영 여부를 알 수 없으므로
  // saveUncertain 으로 '저장 결과 확인 필요 · 다시 저장'을 유지하고 수동 저장을 허용하도록 바뀜(ReportSection.js 47, 401행)
  it("2-7 [v2] 저장 실패 후 내용을 기존 값으로 되돌려도 저장 완료로 표시 안 함 + 저장 버튼 활성 + 다시 저장 가능", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "서버 오류" };
    await type("실패할 글"); await click(saveBtn()); await flush();
    expect(status()).toBe("저장 실패");
    await type("AI 초안 1");
    expect(status()).toBe("저장 결과 확인 필요 · 다시 저장");
    expect(saveBtn().disabled).toBe(false);
    expect(server.docs[1].report.text).toBe("AI 초안 1");
    server.mode.saveReport = "auto";
    await click(saveBtn()); await flush();
    expect(saves()).toEqual(["실패할 글", "AI 초안 1"]);
    expect(status()).toBe("✓ 저장 완료");
    expect(saveBtn().disabled).toBe(true);
  });

  // [v2 결함 해소] 이전 관찰(화면 '저장 완료'인데 서버는 다른 내용)이 이번 수정으로 해결됨 → 기대값을 수정 후 동작으로 바꿈
  it("2-7b [v2] 서버엔 저장됐지만 응답 불일치 → 되돌려도 '저장 결과 확인 필요', 재저장하면 서버·화면 일치", async () => {
    await mount([makeDoc(1)]);
    server.override.saveReport = (r) => ({ ...r, report: { ...r.report, text: "서버가 바꾼 글" } });
    await type("새 글"); await click(saveBtn()); await flush();
    expect(status()).toBe("저장 실패");
    await type("AI 초안 1");
    expect(status()).not.toBe("✓ 저장 완료");
    expect(status()).toBe("저장 결과 확인 필요 · 다시 저장");
    expect(server.docs[1].report.text).toBe("새 글"); // 서버는 이미 '새 글'
    server.override = {};
    await click(saveBtn()); await flush();
    expect(server.docs[1].report.text).toBe("AI 초안 1");
    expect(ta().value).toBe(server.docs[1].report.text);
    expect(status()).toBe("✓ 저장 완료");
  });
});

// ───────────── 3. 보고서 확정 ─────────────
describe("3. 보고서 확정", () => {
  it("3-1 미저장 내용이 있으면 PUT 성공 후 confirm (순서·내용)", async () => {
    await mount([makeDoc(1)]);
    await type("확정할 수정본");
    await click(confirmBtn()); await flush();
    expect(server.log.filter((l) => l.t === "send" && /Report$/.test(l.name)).map((l) => l.name)).toEqual(["saveReport", "confirmReport"]);
    const sendIdx = server.log.findIndex((l) => l.name === "confirmReport" && l.t === "send");
    const doneIdx = server.log.findIndex((l) => l.name === "saveReport" && l.t === "done");
    expect(doneIdx).toBeLessThan(sendIdx);
    expect(saves()).toEqual(["확정할 수정본"]);
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(screen.getByText("확정할 수정본")).toBeTruthy();
    expect(screen.queryByRole("textbox")).toBeNull();
    expect(okToasts().some((m) => m.includes("확정했습니다"))).toBe(true);
  });

  it("3-2 저장 실패 시 confirm API 0회, '저장 실패' 표시, 내용 유지", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "서버 오류" };
    await type("확정 전 저장 실패");
    await click(confirmBtn()); await flush();
    expect(confirms().length).toBe(0);
    expect(status()).toBe("저장 실패");
    expect(ta().value).toBe("확정 전 저장 실패");
    expect(errToasts().some((m) => m.includes("확정하지 않았습니다"))).toBe(true);
  });

  it("3-2b 확정 중 저장 응답 불일치 → confirm 0회", async () => {
    await mount([makeDoc(1)]);
    server.override.saveReport = (r) => ({ ...r, id: 2 });
    await type("불일치");
    await click(confirmBtn()); await flush();
    expect(confirms().length).toBe(0);
    expect(status()).toBe("저장 실패");
  });

  it("3-3 이미 저장된 내용은 재저장 없이 confirm 만", async () => {
    await mount([makeDoc(1)]);
    await type("먼저 저장"); await click(saveBtn()); await flush();
    await click(confirmBtn()); await flush();
    expect(saves()).toEqual(["먼저 저장"]);
    expect(confirms().length).toBe(1);
  });

  it("3-3b 처음 로딩한 그대로(수정 없음) 확정 → PUT 0회", async () => {
    await mount([makeDoc(1)]);
    await click(confirmBtn()); await flush();
    expect(saves()).toEqual([]);
    expect(confirms().length).toBe(1);
    expect(server.docs[1].state).toBe("COMPLETE");
  });

  it("3-4 확정 실패는 '저장 완료 · 확정 실패', 저장 실패는 '저장 실패'로 구분", async () => {
    await mount([makeDoc(1)]);
    server.mode.confirmReport = { fail: "확정 서버 오류" };
    await type("저장은 되고 확정은 실패");
    await click(confirmBtn()); await flush();
    expect(saves()).toEqual(["저장은 되고 확정은 실패"]);
    expect(status()).toBe("저장 완료 · 확정 실패");
    expect(saveBtn().disabled).toBe(true);
    // [v2 문구 변경] 확정 실패 시 getAnalysis 로 서버가 REPORT 임을 확인한 뒤 '확정하지 못했습니다'로 안내(ReportSection.js 345-348행)
    expect(server.sent("getAnalysis").length).toBe(2); // 최초 로딩 1 + 확정 결과 확인 1
    expect(errToasts().some((m) => m.includes("보고서 내용은 저장되었지만 확정하지 못했습니다"))).toBe(true);
    expect(server.docs[1].report.text).toBe("저장은 되고 확정은 실패");
    // 수정하면 확정 실패 표시가 사라지고 미저장으로
    await type("또 수정");
    expect(status()).toBe("미저장 변경 사항");
    // 저장 실패는 다른 문구
    server.mode.saveReport = { fail: "저장 서버 오류" };
    await click(saveBtn()); await flush();
    expect(status()).toBe("저장 실패");
  });

  it("3-5 확정 실패 후 재시도: 재저장 없이 confirm 다시 → 성공", async () => {
    await mount([makeDoc(1)]);
    server.mode.confirmReport = { fail: "일시 오류" };
    await type("재시도 확정 글");
    await click(confirmBtn()); await flush();
    server.mode.confirmReport = "auto";
    await click(confirmBtn()); await flush();
    expect(saves()).toEqual(["재시도 확정 글"]);
    expect(confirms().length).toBe(2);
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(screen.getByText("재시도 확정 글")).toBeTruthy();
  });

  const confirmMismatch = {
    "상태 REPORT 그대로": (r) => ({ ...r, state: "REPORT" }),
    "다른 검사 id": (r) => ({ ...r, id: 77 }),
    "보고서 내용 다름": (r) => ({ ...r, report: { ...r.report, text: "다른 글" } }),
    "응답 null": () => null,
  };
  for (const [label, fn] of Object.entries(confirmMismatch)) {
    // [v2 정책 변경] 이전: 응답이 이상하면 무조건 '확정 실패'. 변경 근거: 응답 불일치 시 getAnalysis 로 실제 서버 상태를 조회해
    // 서버가 COMPLETE(이 모의 서버는 응답만 바꾸고 상태는 확정됨)이면 정상 완료 화면을 보여 주도록 바뀜(ReportSection.js 333-343행).
    // 서버가 실제로 REPORT 인 경우는 issue32-v2.test.js B1/B4 에서 따로 검증.
    it(`3-6 [v2] 확정 응답 불일치(${label}) → 실제 서버 상태 조회 → 서버 COMPLETE 라 정상 완료 화면`, async () => {
      await mount([makeDoc(1)]);
      server.override.confirmReport = fn;
      await type("응답 확인용 글");
      await click(confirmBtn()); await flush();
      expect(confirms().length).toBe(1);
      expect(server.sent("getAnalysis").length).toBe(2);
      expect(server.docs[1].state).toBe("COMPLETE");
      expect(status()).toBeNull();
      expect(screen.getByText("보고서 다시 고치기")).toBeTruthy();
      expect(screen.getByRole("button", { name: /Word/ })).toBeTruthy(); // PR #36: 링크 → 버튼
      expect(screen.getByText("응답 확인용 글")).toBeTruthy();
      expect(okToasts()).toContain("보고서가 확정된 것을 확인했습니다.");
      expect(errToasts()).toEqual([]);
    });
  }

  // [v2 결함 해소] 이전 관찰(재시도 시 409 로 갇힘)이 해결됨: 첫 불일치 직후 상태 조회로 완료 화면이 되어 재시도 POST 자체가 없음
  it("3-6b [v2] 확정 응답 불일치 후 409 재시도로 갇히지 않음 → 조회로 완료 화면, 추가 confirm POST 0", async () => {
    await mount([makeDoc(1)]);
    server.override.confirmReport = (r) => ({ ...r, report: { ...r.report, text: "다른 글" } });
    await type("글"); await click(confirmBtn()); await flush();
    server.override = {};
    expect(screen.queryByRole("button", { name: /보고서 확정|확정 상태 확인/ })).toBeNull();
    expect(confirms().length).toBe(1);
    expect(server.log.filter((l) => l.name === "confirmReport" && l.t === "fail").length).toBe(0);
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(screen.getByText("보고서 다시 고치기")).toBeTruthy();
  });

  const blanks = {
    "빈 문자열": "",
    "일반 공백": "     ",
    "줄바꿈·탭": "\n\t\r\n  \n",
    "U+200B": "\u200B",
    "U+200B 여러 개 + 공백": " \u200B\u200B \u200B ",
    "U+200C/U+200D/U+FEFF/U+2060": "\u200C\u200D\uFEFF\u2060",
    "U+00A0(NBSP)": "\u00A0\u00A0",
    "U+3000(전각 공백)": "\u3000\u3000",
    "U+00AD(soft hyphen)": "\u00AD",
    "제어 문자 U+0000~U+001F": "\u0001\u0007\u001F",
  };
  for (const [label, value] of Object.entries(blanks)) {
    it(`3-7 보이지 않는 내용만 있는 보고서 확정 방지: ${label}`, async () => {
      await mount([makeDoc(1)]);
      await type(value);
      expect(confirmBtn().disabled).toBe(true);
      await click(confirmBtn()); await flush();
      expect(confirms().length).toBe(0);
      expect(saves().length).toBe(0);
      expect(server.docs[1].state).toBe("REPORT");
    });
  }

  it("3-7b 서버에 이미 공백만 저장된 보고서로 다시 열어도 확정 버튼 비활성", async () => {
    await mount([makeDoc(1, { report: { aiDraft: "초안", text: "\u200B \u200B", basis: {}, aiModel: "m" } })]);
    expect(confirmBtn().disabled).toBe(true);
  });

  // [v2 결함 해소] 이전 관찰(한계): 채움 문자만 있어도 확정 버튼 활성 → 이번 수정(hasReportContent 정규식에 추가)으로 차단됨
  const notCaught = {
    "U+3164(한글 채움 문자)": "\u3164",
    "U+115F/U+1160(한글 초성·중성 채움)": "\u115F\u1160",
    "U+2800(점자 빈칸)": "\u2800",
  };
  for (const [label, value] of Object.entries(notCaught)) {
    it(`3-7c [v2] 채움 문자 ${label}만 있으면 확정 버튼 비활성·API 0회`, async () => {
      await mount([makeDoc(1)]);
      await type(value);
      expect(confirmBtn().disabled).toBe(true);
      await click(confirmBtn()); await flush();
      expect(confirms().length).toBe(0);
      expect(saves().length).toBe(0);
    });
  }

  it("3-8 정상 한글 보고서 확정 성공(앞뒤 공백·U+200B 섞여도 본문 있으면 허용, 원문 그대로 저장)", async () => {
    await mount([makeDoc(1)]);
    const body = "\u200B 수검자는 전체 반응에서 형태 질이 양호하며,\n대인 관계 지표는 평균 범위입니다. ";
    await type(body);
    expect(confirmBtn().disabled).toBe(false);
    await click(confirmBtn()); await flush();
    expect(saves()).toEqual([body]);
    expect(server.docs[1].state).toBe("COMPLETE");
    expect(server.docs[1].report.text).toBe(body);
  });
});

// ───────────── 4. 중복 요청 방지 ─────────────
describe("4. 중복 요청 방지", () => {
  it("4-1 저장 버튼 연속 클릭(같은 tick 5회) → PUT 1회", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("연타");
    const b = saveBtn();
    await act(() => { for (let i = 0; i < 5; i++) fireEvent.click(b); });
    await tick(0);
    expect(saves().length).toBe(1);
    await act(async () => server.take("saveReport").ok()); await flush();
    expect(saves().length).toBe(1);
  });

  it("4-2 확정 버튼 연속 클릭 → PUT 1회, confirm 1회", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual"; server.mode.confirmReport = "manual";
    await type("확정 연타");
    const b = confirmBtn();
    await act(() => { for (let i = 0; i < 5; i++) fireEvent.click(b); });
    await tick(0);
    await act(async () => server.take("saveReport").ok()); await flush();
    await act(() => { for (let i = 0; i < 5; i++) fireEvent.click(b); });
    await act(async () => server.take("confirmReport").ok()); await flush();
    expect(saves().length).toBe(1);
    expect(confirms().length).toBe(1);
    expect(server.docs[1].state).toBe("COMPLETE");
  });

  it("4-3 저장 중 확정 시도 → 확정 버튼 비활성, 클릭해도 confirm 0회", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("저장 중 확정");
    await click(saveBtn()); await tick(0);
    expect(confirmBtn().disabled).toBe(true);
    await click(confirmBtn());
    await act(async () => server.take("saveReport").ok()); await flush();
    expect(confirms().length).toBe(0);
    expect(saves().length).toBe(1);
  });

  it("4-4 확정 중 저장·편집 시도 → 입력 무시, 저장 버튼 비활성, PUT 추가 없음", async () => {
    await mount([makeDoc(1)]);
    server.mode.confirmReport = "manual";
    await click(confirmBtn()); await tick(0);
    expect(status()).toBe("확정 처리 중");
    expect(ta().disabled).toBe(true);
    await type("확정 중 몰래 수정");
    expect(ta().value).toBe("AI 초안 1");
    await click(saveBtn());
    expect(saveBtn().disabled).toBe(true);
    expect(saves().length).toBe(0);
    await act(async () => server.take("confirmReport").ok()); await flush();
    expect(server.docs[1].report.text).toBe("AI 초안 1");
    expect(server.docs[1].state).toBe("COMPLETE");
  });

  it("4-4b 확정 중 'AI 초안으로 되돌리기' 비활성", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("수정");
    await click(confirmBtn()); await tick(0);
    expect(btn("AI 초안으로 되돌리기").disabled).toBe(true);
    await act(async () => server.take("saveReport").ok()); await flush();
  });

  it("4-5 저장 응답 대기 중 화면 이동(언마운트) → 늦은 응답 무시, 알림·오류 없음", async () => {
    const errSpy = vi.spyOn(console, "error");
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("이동 중 저장"); await click(saveBtn()); await tick(0);
    view.unmount();
    await act(async () => server.take("saveReport").ok()); await flush();
    expect(toasts.length).toBe(0);
    expect(errSpy).not.toHaveBeenCalled();
    expect(server.docs[1].report.text).toBe("이동 중 저장"); // 서버엔 반영됨
  });

  it("4-5b 확정 중 PUT 대기 중 화면 이동 → PUT 완료 뒤 confirm 호출 0회", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("이동 중 확정"); await click(confirmBtn()); await tick(0);
    view.unmount();
    await act(async () => server.take("saveReport").ok()); await flush();
    expect(confirms().length).toBe(0);
    expect(server.docs[1].state).toBe("REPORT");
    expect(toasts.length).toBe(0);
  });

  it("4-5c 저장 중 내부 링크 클릭 → 이동 차단 + '처리 중' 알림, confirm 창 없음", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("저장 중 이동"); await click(saveBtn()); await tick(0);
    window.confirm.mockClear();
    const prevented = await clickLink(linkByText("공지사항"));
    expect(prevented).toBe(true);
    expect(window.confirm).not.toHaveBeenCalled();
    expect(g.__navs).toEqual([]);
    expect(errToasts().some((m) => m.includes("보고서 처리 중"))).toBe(true);
    await act(async () => server.take("saveReport").ok()); await flush();
  });

  it("4-5d 저장 실패 직후 늦게 온 성공 없음: 실패 후 즉시 재클릭은 새 요청 1회만", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("A"); await click(saveBtn()); await tick(0);
    await act(async () => server.take("saveReport").fail("오류")); await flush();
    await click(saveBtn()); await click(saveBtn()); await tick(0);
    expect(saves()).toEqual(["A", "A"]);
    await act(async () => server.take("saveReport").ok()); await flush();
    expect(status()).toBe("✓ 저장 완료");
  });
});

// ───────────── 5. 미저장 내용 보호 ─────────────
describe("5. 미저장 내용 보호", () => {
  it("5-1 미저장 상태 beforeunload 경고, 저장 완료·수정 없음이면 경고 없음", async () => {
    await mount([makeDoc(1)]);
    expect(fireBeforeUnload()).toBe(false);
    await type("미저장");
    expect(fireBeforeUnload()).toBe(true);
    await click(saveBtn()); await flush();
    expect(fireBeforeUnload()).toBe(false);
  });

  // [v2 정책 변경] 이전: 되돌리면 경고 해제. 변경 근거: 저장 결과 불확실 상태(saveUncertain)에서는 되돌려도 이동 경고 유지,
  // 다시 저장에 성공해야 해제(ReportSection.js 47-48행)
  it("5-1b [v2] 저장 실패 상태 beforeunload 경고 유지, 되돌려도 유지, 재저장 성공 후 해제", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = { fail: "오류" };
    await type("실패"); await click(saveBtn()); await flush();
    expect(fireBeforeUnload()).toBe(true);
    await type("AI 초안 1");
    expect(fireBeforeUnload()).toBe(true);
    server.mode.saveReport = "auto";
    await click(saveBtn()); await flush();
    expect(fireBeforeUnload()).toBe(false);
  });

  it("5-1c 확정 완료(COMPLETE) 후 beforeunload 경고 없음", async () => {
    await mount([makeDoc(1)]);
    await type("확정"); await click(confirmBtn()); await flush();
    expect(fireBeforeUnload()).toBe(false);
  });

  const links = [
    ["내담자 리스트", () => linkByText("내담자 리스트"), "/"],
    ["로고", () => screen.getByRole("link", { name: "InkSight 처음 화면" }), "/"],
    ["공지사항", () => linkByText("공지사항"), "/notices"],
    // [PR #39 전제 변경] 이전: 비로그인 상태에서 '관리자' 링크 → 이후: 임상심리사 로그인 시 숨김이라 관리자 로그인 상태에서 검증(기대값 동일)
    ["관리자", () => linkByText("관리자"), "/admin", "admin"],
    ["검사 기록 단계(ExamSteps)", () => within(screen.getByRole("navigation", { name: "검사 진행 단계" })).getByRole("link", { name: /검사 기록/ }), "/exams/1/record"],
  ];
  for (const [label, get, href, login = "user"] of links) {
    it(`5-2 ${label} 링크: 미저장이면 확인창, 취소 → 이동 안 함·내용 유지`, async () => {
      await mount([makeDoc(1)], 1, { login });
      await type("지켜야 할 글");
      window.confirm = vi.fn(() => false);
      const prevented = await clickLink(get());
      expect(window.confirm).toHaveBeenCalledTimes(1);
      expect(window.confirm.mock.calls[0][0]).toContain("저장하지 않은 보고서");
      expect(prevented).toBe(true);
      expect(g.__navs).toEqual([]);
      expect(ta().value).toBe("지켜야 할 글");
      expect(status()).toBe("미저장 변경 사항");
    });
    it(`5-3 ${label} 링크: 확인 → 정상 이동(${href})`, async () => {
      await mount([makeDoc(1)], 1, { login });
      await type("버릴 글");
      window.confirm = vi.fn(() => true);
      await clickLink(get());
      expect(window.confirm).toHaveBeenCalledTimes(1);
      expect(g.__navs).toEqual([href]);
      expect(saves()).toEqual([]);
    });
    it(`5-4 ${label} 링크: 저장 완료 후엔 확인창 없이 이동`, async () => {
      await mount([makeDoc(1)], 1, { login });
      await type("저장할 글"); await click(saveBtn()); await flush();
      window.confirm = vi.fn(() => true);
      await clickLink(get());
      expect(window.confirm).not.toHaveBeenCalled();
      expect(g.__navs).toEqual([href]);
    });
  }

  it("5-5 새 탭 열기(Ctrl/Meta/Shift/Alt 클릭, 휠 클릭)는 확인창 없이 브라우저에 맡김", async () => {
    await mount([makeDoc(1)]);
    await type("미저장");
    for (const mod of [{ ctrlKey: true }, { metaKey: true }, { shiftKey: true }, { altKey: true }, { button: 1 }]) {
      await clickLink(linkByText("공지사항"), mod);
    }
    expect(window.confirm).not.toHaveBeenCalled();
    expect(g.__navs.every((n) => n.startsWith("browser:"))).toBe(true);
    expect(ta().value).toBe("미저장");
  });

  it("5-5b target=_blank 링크·download 링크·mailto 는 확인창 없음", async () => {
    await mount([makeDoc(1)]);
    await type("미저장");
    const host = document.createElement("div");
    host.innerHTML = '<a id="nt" href="/notices" target="_blank">n</a><a id="dl" href="/x.docx" download>d</a><a id="mt" href="mailto:a@b.c">m</a><a id="tp" href="/admin" target="_TOP">t</a>';
    document.body.appendChild(host);
    for (const id of ["nt", "dl", "mt"]) {
      const a = document.getElementById(id);
      a.addEventListener("click", (e) => e.preventDefault()); // jsdom 실제 이동 방지(버블 단계, 가드 뒤)
      await clickLink(a);
    }
    expect(window.confirm).not.toHaveBeenCalled();
    // [v2 결함 해소] 이전 관찰: target="_TOP" 이 가드에서 빠짐 → 이번 수정으로 _top/_parent 도 확인창 대상(ReportSection.js 100-107행)
    const tp = document.getElementById("tp");
    tp.addEventListener("click", (e) => e.preventDefault());
    await clickLink(tp);
    expect(window.confirm).toHaveBeenCalledTimes(1);
    host.remove();
  });

  it("5-6 동일 페이지 이동(단계 막대의 #summary, #report, 같은 경로 해시)은 확인창 없이 동작", async () => {
    await mount([makeDoc(1)]);
    await type("미저장");
    const nav = screen.getByRole("navigation", { name: "검사 진행 단계" });
    await clickLink(within(nav).getByRole("link", { name: /구조적 요약/ }));
    await clickLink(within(nav).getByRole("link", { name: /이전 단계/ }));
    expect(window.confirm).not.toHaveBeenCalled();
    expect(ta().value).toBe("미저장");
  });

  it("5-6b 같은 경로라도 쿼리가 다르면 확인창(다른 페이지로 간주)", async () => {
    await mount([makeDoc(1)]);
    await type("미저장");
    window.confirm = vi.fn(() => false);
    const a = document.createElement("a");
    a.href = window.location.pathname + "?x=1";
    document.body.appendChild(a);
    const prevented = await clickLink(a);
    expect(window.confirm).toHaveBeenCalledTimes(1);
    expect(prevented).toBe(true);
    a.remove();
  });

  it("5-7 이벤트 리스너: 입력을 여러 번 해도 click·beforeunload 각 1개만 유지, 저장/언마운트 시 모두 해제", async () => {
    const dAdd = vi.spyOn(document, "addEventListener");
    const dRem = vi.spyOn(document, "removeEventListener");
    const wAdd = vi.spyOn(window, "addEventListener");
    const wRem = vi.spyOn(window, "removeEventListener");
    const live = () => {
      const net = (add, rem, type, pred = () => true) =>
        add.mock.calls.filter((c) => c[0] === type && pred(c)).length - rem.mock.calls.filter((c) => c[0] === type && pred(c)).length;
      return {
        click: net(dAdd, dRem, "click", (c) => c[2] === true),
        unload: net(wAdd, wRem, "beforeunload"),
      };
    };
    await mount([makeDoc(1)]);
    expect(live()).toEqual({ click: 0, unload: 0 });
    for (let i = 0; i < 20; i++) await type("글" + i);
    expect(live()).toEqual({ click: 1, unload: 1 });
    // dirty 가 계속 true 인 동안 재등록하지 않음
    expect(dAdd.mock.calls.filter((c) => c[0] === "click" && c[2] === true).length).toBe(1);
    await click(saveBtn()); await flush();
    expect(live()).toEqual({ click: 0, unload: 0 });
    await type("다시 수정");
    expect(live()).toEqual({ click: 1, unload: 1 });
    view.unmount();
    expect(live()).toEqual({ click: 0, unload: 0 });
  });

  it("5-8 (한계) 프로그램 방식 이동(history.pushState / router.push)은 가드가 잡지 못함", async () => {
    await mount([makeDoc(1)]);
    await type("미저장");
    window.history.pushState(null, "", "/notices");
    expect(window.confirm).not.toHaveBeenCalled();
    window.history.pushState(null, "", "/exams/1/analysis");
  });
});

// ───────────── 6. 기존 기능 회귀 ─────────────
describe("6. 기존 기능 회귀", () => {
  it("6-1 AI 초안 복원: 확인 → 초안으로(미저장, PUT 없음) / 취소 → 변화 없음 / 같으면 버튼 숨김", async () => {
    await mount([makeDoc(1)]);
    expect(screen.queryByRole("button", { name: "AI 초안으로 되돌리기" })).toBeNull();
    await type("고친 글"); await click(saveBtn()); await flush();
    window.confirm = vi.fn(() => false);
    await click(btn("AI 초안으로 되돌리기"));
    expect(ta().value).toBe("고친 글");
    window.confirm = vi.fn(() => true);
    await click(btn("AI 초안으로 되돌리기"));
    expect(ta().value).toBe("AI 초안 1");
    expect(status()).toBe("미저장 변경 사항");
    expect(screen.queryByRole("button", { name: "AI 초안으로 되돌리기" })).toBeNull();
    await tick(5000);
    expect(saves()).toEqual(["고친 글"]);
    await click(saveBtn()); await flush();
    expect(server.docs[1].report.text).toBe("AI 초안 1");
  });

  it("6-2 확정 후 다시 고치기 → 편집 가능, 확정본 표시, 저장 완료, PUT 없음", async () => {
    await mount([makeDoc(1, { state: "COMPLETE", report: { aiDraft: "초안", text: "확정된 글", basis: { R: "20" }, aiModel: "m", confirmed: true } })]);
    expect(screen.queryByRole("textbox")).toBeNull();
    expect(screen.queryByRole("status")).toBeNull();
    await click(btn("보고서 다시 고치기")); await flush();
    expect(server.docs[1].state).toBe("REPORT");
    expect(ta().value).toBe("확정된 글");
    expect(status()).toBe("✓ 저장 완료");
    expect(saves()).toEqual([]);
  });

  it("6-3 구조적 요약 단계 복귀: 미저장 글 있어도 확인창 후 SUMMARY, 보고서 구역 잠금, PUT 없음", async () => {
    await mount([makeDoc(1)]);
    await type("미저장 글");
    window.confirm = vi.fn(() => true);
    await click(btn("점수 다시 고치기")); await flush();
    expect(window.confirm.mock.calls[0][0]).toContain("지금 고친 보고서 글은 바뀝니다");
    expect(server.docs[1].state).toBe("SUMMARY");
    expect(document.getElementById("report").dataset.locked).toBe("1");
    expect(saves()).toEqual([]);
    expect(fireBeforeUnload()).toBe(false);
  });

  it("6-3b 구조적 요약 복귀 확인창 취소 → 편집 내용 유지", async () => {
    await mount([makeDoc(1)]);
    await type("미저장 글");
    window.confirm = vi.fn(() => false);
    await click(btn("점수 다시 고치기")); await flush();
    expect(server.docs[1].state).toBe("REPORT");
    expect(ta().value).toBe("미저장 글");
  });

  it("6-3c 보고서 저장 중엔 '점수 다시 고치기' 비활성", async () => {
    await mount([makeDoc(1)]);
    server.mode.saveReport = "manual";
    await type("저장 중"); await click(saveBtn()); await tick(0);
    expect(btn("점수 다시 고치기").disabled).toBe(true);
    await act(async () => server.take("saveReport").ok()); await flush();
    expect(btn("점수 다시 고치기").disabled).toBe(false);
  });

  it("6-4 보고서 재생성(요약 복귀 → 점수 확정) → 새 초안으로 편집기 초기화, 저장 완료", async () => {
    await mount([makeDoc(1)]);
    await type("이전 글"); await click(saveBtn()); await flush();
    await click(btn("점수 다시 고치기")); await flush();
    await click(btn("점수 확정")); await flush();
    expect(server.docs[1].state).toBe("REPORT");
    expect(ta().value).toBe("새 AI 초안 #1");
    expect(status()).toBe("✓ 저장 완료");
    expect(saveBtn().disabled).toBe(true);
    await type("새 초안 수정"); await click(saveBtn()); await flush();
    expect(server.docs[1].report.text).toBe("새 초안 수정");
  });

  it("6-5 검사 간 데이터 혼입 방지: 1번 미저장 글이 2번 화면·서버에 섞이지 않음", async () => {
    await mount([makeDoc(1), makeDoc(2)]);
    await type("1번 미저장 글");
    g.__id = 2;
    window.history.replaceState(null, "", "/exams/2/analysis");
    view.rerender(React.createElement(AnalysisPage)); await flush();
    expect(ta().value).toBe("AI 초안 2");
    expect(status()).toBe("✓ 저장 완료");
    await click(confirmBtn()); await flush();
    expect(saves()).toEqual([]);
    expect(server.docs[2].report.text).toBe("AI 초안 2");
    expect(server.docs[1].report.text).toBe("AI 초안 1");
  });

  it("6-5b 1번 저장 대기 중 2번으로 전환 → 늦은 1번 응답이 2번 화면을 덮지 않음", async () => {
    await mount([makeDoc(1), makeDoc(2)]);
    server.mode.saveReport = "manual";
    await type("1번 글"); await click(saveBtn()); await tick(0);
    g.__id = 2;
    window.history.replaceState(null, "", "/exams/2/analysis");
    view.rerender(React.createElement(AnalysisPage)); await flush();
    expect(ta().value).toBe("AI 초안 2");
    await act(async () => server.take("saveReport").ok()); await flush();
    expect(ta().value).toBe("AI 초안 2");
    expect(screen.getByText(/C-2/)).toBeTruthy();
    expect(server.docs[1].report.text).toBe("1번 글");
    expect(server.docs[2].report.text).toBe("AI 초안 2");
  });

  // [PR #36 반영] 이전: <a href=api.docxUrl(id)> 링크. 변경: 버튼 → run(() => api.downloadDocx(id))
  it("6-6 Word 다운로드 버튼(확정 후): downloadDocx(검사 id) 1번 호출, 확인창 없음, 링크 아님", async () => {
    await mount([makeDoc(1)]);
    await click(confirmBtn()); await flush();
    expect(screen.queryByRole("link", { name: /Word/ })).toBeNull();
    const b = screen.getByRole("button", { name: /Word/ });
    expect(b.disabled).toBe(false);
    await click(b); await flush();
    expect(server.log.filter((l) => l.name === "downloadDocx").map((l) => l.id)).toEqual([1]);
    expect(window.confirm).not.toHaveBeenCalled();
    expect(errToasts()).toEqual([]);
  });

  it("6-7 근거 점수·AI 모델·'임상심리사 검토 필요' 안내 표시(편집·완료 모두)", async () => {
    await mount([makeDoc(1)]);
    const check = () => {
      const rep = document.getElementById("report");
      expect(within(rep).getByText("Zf")).toBeTruthy();
      expect(within(rep).getByText("12")).toBeTruthy();
      expect(within(rep).getByText("초안 작성: dummy-model")).toBeTruthy();
      expect(within(rep).getByText(/임상심리사 검토 필요/)).toBeTruthy();
    };
    check();
    await click(confirmBtn()); await flush();
    check();
  });

  it("6-8 상태 전환: SUMMARY 잠금 안내 / REPORT 편집 / COMPLETE 읽기 전용·상태 배지 없음", async () => {
    await mount([makeDoc(1, { state: "SUMMARY", report: null, summary: { confirmed: false, values: { 상단부: {} }, overrides: {}, notes: [] } })]);
    expect(screen.getByText(/구조적 요약점수를 확정하면 AI가 여기에 보고서 초안을 작성합니다/)).toBeTruthy();
    expect(screen.queryByRole("textbox")).toBeNull();
    await click(btn("점수 확정")); await flush();
    expect(ta().value).toBe("새 AI 초안 #1");
    expect(screen.getByText("해석 보고서 초안 (직접 고칠 수 있음)")).toBeTruthy();
    await click(confirmBtn()); await flush();
    expect(screen.queryByRole("status")).toBeNull();
    expect(screen.getByText("✓ 작성 완료")).toBeTruthy();
    expect(screen.getByText("새 AI 초안 #1")).toBeTruthy();
  });
});
