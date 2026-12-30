// PR #40 리뷰 1번 수정(ReportSection.js: isRejectedRequest + withErrorReason) 집중 검증.
// - 실제 lib/api.js(request, failure, ApiError, redirectToLogin), page.js, ReportSection.js 를 그대로 쓰고 fetch 만 가로챈다.
// - 실제 네트워크·백엔드·유료 API 호출 없음. 시간은 vi 가짜 타이머.
// - 로그인 상태(PR #39 이후 분석 화면 전제): /api/account/me → loggedIn true.
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import React from "react";
import { render, screen, fireEvent, act, cleanup } from "@testing-library/react";

const g = globalThis;
g.IS_REACT_ACT_ENVIRONMENT = true;
vi.mock("@/components/Toast", () => ({ useToast: () => g.__toast }));
vi.mock("next/navigation", () => ({ usePathname: () => "/exams/1/analysis", useParams: () => ({ id: "1" }), useRouter: () => ({ push() {}, replace() {} }) }));
// Next Link 흉내(manual-save.test.js 와 같은 방식): 가드가 막지 않으면 클라이언트 이동을 g.__clientNavs 에 기록
vi.mock("next/link", () => ({
  default: ({ children, href, onClick, ...p }) =>
    React.createElement("a", {
      href, ...p,
      onClick: (e) => {
        onClick?.(e);
        if (e.defaultPrevented) return;
        e.preventDefault();
        g.__clientNavs.push(href);
      },
    }, children),
}));
vi.mock("@/components/ReplaceWordsModal", () => ({ default: () => null }));
vi.mock("@/app/exams/[id]/analysis/CodingSection", () => ({ default: () => null }));

const { default: AnalysisPage } = await import("@/app/exams/[id]/analysis/page.js");

const ORIGINAL = "AI 초안 1";
const SAVE_BASE = "보고서를 저장하지 못했습니다. 작성 내용은 유지됩니다. 다시 저장해 주세요.";
const SAVE_BEFORE_CONFIRM_BASE = "보고서를 저장하지 못해 확정하지 않았습니다. 다시 시도해 주세요.";
const CONFIRM_REPORT_BASE = "보고서 내용은 저장되었지만 확정하지 못했습니다. 다시 시도해 주세요.";
const CONFIRM_UNKNOWN_BASE = "보고서 확정 결과를 확인하지 못했습니다. 확정 상태를 다시 확인하거나 화면을 새로고침해 주세요.";
const DEFAULT_REASON = "요청을 처리하지 못했습니다.";
const NETWORK_REASON = "서버에 연결하지 못했습니다. 백엔드가 실행 중인지 확인해 주세요.";
const LEAVE_UNSAVED = "저장하지 않은 보고서 수정 내용이 있습니다. 저장하지 않고 이동할까요?";
const LEAVE_UNCERTAIN = "보고서 확정 결과가 확인되지 않았습니다. 이 화면에서 이동할까요?";

