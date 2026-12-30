// PR #40 리뷰 1 후속: ReportSection.js isRejectedRequest 정책 변경 검증
//   저장 전 거절(새 저장 불확실성 없음): 400, 401, 403, 404, 405, 409, 415
//   그 밖의 오류(406·408·429 등 나머지 4xx, 5xx, 네트워크, 비정상 응답): 저장 불확실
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
const EDITED = "고친 보고서";
const SAVE_BASE = "보고서를 저장하지 못했습니다. 작성 내용은 유지됩니다. 다시 저장해 주세요.";
const SAVE_BEFORE_CONFIRM_BASE = "보고서를 저장하지 못해 확정하지 않았습니다. 다시 시도해 주세요.";
const CONFIRM_REPORT_BASE = "보고서 내용은 저장되었지만 확정하지 못했습니다. 다시 시도해 주세요.";
const DEFAULT_REASON = "요청을 처리하지 못했습니다.";
const NETWORK_REASON = "서버에 연결하지 못했습니다. 백엔드가 실행 중인지 확인해 주세요.";
const LEAVE_UNSAVED = "저장하지 않은 보고서 수정 내용이 있습니다. 저장하지 않고 이동할까요?";
const ST_SAVED = "✓ 저장 완료";
const ST_FAILED = "저장 실패";
const ST_UNCERTAIN = "저장 결과 확인 필요 · 다시 저장";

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
const errBody = (status, message) => json(status, { status, message, path: "/api/exams/1/report" });
// Spring 기본 오류 본문(message 없음) → api.js 기본 문구
const springDefault = (status, error) => json(status, { timestamp: "2026-12-17T00:00:00Z", status, error, path: "/api/exams/1/report" });
const empty = (status) => new Response("", { status });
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
// '저장 실패' 표시(saveFailed)만 지우고 남은 상태(불확실 여부)를 본다: 입력 변경 시 saveFailed=false
const settle = async (value) => { await type(value + " "); await type(value); };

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

// ── 정책 표 ───────────────────────────────────────────────────────────
// 저장 전 거절 7종 [이름, 응답, 화면 사유]
const REJECTED7 = [
  ["400", () => errBody(400, "입력 값을 확인해 주세요."), "입력 값을 확인해 주세요."],
  ["401", () => errBody(401, "로그인이 필요합니다."), "로그인이 필요합니다."],
  ["403", () => errBody(403, "요청이 거부되었습니다. 페이지를 새로 고친 뒤 다시 시도해 주세요."), "요청이 거부되었습니다. 페이지를 새로 고친 뒤 다시 시도해 주세요."],
  ["404", () => errBody(404, "검사를 찾을 수 없습니다."), "검사를 찾을 수 없습니다."],
  ["405(Spring 기본 본문, message 없음)", () => springDefault(405, "Method Not Allowed"), DEFAULT_REASON],
  ["409", () => errBody(409, "보고서 작성 단계가 아닙니다."), "보고서 작성 단계가 아닙니다."],
  ["415(Spring 기본 본문, message 없음)", () => springDefault(415, "Unsupported Media Type"), DEFAULT_REASON],
];
// 저장 불확실을 유지해야 하는 4xx(요구 3종)
const UNCERTAIN_4XX = [
  ["406(본문 없음)", () => empty(406), DEFAULT_REASON],
  ["408(프록시 HTML)", () => new Response("<html>Request Timeout</html>", { status: 408, headers: { "Content-Type": "text/html" } }), DEFAULT_REASON],
  ["429(JSON 사유)", () => errBody(429, "잠시 후 다시 시도해 주세요."), "잠시 후 다시 시도해 주세요."],
];
// 경계 보강: 목록에 없는 다른 4xx 도 '나머지 오류' 로 불확실(정책 문구 '나머지 오류는 저장 불확실')
const UNCERTAIN_OTHER_4XX = [
  ["413", () => errBody(413, "요청 본문이 너무 큽니다."), "요청 본문이 너무 큽니다."],
  ["422", () => errBody(422, "처리할 수 없는 요청입니다."), "처리할 수 없는 요청입니다."],
];