// ── 가짜 백엔드(fetch) ────────────────────────────────────────────────
let server, toasts, navs;
function makeDoc(state = "REPORT", text = ORIGINAL) {
  return {
    id: 1, clientCode: "SYN-1", examDate: "2026-12-01", state, responses: [],
    summary: { confirmed: true, values: { 상단부: {} }, overrides: {}, notes: [] },
    report: { aiDraft: ORIGINAL, text, basis: { R: "20" }, aiModel: "dummy-model", confirmed: state === "COMPLETE" },
  };
}
const json = (status, body) =>
  new Response(body === undefined ? "" : JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
const html = (status) => new Response("<html><body>Gateway</body></html>", { status, headers: { "Content-Type": "text/html" } });
const errBody = (status, message) => json(status, { status, message, path: "/api/exams/1/report" });
const netFail = () => Promise.reject(new TypeError("Failed to fetch"));

function createServer(doc) {
  const s = { doc, calls: [], reply: {}, sent: (key) => s.calls.filter((c) => c.key === key) };
  globalThis.fetch = vi.fn(async (url, init = {}) => {
    const method = init.method || "GET";
    const p = new URL(String(url)).pathname;
    let key;
    if (method === "GET" && p === "/api/analysis") key = "GET analysis";
    else if (method === "PUT" && p === "/api/exams/1/report") key = "PUT report";
    else if (method === "POST" && p === "/api/exams/1/report/confirm") key = "POST confirm";
    else key = `${method} ${p}`;
    const body = init.body ? JSON.parse(init.body) : undefined;
    s.calls.push({ key, body });
    if (s.reply[key]) return s.reply[key]({ body });
    return s.apply(key, body);
  });
  s.apply = (key, body) => {
    if (key === "GET analysis") return json(200, s.doc);
    if (key === "GET /api/account/me") return json(200, { loggedIn: true, email: "tester@example.test" });
    if (key === "GET /api/auth/me") return json(200, { loggedIn: false });
    if (key === "PUT report") {
      if (s.doc.state !== "REPORT") return errBody(409, "보고서 작성 단계가 아닙니다.");
      s.doc = { ...s.doc, report: { ...s.doc.report, text: body.text ?? "" } };
      return json(200, s.doc);
    }
    if (key === "POST confirm") {
      if (s.doc.state !== "REPORT") return errBody(409, "보고서 작성 단계가 아닙니다.");
      s.doc = { ...s.doc, state: "COMPLETE", report: { ...s.doc.report, confirmed: true } };
      return json(200, s.doc);
    }
    return json(404, { message: "not found" });
  };
  return s;
}

// ── 화면 도우미 ───────────────────────────────────────────────────────
const tick = async () => { await act(() => vi.advanceTimersByTimeAsync(0)); };
const flush = async () => { for (let i = 0; i < 8; i++) await tick(); };
const ta = () => screen.getByRole("textbox");
const type = (v) => act(() => { fireEvent.change(ta(), { target: { value: v } }); });
const click = async (el) => { await act(() => { fireEvent.click(el); }); await flush(); };
const status = () => screen.queryAllByRole("status").map((e) => e.textContent.trim()).find((t) => /저장|확정|미저장/.test(t)) ?? null;
const saveBtn = () => screen.getByRole("button", { name: /^(보고서 저장|저장 중\.\.\.)$/ });
const confirmBtn = () => screen.getByRole("button", { name: /^(보고서 확정|확정 중\.\.\.|확정 상태 확인|확인 중\.\.\.)$/ });
const errToasts = () => toasts.filter((t) => t[1] === "error").map((t) => t[0]);
const okToasts = () => toasts.filter((t) => t[1] !== "error").map((t) => t[0]);
const fireBeforeUnload = () => {
  const ev = new Event("beforeunload", { cancelable: true });
  window.dispatchEvent(ev);
  return ev.defaultPrevented;
};
// 내부 링크('내담자 리스트') 클릭: 반환 = { confirmCalls, prevented }
const clickListLink = async (answer = false) => {
  window.confirm.mockClear();
  window.confirm.mockReturnValue(answer);
  const link = screen.getByRole("link", { name: "내담자 리스트" });
  const ev = new MouseEvent("click", { bubbles: true, cancelable: true, button: 0 });
  await act(() => { link.dispatchEvent(ev); });
  const moved = g.__clientNavs.length > 0;
  g.__clientNavs = [];
  return { confirmCalls: window.confirm.mock.calls.map((c) => c[0]), moved };
};

async function mount(doc = makeDoc()) {
  server = createServer(doc);
  window.history.replaceState(null, "", "/exams/1/analysis");
  render(React.createElement(AnalysisPage));
  await flush();
}

beforeEach(() => {
  vi.useFakeTimers();
  toasts = []; navs = []; g.__clientNavs = [];
  g.__toast = (m, k) => toasts.push([m, k]);
  vi.spyOn(window, "confirm").mockReturnValue(true);
  vi.spyOn(window, "scrollTo").mockImplementation(() => {});
  Element.prototype.scrollIntoView = () => {};
  vi.spyOn(console, "error").mockImplementation((...a) => {
    const msg = String(a[0]?.message || a[0]);
    if (msg.includes("Not implemented: navigation")) navs.push({ warned: fireBeforeUnload(), text: screen.queryByRole("textbox")?.value ?? null });
  });
});
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.restoreAllMocks();
});

// 서버가 저장 전에 거절하는 4xx (ReportService/SecurityConfig/GlobalExceptionHandler 문구 기준)
// [정책 변경 2026-12-17] isRejectedRequest 가 '4xx 전체' → [400,401,403,404,405,409,415] 로 좁아짐.
//   429 는 저장 전 거절로 보장되지 않아(프록시·제한 장치가 처리 후 낼 수 있음) 저장 불확실로 바뀌었으므로 REJECTED → UNCERTAIN 으로 옮김.
//   405·415 를 포함한 7개 상태 전체와 406·408·429 는 tests/report_status_policy/status-policy.test.js 에서 따로 검증한다.
const REJECTED = [
  ["400", () => errBody(400, "입력 값을 확인해 주세요."), "입력 값을 확인해 주세요."],
  ["401", () => errBody(401, "로그인이 필요합니다."), "로그인이 필요합니다."],
  ["403", () => errBody(403, "요청이 거부되었습니다. 페이지를 새로 고친 뒤 다시 시도해 주세요."), "요청이 거부되었습니다. 페이지를 새로 고친 뒤 다시 시도해 주세요."],
  ["404", () => errBody(404, "검사를 찾을 수 없습니다."), "검사를 찾을 수 없습니다."],
  ["409", () => errBody(409, "보고서 작성 단계가 아닙니다."), "보고서 작성 단계가 아닙니다."],
];
// 서버 반영 여부를 알 수 없는 실패
const UNCERTAIN = [
  ["500 JSON", () => errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."), "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."],
  ["502 HTML", () => html(502), DEFAULT_REASON],
  ["503 JSON", () => errBody(503, "분석하지 못했습니다. 잠시 후 다시 시도해 주세요."), "분석하지 못했습니다. 잠시 후 다시 시도해 주세요."],
  ["504 본문 없음", () => new Response("", { status: 504 }), DEFAULT_REASON],
  ["네트워크(status 0)", netFail, NETWORK_REASON],
  // [정책 변경] 이전엔 REJECTED 에 있던 429. 이제 새 저장 불확실성을 만든다.
  ["429 JSON(정책 변경: 거절→불확실)", () => errBody(429, "잠시 후 다시 시도해 주세요."), "잠시 후 다시 시도해 주세요."],
];

// ══════════════════════════════════════════════════════════════════════
describe("F1. 4xx 저장 거절: 사유 표시 + 새 불확실성 없음", () => {
  for (const [name, reply, reason] of REJECTED) {
    it(`F1 ${name}: 사유 포함 알림, 편집 유지, 확정 요청 없음, 서버 불변 → 기존 저장 내용으로 되돌리면 경고 해제`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      await type("고친 보고서");
      await click(saveBtn());
      expect(errToasts()).toEqual([`${SAVE_BASE} 사유: ${reason}`]);
      expect(ta().value).toBe("고친 보고서");
      expect(status()).toBe("저장 실패");
      expect(saveBtn().disabled).toBe(false);
      expect(server.sent("POST confirm")).toHaveLength(0);
      expect(server.doc.report.text).toBe(ORIGINAL);
      expect(fireBeforeUnload()).toBe(true); // 고친 내용이 아직 미저장이라 경고
      // 기존 저장 내용으로 되돌림 → 서버와 같으므로 경고·저장 버튼 해제
      await type(ORIGINAL);
      expect(status()).toBe("✓ 저장 완료");
      expect(fireBeforeUnload()).toBe(false);
      expect(saveBtn().disabled).toBe(true);
      const link = await clickListLink(false);
      expect(link.confirmCalls).toEqual([]);
      expect(link.moved).toBe(true); // 확인창 없이 이동
    });
  }

  it("F1b 401 저장 거절: 분석 화면 유지(로그인 이동 없음), 미저장 경고 활성(작성 내용 보호)", async () => {
    await mount();
    server.reply["PUT report"] = () => errBody(401, "로그인이 필요합니다.");
    await type("저장 안 된 소견");
    await click(saveBtn());
    // [PR #45 정책 변경] 이전: 이동 시도 1회(경고 활성) → 이후: 이동 시도 없음, 경고는 유지
    expect(navs).toEqual([]);
    expect(fireBeforeUnload()).toBe(true);
    expect(ta().value).toBe("저장 안 된 소견");
  });

  // [정책 변경] 이전: 429 로 시험. 429 는 이제 저장 불확실이라 되돌린 뒤 확정하면 PUT 을 다시 보내는 것이 맞다(F2b·fix2 P2b 가 검증).
  //   '거절 후 되돌리면 PUT 재전송 없음' 의도는 그대로 두고, 여전히 거절로 분류되는 409 로 바꿈.
  it("F1c 4xx(409, 거절 분류) 후 되돌린 상태에서 확정 → 저장 PUT 다시 보내지 않고 확정 POST 만 1회", async () => {
    await mount();
    server.reply["PUT report"] = () => errBody(409, "보고서 작성 단계가 아닙니다.");
    await type("고친 보고서");
    await click(saveBtn());
    await type(ORIGINAL);
    delete server.reply["PUT report"];
    await click(confirmBtn());
    expect(server.sent("PUT report")).toHaveLength(1);
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(server.doc.state).toBe("COMPLETE");
    expect(okToasts()).toContain("보고서를 확정했습니다. 이제 내려받을 수 있습니다.");
  });
});