// ══════════════════════════════════════════════════════════════════════
describe("P1. 저장 전 거절 7종(400·401·403·404·405·409·415): 새 저장 불확실성 없음", () => {
  for (const [name, reply, reason] of REJECTED7) {
    it(`P1 ${name}: 사유 알림·편집 유지·확정 0 → 기존 값으로 되돌리면 '저장 완료', 경고·확인창 없음`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      await type(EDITED);
      await click(saveBtn());
      expect(errToasts()).toEqual([`${SAVE_BASE} 사유: ${reason}`]);
      expect(ta().value).toBe(EDITED);
      expect(status()).toBe(ST_FAILED);
      expect(server.sent("POST confirm")).toHaveLength(0);
      expect(server.doc.report.text).toBe(ORIGINAL);
      expect(fireBeforeUnload()).toBe(true); // 고친 내용은 아직 미저장
      await type(ORIGINAL);
      expect(status()).toBe(ST_SAVED);
      expect(saveBtn().disabled).toBe(true);
      expect(fireBeforeUnload()).toBe(false);
      const link = await clickListLink(false);
      expect(link.confirmCalls).toEqual([]);
      expect(link.moved).toBe(true);
    });

    it(`P1b ${name}: 되돌린 뒤 확정 → 저장 PUT 재전송 없이 POST 1회로 확정`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      await type(EDITED);
      await click(saveBtn());
      await type(ORIGINAL);
      delete server.reply["PUT report"];
      await click(confirmBtn());
      expect(server.sent("PUT report")).toHaveLength(1);
      expect(server.sent("POST confirm")).toHaveLength(1);
      expect(server.doc.state).toBe("COMPLETE");
      expect(okToasts()).toContain("보고서를 확정했습니다. 이제 내려받을 수 있습니다.");
    });
  }
});

// ══════════════════════════════════════════════════════════════════════
describe("P2. 406·408·429 는 저장 불확실성을 유지한다", () => {
  for (const [name, reply, reason] of [...UNCERTAIN_4XX, ...UNCERTAIN_OTHER_4XX]) {
    it(`P2 ${name}: 사유 알림 → 되돌려도 '${ST_UNCERTAIN}', beforeunload·링크 경고 유지 → 정상 재저장 시 해제`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      await type(EDITED);
      await click(saveBtn());
      expect(errToasts()).toEqual([`${SAVE_BASE} 사유: ${reason}`]);
      expect(status()).toBe(ST_FAILED);
      expect(server.sent("POST confirm")).toHaveLength(0);
      await type(ORIGINAL);
      expect(status()).toBe(ST_UNCERTAIN);
      expect(saveBtn().disabled).toBe(false);
      expect(fireBeforeUnload()).toBe(true);
      const link = await clickListLink(false);
      expect(link.confirmCalls).toEqual([LEAVE_UNSAVED]);
      expect(link.moved).toBe(false);
      expect(ta().value).toBe(ORIGINAL);
      delete server.reply["PUT report"];
      await click(saveBtn());
      expect(status()).toBe(ST_SAVED);
      expect(fireBeforeUnload()).toBe(false);
      expect((await clickListLink(false)).confirmCalls).toEqual([]);
      expect(server.doc.report.text).toBe(ORIGINAL);
    });
  }

  for (const [name, reply] of UNCERTAIN_4XX) {
    it(`P2b ${name}: 되돌린 뒤 확정 → 되돌린 내용을 먼저 PUT 한 뒤 POST`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      await type(EDITED);
      await click(saveBtn());
      await type(ORIGINAL);
      delete server.reply["PUT report"];
      await click(confirmBtn());
      expect(server.sent("PUT report").map((c) => c.body.text)).toEqual([EDITED, ORIGINAL]);
      expect(server.sent("POST confirm")).toHaveLength(1);
      expect(server.doc.state).toBe("COMPLETE");
      expect(server.doc.report.text).toBe(ORIGINAL);
    });
  }
});