// ══════════════════════════════════════════════════════════════════════
describe("F2. 5xx·네트워크 저장 실패: 사유 표시 + 저장 불확실성 유지", () => {
  for (const [name, reply, reason] of UNCERTAIN) {
    it(`F2 ${name}: 사유 포함 알림 → 되돌려도 '저장 결과 확인 필요', beforeunload·링크 경고 유지 → 재저장 성공 시 해제`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      await type("고친 보고서");
      await click(saveBtn());
      expect(errToasts()).toEqual([`${SAVE_BASE} 사유: ${reason}`]);
      expect(status()).toBe("저장 실패");
      expect(server.sent("POST confirm")).toHaveLength(0);
      await type(ORIGINAL);
      expect(status()).toBe("저장 결과 확인 필요 · 다시 저장");
      expect(saveBtn().disabled).toBe(false);
      expect(fireBeforeUnload()).toBe(true);
      const link = await clickListLink(false);
      expect(link.confirmCalls).toEqual([LEAVE_UNSAVED]);
      expect(link.moved).toBe(false); // 취소 → 이동 안 함
      expect(ta().value).toBe(ORIGINAL);
      delete server.reply["PUT report"];
      await click(saveBtn());
      expect(status()).toBe("✓ 저장 완료");
      expect(fireBeforeUnload()).toBe(false);
      expect(server.doc.report.text).toBe(ORIGINAL);
    });
  }

  it("F2b 5xx 후 되돌린 상태에서 확정 → 되돌린 내용을 먼저 PUT 한 뒤 POST", async () => {
    await mount();
    server.reply["PUT report"] = () => errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.");
    await type("고친 보고서");
    await click(saveBtn());
    await type(ORIGINAL);
    delete server.reply["PUT report"];
    await click(confirmBtn());
    expect(server.sent("PUT report").map((c) => c.body.text)).toEqual(["고친 보고서", ORIGINAL]);
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(server.doc.state).toBe("COMPLETE");
  });
});

// ══════════════════════════════════════════════════════════════════════
describe("F3. JSON 이 아닌 오류 응답 → 기본 오류 문구", () => {
  const cases = [
    ["400 HTML(4xx, 거절 분류)", () => html(400), false],
    ["404 빈 본문(4xx, 거절 분류)", () => new Response("", { status: 404 }), false],
    ["500 HTML", () => html(500), true],
    ["500 JSON 이지만 message 없음", () => json(500, { status: 500 }), true],
    ["503 text/plain", () => new Response("Service Unavailable", { status: 503, headers: { "Content-Type": "text/plain" } }), true],
  ];
  for (const [name, reply, uncertain] of cases) {
    it(`F3 ${name}: '사유: ${DEFAULT_REASON}' 표시, 불확실성=${uncertain}`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      await type("고친 보고서");
      await click(saveBtn());
      expect(errToasts()).toEqual([`${SAVE_BASE} 사유: ${DEFAULT_REASON}`]);
      await type(ORIGINAL);
      expect(status()).toBe(uncertain ? "저장 결과 확인 필요 · 다시 저장" : "✓ 저장 완료");
      expect(fireBeforeUnload()).toBe(uncertain);
    });
  }
});