// ══════════════════════════════════════════════════════════════════════
describe("P3. 406 응답 전에 서버 저장이 이미 완료된 경우(실서버 D10 재현: Accept 협상 실패)", () => {
  // 서버는 본문을 저장한 뒤 406 을 돌려준다(Spring 은 핸들러 실행·저장 후 응답 직렬화 단계에서 406).
  const savedThen406 = ({ body }) => { server.apply("PUT report", body); return empty(406); };

  it("P3 저장 후 406 → 화면을 기존 값으로 되돌려도 저장 경고 유지(서버엔 고친 글이 남아 있음)", async () => {
    await mount();
    server.reply["PUT report"] = savedThen406;
    await type(EDITED);
    await click(saveBtn());
    expect(server.doc.report.text).toBe(EDITED); // 서버엔 이미 반영
    expect(errToasts()).toEqual([`${SAVE_BASE} 사유: ${DEFAULT_REASON}`]);
    await type(ORIGINAL); // 화면만 원래 값
    expect(server.doc.report.text).not.toBe(ta().value); // 화면 ≠ 서버
    expect(status()).toBe(ST_UNCERTAIN);
    expect(saveBtn().disabled).toBe(false);
    expect(fireBeforeUnload()).toBe(true);
    const link = await clickListLink(false);
    expect(link.confirmCalls).toEqual([LEAVE_UNSAVED]);
    expect(link.moved).toBe(false);
    expect(ta().value).toBe(ORIGINAL);
    // 다시 저장해야 화면 값이 서버에 반영되고 경고가 풀린다
    delete server.reply["PUT report"];
    await click(saveBtn());
    expect(server.sent("PUT report").map((c) => c.body.text)).toEqual([EDITED, ORIGINAL]);
    expect(server.doc.report.text).toBe(ORIGINAL);
    expect(status()).toBe(ST_SAVED);
    expect(fireBeforeUnload()).toBe(false);
  });

  it("P3b 저장 후 406 → 되돌린 뒤 확정 → 화면 값(기존 값)을 다시 PUT 한 뒤 확정, 서버에 고친 글로 확정되지 않음", async () => {
    await mount();
    server.reply["PUT report"] = savedThen406;
    await type(EDITED);
    await click(saveBtn());
    await type(ORIGINAL);
    delete server.reply["PUT report"];
    await click(confirmBtn());
    expect(server.sent("PUT report").map((c) => c.body.text)).toEqual([EDITED, ORIGINAL]);
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(server.doc.state).toBe("COMPLETE");
    expect(server.doc.report.text).toBe(ORIGINAL);
  });

  it("P3c 저장 후 406 → 되돌린 상태에서 링크 '이동' 선택 시에만 이동(확인창 1회), 경고 없이 조용히 빠지지 않음", async () => {
    await mount();
    server.reply["PUT report"] = savedThen406;
    await type(EDITED);
    await click(saveBtn());
    await type(ORIGINAL);
    const link = await clickListLink(true);
    expect(link.confirmCalls).toEqual([LEAVE_UNSAVED]);
    expect(link.moved).toBe(true);
  });

  it("P3d 저장 후 406 → 재저장도 401 → 되돌려도 불확실 유지(거절이 앞선 불확실을 지우지 않음)", async () => {
    await mount();
    server.reply["PUT report"] = savedThen406;
    await type(EDITED);
    await click(saveBtn());
    await type(ORIGINAL);
    server.reply["PUT report"] = () => errBody(401, "로그인이 필요합니다.");
    await click(saveBtn());
    expect(errToasts().at(-1)).toBe(`${SAVE_BASE} 사유: 로그인이 필요합니다.`);
    await settle(ORIGINAL);
    expect(status()).toBe(ST_UNCERTAIN);
    expect(fireBeforeUnload()).toBe(true);
    expect(server.doc.report.text).toBe(EDITED);
  });
});