// ══════════════════════════════════════════════════════════════════════
describe("F4. 비정상 성공 응답(200) → 저장 불확실성 유지", () => {
  const cases = [
    ["본문 다름(서버는 다른 글 저장)", () => json(200, { ...makeDoc(), report: { ...makeDoc().report, text: "다른 글" } })],
    ["상태 COMPLETE", () => json(200, makeDoc("COMPLETE", "고친 보고서"))],
    ["다른 검사 id", () => json(200, { ...makeDoc("REPORT", "고친 보고서"), id: 2 })],
    ["JSON 아님(text/plain → null)", () => new Response("OK", { status: 200, headers: { "Content-Type": "text/plain" } })],
    ["JSON null", () => json(200, null)],
  ];
  for (const [name, reply] of cases) {
    it(`F4 ${name}: 저장 실패 알림(사유 없음), 되돌려도 '저장 결과 확인 필요'·경고 유지, 확정 요청 없음`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      await type("고친 보고서");
      await click(saveBtn());
      // 응답 불일치는 ApiError 가 아니므로 기본 문구만(서버 사유 없음)
      expect(errToasts()).toEqual([SAVE_BASE]);
      expect(server.sent("POST confirm")).toHaveLength(0);
      await type(ORIGINAL);
      expect(status()).toBe("저장 결과 확인 필요 · 다시 저장");
      expect(fireBeforeUnload()).toBe(true);
    });
  }
});

// ══════════════════════════════════════════════════════════════════════
describe("F5. 불확실성은 정상 저장 확인 전까지 4xx 로 해제되지 않는다", () => {
  it("F5 500 → 재저장 401 → 되돌려도 불확실 유지 → 정상 저장 성공 시 해제", async () => {
    await mount();
    server.reply["PUT report"] = () => errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.");
    await type("고친 보고서");
    await click(saveBtn());
    server.reply["PUT report"] = () => errBody(401, "로그인이 필요합니다.");
    await click(saveBtn());
    expect(errToasts()[1]).toBe(`${SAVE_BASE} 사유: 로그인이 필요합니다.`);
    // [PR #45 정책 변경] 이전: 401 때 이동 시도(경고 활성) → 이후: 이동 시도 없음, 내용·경고 유지
    expect(navs).toEqual([]);
    expect(ta().value).toBe("고친 보고서");
    expect(fireBeforeUnload()).toBe(true);
    await type(ORIGINAL);
    expect(status()).toBe("저장 결과 확인 필요 · 다시 저장");
    expect(fireBeforeUnload()).toBe(true);
    expect((await clickListLink(false)).confirmCalls).toEqual([LEAVE_UNSAVED]);
    delete server.reply["PUT report"];
    await click(saveBtn());
    expect(status()).toBe("✓ 저장 완료");
    expect(fireBeforeUnload()).toBe(false);
    expect((await clickListLink(false)).confirmCalls).toEqual([]);
    expect(server.doc.report.text).toBe(ORIGINAL);
  });

  it("F5b 500 → 되돌린 뒤(불확실만 남음) 재저장 401·409·429 연속 → 계속 불확실 → 정상 저장 성공 시 해제", async () => {
    await mount();
    server.reply["PUT report"] = () => errBody(503, "분석하지 못했습니다. 잠시 후 다시 시도해 주세요.");
    await type("고친 보고서");
    await click(saveBtn());
    await type(ORIGINAL);
    for (const [st, msg] of [[401, "로그인이 필요합니다."], [409, "보고서 작성 단계가 아닙니다."], [429, "잠시 후 다시 시도해 주세요."]]) {
      server.reply["PUT report"] = () => errBody(st, msg);
      await click(saveBtn());
      expect(errToasts().at(-1)).toBe(`${SAVE_BASE} 사유: ${msg}`);
      await type(ORIGINAL + " "); await type(ORIGINAL); // saveFailed 표시 해제 후 상태 확인
      expect(status()).toBe("저장 결과 확인 필요 · 다시 저장");
      expect(fireBeforeUnload()).toBe(true);
    }
    delete server.reply["PUT report"];
    await click(saveBtn());
    expect(status()).toBe("✓ 저장 완료");
    expect(fireBeforeUnload()).toBe(false);
  });
});

// ══════════════════════════════════════════════════════════════════════
describe("F6. 저장 실패 시 확정 API 를 호출하지 않는다", () => {
  for (const [name, reply, reason] of [...REJECTED, ...UNCERTAIN]) {
    it(`F6 미저장 상태에서 확정 → 저장 ${name} → POST 0, 사유 포함 알림, 입력 유지`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      await type("확정하려던 소견");
      await click(confirmBtn());
      expect(server.sent("PUT report")).toHaveLength(1);
      expect(server.sent("POST confirm")).toHaveLength(0);
      expect(server.doc.state).toBe("REPORT");
      expect(errToasts()).toEqual([`${SAVE_BEFORE_CONFIRM_BASE} 사유: ${reason}`]);
      expect(ta().value).toBe("확정하려던 소견");
      expect(fireBeforeUnload()).toBe(true);
    });
  }
  it("F6b 미저장 상태에서 확정 → 저장 응답 불일치(200) → POST 0, 사유 없는 기본 문구", async () => {
    await mount();
    server.reply["PUT report"] = () => json(200, makeDoc("REPORT", "다른 글"));
    await type("확정하려던 소견");
    await click(confirmBtn());
    expect(server.sent("POST confirm")).toHaveLength(0);
    expect(errToasts()).toEqual([SAVE_BEFORE_CONFIRM_BASE]);
  });
});

// ══════════════════════════════════════════════════════════════════════
describe("F7. 확정 실패 후 GET 재조회 유지(4xx 포함)", () => {
  for (const [name, reply] of [...REJECTED, ...UNCERTAIN]) {
    it(`F7 확정 POST ${name} → GET /api/analysis 정확히 1회`, async () => {
      await mount();
      server.reply["POST confirm"] = reply;
      const before = server.sent("GET analysis").length;
      await click(confirmBtn());
      expect(server.sent("POST confirm")).toHaveLength(1);
      expect(server.sent("GET analysis").length - before).toBe(1);
    });
  }
});

describe("F8. 확정 409 후 GET 결과 COMPLETE → 확정 성공 처리", () => {
  it("F8 409(이미 확정) + GET COMPLETE → 완료 화면, 성공 알림, 오류 알림 없음, 추가 POST 0", async () => {
    await mount();
    server.reply["POST confirm"] = () => {
      server.doc = { ...server.doc, state: "COMPLETE", report: { ...server.doc.report, confirmed: true } };
      return errBody(409, "보고서 작성 단계가 아닙니다.");
    };
    await click(confirmBtn());
    expect(errToasts()).toEqual([]);
    expect(okToasts()).toContain("보고서가 확정된 것을 확인했습니다.");
    expect(screen.queryByRole("textbox")).toBeNull();
    expect(screen.getByRole("button", { name: /Word/ }).disabled).toBe(false);
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(fireBeforeUnload()).toBe(false);
  });
});