// ══════════════════════════════════════════════════════════════════════
describe("P4. 기존 불확실 상태에서 401·409 가 와도 불확실성 유지 → 정상 재저장 시 해제", () => {
  const FIRST = [
    ["406", () => empty(406)],
    ["408", () => empty(408)],
    ["429", () => errBody(429, "잠시 후 다시 시도해 주세요.")],
    ["500", () => errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.")],
    ["네트워크", netFail],
  ];
  const THEN = [
    ["401", 401, "로그인이 필요합니다."],
    ["409", 409, "보고서 작성 단계가 아닙니다."],
  ];
  for (const [fName, fReply] of FIRST) {
    for (const [tName, st, msg] of THEN) {
      it(`P4 ${fName} 불확실 → 재저장 ${tName}: 사유 표시, 되돌린 상태에서도 '${ST_UNCERTAIN}'·경고 유지 → 정상 저장 성공 시 해제`, async () => {
        await mount();
        server.reply["PUT report"] = fReply;
        await type(EDITED);
        await click(saveBtn());
        await type(ORIGINAL);
        expect(status()).toBe(ST_UNCERTAIN);
        server.reply["PUT report"] = () => errBody(st, msg);
        await click(saveBtn());
        expect(errToasts().at(-1)).toBe(`${SAVE_BASE} 사유: ${msg}`);
        expect(status()).toBe(ST_FAILED);
        await settle(ORIGINAL);
        expect(status()).toBe(ST_UNCERTAIN);
        expect(saveBtn().disabled).toBe(false);
        expect(fireBeforeUnload()).toBe(true);
        expect((await clickListLink(false)).confirmCalls).toEqual([LEAVE_UNSAVED]);
        // 정상 재저장 → 해제
        delete server.reply["PUT report"];
        await click(saveBtn());
        expect(status()).toBe(ST_SAVED);
        expect(saveBtn().disabled).toBe(true);
        expect(fireBeforeUnload()).toBe(false);
        expect((await clickListLink(false)).confirmCalls).toEqual([]);
        expect(server.doc.report.text).toBe(ORIGINAL);
      });
    }
  }

  it("P4b 불확실(406) → 401 → 409 → 405 → 415 연속 거절 → 계속 불확실 → 정상 저장 시 해제", async () => {
    await mount();
    server.reply["PUT report"] = () => empty(406);
    await type(EDITED);
    await click(saveBtn());
    await type(ORIGINAL);
    for (const reply of [
      () => errBody(401, "로그인이 필요합니다."),
      () => errBody(409, "보고서 작성 단계가 아닙니다."),
      () => springDefault(405, "Method Not Allowed"),
      () => springDefault(415, "Unsupported Media Type"),
    ]) {
      server.reply["PUT report"] = reply;
      await click(saveBtn());
      await settle(ORIGINAL);
      expect(status()).toBe(ST_UNCERTAIN);
      expect(fireBeforeUnload()).toBe(true);
    }
    delete server.reply["PUT report"];
    await click(saveBtn());
    expect(status()).toBe(ST_SAVED);
    expect(fireBeforeUnload()).toBe(false);
  });

  it("P4c 불확실(429) 상태에서 확정 → 확정 전 저장 PUT 성공 → POST → 완료(확정 경로의 저장 성공도 불확실 해제)", async () => {
    await mount();
    server.reply["PUT report"] = () => errBody(429, "잠시 후 다시 시도해 주세요.");
    await type(EDITED);
    await click(saveBtn());
    await type(ORIGINAL);
    delete server.reply["PUT report"];
    await click(confirmBtn());
    expect(server.sent("PUT report").map((c) => c.body.text)).toEqual([EDITED, ORIGINAL]);
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(server.doc.state).toBe("COMPLETE");
    expect(screen.queryByRole("textbox")).toBeNull();
    expect(fireBeforeUnload()).toBe(false);
  });
});

// ══════════════════════════════════════════════════════════════════════
describe("P5. 저장 실패 시 확정 요청 차단", () => {
  const ALL = [
    ...REJECTED7,
    ...UNCERTAIN_4XX,
    ...UNCERTAIN_OTHER_4XX,
    ["500", () => errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."), "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."],
    ["네트워크", netFail, NETWORK_REASON],
  ];
  for (const [name, reply, reason] of ALL) {
    it(`P5 미저장 → 확정 → 저장 ${name}: POST 0, '${SAVE_BEFORE_CONFIRM_BASE} 사유: …', 입력 유지`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      await type("확정하려던 소견");
      await click(confirmBtn());
      expect(server.sent("PUT report")).toHaveLength(1);
      expect(server.sent("POST confirm")).toHaveLength(0);
      expect(server.doc.state).toBe("REPORT");
      expect(errToasts()).toEqual([`${SAVE_BEFORE_CONFIRM_BASE} 사유: ${reason}`]);
      expect(ta().value).toBe("확정하려던 소견");
      expect(ta().disabled).toBe(false);
      expect(fireBeforeUnload()).toBe(true);
    });
  }

  for (const [tName, st, msg] of [["401", 401, "로그인이 필요합니다."], ["409", 409, "보고서 작성 단계가 아닙니다."]]) {
    it(`P5b 불확실(406) 상태에서 확정 → 확정 전 저장 ${tName} → POST 0, 사유 표시, 불확실 유지`, async () => {
      await mount();
      server.reply["PUT report"] = () => empty(406);
      await type(EDITED);
      await click(saveBtn());
      await type(ORIGINAL);
      server.reply["PUT report"] = () => errBody(st, msg);
      await click(confirmBtn());
      expect(server.sent("PUT report")).toHaveLength(2);
      expect(server.sent("POST confirm")).toHaveLength(0);
      expect(errToasts().at(-1)).toBe(`${SAVE_BEFORE_CONFIRM_BASE} 사유: ${msg}`);
      await settle(ORIGINAL);
      expect(status()).toBe(ST_UNCERTAIN);
      expect(fireBeforeUnload()).toBe(true);
    });
  }
});

// ══════════════════════════════════════════════════════════════════════
describe("P6. 오류 사유 표시 유지(확정 경로 포함)", () => {
  it("P6 405·415 도 서버가 message 를 주면 그 사유를 그대로 표시", async () => {
    for (const [st, msg] of [[405, "허용되지 않은 요청 방식입니다."], [415, "지원하지 않는 형식입니다."]]) {
      cleanup(); toasts = [];
      await mount();
      server.reply["PUT report"] = () => errBody(st, msg);
      await type(EDITED);
      await click(saveBtn());
      expect(errToasts()).toEqual([`${SAVE_BASE} 사유: ${msg}`]);
    }
  });

  it("P6b 406 JSON message 가 있으면 사유로 표시(분류는 불확실)", async () => {
    await mount();
    server.reply["PUT report"] = () => errBody(406, "응답 형식을 맞출 수 없습니다.");
    await type(EDITED);
    await click(saveBtn());
    expect(errToasts()).toEqual([`${SAVE_BASE} 사유: 응답 형식을 맞출 수 없습니다.`]);
    await type(ORIGINAL);
    expect(status()).toBe(ST_UNCERTAIN);
  });

  for (const [name, reply, reason] of [
    ["405", () => springDefault(405, "Method Not Allowed"), DEFAULT_REASON],
    ["406", () => empty(406), DEFAULT_REASON],
    ["408", () => empty(408), DEFAULT_REASON],
    ["415", () => errBody(415, "지원하지 않는 형식입니다."), "지원하지 않는 형식입니다."],
    ["429", () => errBody(429, "잠시 후 다시 시도해 주세요."), "잠시 후 다시 시도해 주세요."],
  ]) {
    it(`P6c 확정 POST ${name} + GET REPORT → 재조회 1회, '${CONFIRM_REPORT_BASE} 사유: …', 재확정 가능`, async () => {
      await mount();
      server.reply["POST confirm"] = reply;
      const before = server.sent("GET analysis").length;
      await click(confirmBtn());
      expect(server.sent("GET analysis").length - before).toBe(1);
      expect(errToasts()).toEqual([`${CONFIRM_REPORT_BASE} 사유: ${reason}`]);
      expect(status()).toBe("저장 완료 · 확정 실패");
      expect(confirmBtn().disabled).toBe(false);
      delete server.reply["POST confirm"];
      await click(confirmBtn());
      expect(server.doc.state).toBe("COMPLETE");
    });
  }

  it("P6d 확정 POST 가 서버 확정 후 406 → GET COMPLETE → 확정 성공 처리, 오류 알림 없음, 추가 POST 0", async () => {
    await mount();
    server.reply["POST confirm"] = () => { server.apply("POST confirm"); return empty(406); };
    await click(confirmBtn());
    expect(errToasts()).toEqual([]);
    expect(okToasts()).toContain("보고서가 확정된 것을 확인했습니다.");
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(screen.queryByRole("textbox")).toBeNull();
    expect(fireBeforeUnload()).toBe(false);
  });
});