describe("F9. 확정 실패 후 GET 결과 REPORT → 서버 사유 + 재시도 안내", () => {
  for (const [name, reply, reason] of [
    ["400 빈 보고서", () => errBody(400, "보고서 내용이 비어 있습니다."), "보고서 내용이 비어 있습니다."],
    ["401", () => errBody(401, "로그인이 필요합니다."), "로그인이 필요합니다."],
    ["409", () => errBody(409, "보고서 작성 단계가 아닙니다."), "보고서 작성 단계가 아닙니다."],
    ["500", () => errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."), "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."],
    ["502 HTML", () => html(502), DEFAULT_REASON],
    ["네트워크", netFail, NETWORK_REASON],
  ]) {
    it(`F9 확정 ${name} + GET REPORT → '${CONFIRM_REPORT_BASE} 사유: …', '저장 완료 · 확정 실패', 재시도 성공`, async () => {
      await mount();
      server.reply["POST confirm"] = reply;
      await click(confirmBtn());
      expect(errToasts()).toEqual([`${CONFIRM_REPORT_BASE} 사유: ${reason}`]);
      expect(status()).toBe("저장 완료 · 확정 실패");
      expect(confirmBtn().textContent).toBe("보고서 확정");
      expect(confirmBtn().disabled).toBe(false);
      expect(ta().disabled).toBe(false);
      expect(fireBeforeUnload()).toBe(false);
      delete server.reply["POST confirm"];
      await click(confirmBtn());
      expect(server.doc.state).toBe("COMPLETE");
      expect(okToasts()).toContain("보고서를 확정했습니다. 이제 내려받을 수 있습니다.");
    });
  }
  it("F9b 확정 200 이지만 응답 불일치 + GET REPORT → 사유 없는 기본 문구(ApiError 아님)", async () => {
    await mount();
    server.reply["POST confirm"] = () => json(200, makeDoc("REPORT"));
    await click(confirmBtn());
    expect(errToasts()).toEqual([CONFIRM_REPORT_BASE]);
    expect(status()).toBe("저장 완료 · 확정 실패");
  });
});

describe("F10. 확정 실패 후 GET 도 실패 → 서버 사유(확정 POST 의 사유) + 확정 불확실성", () => {
  for (const [name, reply, reason] of [
    ["500", () => errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."), "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."],
    ["409", () => errBody(409, "보고서 작성 단계가 아닙니다."), "보고서 작성 단계가 아닙니다."],
    ["504 본문 없음", () => new Response("", { status: 504 }), DEFAULT_REASON],
    ["네트워크", netFail, NETWORK_REASON],
  ]) {
    it(`F10 확정 ${name} + GET 503 → 사유는 확정 POST 것, '확정 결과 확인 필요', 편집 잠금, 이동 경고`, async () => {
      await mount();
      server.reply["POST confirm"] = reply;
      server.reply["GET analysis"] = () => errBody(503, "GET-조회-사유-표시되면-안됨");
      await click(confirmBtn());
      expect(errToasts()).toEqual([`${CONFIRM_UNKNOWN_BASE} 사유: ${reason}`]);
      expect(errToasts()[0]).not.toContain("GET-조회-사유");
      expect(status()).toBe("확정 결과 확인 필요");
      expect(confirmBtn().textContent).toBe("확정 상태 확인");
      expect(ta().disabled).toBe(true);
      expect(saveBtn().disabled).toBe(true);
      expect(fireBeforeUnload()).toBe(true);
      expect((await clickListLink(false)).confirmCalls).toEqual([LEAVE_UNCERTAIN]);
    });
  }
});

describe("F11. 확정 불확실 상태에서는 POST 없이 GET 만", () => {
  it("F11 '확정 상태 확인' 3번(조회 계속 실패) → POST 1회 그대로, GET 만 증가 → 조회 성공(COMPLETE) 시 완료", async () => {
    await mount();
    server.reply["POST confirm"] = () => errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.");
    server.reply["GET analysis"] = netFail;
    await click(confirmBtn());
    const getsAfterFirst = server.sent("GET analysis").length;
    for (let i = 0; i < 3; i++) {
      await click(confirmBtn());
      expect(status()).toBe("확정 결과 확인 필요");
    }
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(server.sent("PUT report")).toHaveLength(0);
    expect(server.sent("GET analysis").length - getsAfterFirst).toBe(3);
    // 재조회 실패 알림은 사유 없는 고정 문구(새 ApiError 사유는 붙이지 않음)
    expect(errToasts().slice(1)).toEqual(Array(3).fill("보고서 확정 결과를 확인하지 못했습니다. 다시 확인하거나 화면을 새로고침해 주세요."));
    server.doc = { ...server.doc, state: "COMPLETE", report: { ...server.doc.report, confirmed: true } };
    delete server.reply["GET analysis"];
    await click(confirmBtn());
    expect(okToasts()).toContain("보고서가 확정된 것을 확인했습니다.");
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(screen.queryByRole("textbox")).toBeNull();
  });

  it("F11b 불확실 상태에서 조회 결과 REPORT → POST 없이 '아직 확정되지 않았습니다' 후 다시 확정하면 그때 POST", async () => {
    await mount();
    server.reply["POST confirm"] = () => errBody(502, "x");
    server.reply["GET analysis"] = netFail;
    await click(confirmBtn());
    delete server.reply["GET analysis"];
    await click(confirmBtn());
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(errToasts().at(-1)).toBe("보고서가 아직 확정되지 않았습니다. 다시 확정해 주세요.");
    expect(status()).toBe("저장 완료 · 확정 실패");
    delete server.reply["POST confirm"];
    await click(confirmBtn());
    expect(server.sent("POST confirm")).toHaveLength(2);
    expect(server.doc.state).toBe("COMPLETE");
  });
});
