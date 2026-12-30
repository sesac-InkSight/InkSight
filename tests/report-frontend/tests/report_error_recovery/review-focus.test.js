// PR #40 리뷰(김진욱) 1번·3번 집중 검증 — 격리 작업 폴더 전용, 원본 저장소에 넣지 않음.
// - 실제 lib/api.js(request, failure, redirectToLogin)와 실제 page.js·ReportSection.js 를 그대로 쓰고 fetch 만 가로챈다.
// - 실제 네트워크·백엔드·유료 API 호출 없음. 시간은 vi 가짜 타이머로만 흘린다.
// 테스트 이름 머리표
//   [보존]  수정 후에도 반드시 통과해야 하는 현재 동작
//   [결함]  리뷰가 요구한 바람직한 동작을 단언 → 현재 코드에서 실패하면 "재현된 결함"
//   [관찰]  현재 동작을 그대로 기록(통과 = 현재 그렇게 동작함). 수정 방향이 정해지면 기대값을 바꿔야 함
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import React from "react";
import { render, screen, fireEvent, act, cleanup } from "@testing-library/react";

const g = globalThis;
g.IS_REACT_ACT_ENVIRONMENT = true;
vi.mock("@/components/Toast", () => ({ useToast: () => g.__toast }));
vi.mock("next/navigation", () => ({ usePathname: () => "/exams/1/analysis", useParams: () => ({ id: "1" }), useRouter: () => ({ push() {}, replace() {} }) }));
vi.mock("@/components/ReplaceWordsModal", () => ({ default: () => null }));
vi.mock("@/app/exams/[id]/analysis/CodingSection", () => ({ default: () => null }));

const { api } = await import("@/lib/api");
const { default: AnalysisPage } = await import("@/app/exams/[id]/analysis/page.js");

// ── 가짜 백엔드(fetch) ────────────────────────────────────────────────
let server, toasts, navs;

function makeDoc(state = "REPORT", text = "AI 초안 1") {
  return {
    id: 1, clientCode: "SYN-1", examDate: "2026-12-01", state, responses: [],
    summary: { confirmed: true, values: { 상단부: {} }, overrides: {}, notes: [] },
    report: { aiDraft: "AI 초안 1", text, basis: { R: "20" }, aiModel: "dummy-model", confirmed: state === "COMPLETE" },
  };
}
const json = (status, body) =>
  new Response(body === undefined ? "" : JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
const html = (status) => new Response("<html><body>Bad Gateway</body></html>", { status, headers: { "Content-Type": "text/html" } });
const errBody = (status, message) => json(status, { status, message, code: null, success: false });
const hang = () => new Promise(() => {}); // 끝내 응답하지 않는 요청
const deferred = () => { let resolve, reject; const p = new Promise((a, b) => { resolve = a; reject = b; }); return { p, resolve, reject }; };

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
    s.calls.push({ key, body, signal: init.signal });
    if (s.reply[key]) return s.reply[key]({ body, init });
    return s.apply(key, body);
  });
  // ReportService 규칙의 최소 흉내(상태 검사 → 저장)
  s.apply = (key, body) => {
    if (key === "GET analysis") return json(200, s.doc);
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
const advance = async (ms) => { await act(() => vi.advanceTimersByTimeAsync(ms)); await flush(); };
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

async function mount(doc = makeDoc()) {
  server = createServer(doc);
  window.history.replaceState(null, "", "/exams/1/analysis");
  const r = render(React.createElement(AnalysisPage));
  await flush();
  return r;
}

beforeEach(() => {
  vi.useFakeTimers();
  toasts = []; navs = [];
  g.__toast = (m, k) => toasts.push([m, k]);
  vi.spyOn(window, "confirm").mockReturnValue(true);
  vi.spyOn(window, "scrollTo").mockImplementation(() => {});
  Element.prototype.scrollIntoView = () => {};
  // jsdom 은 location.assign 을 "Not implemented: navigation" 으로 알린다 → 이동 시도 기록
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

// ══════════════════════════════════════════════════════════════════════
// 리뷰 1. 저장 실패 시 서버 오류 사유
// ══════════════════════════════════════════════════════════════════════
const SAVE_CASES = [
  // [이름, 응답 만들기, 서버 사유(화면에 보여야 할 문구) 또는 null]
  ["400 잘못된 요청", () => errBody(400, "입력 값을 확인해 주세요."), "입력 값을 확인해 주세요."],
  ["401 로그인 만료", () => errBody(401, "로그인이 필요합니다."), "로그인이 필요합니다."],
  ["403 접근 권한 없음", () => errBody(403, "접근 권한이 없습니다."), "접근 권한이 없습니다."],
  ["404 검사 없음", () => errBody(404, "검사를 찾을 수 없습니다."), "검사를 찾을 수 없습니다."],
  ["409 단계 불일치", () => errBody(409, "보고서 작성 단계가 아닙니다."), "보고서 작성 단계가 아닙니다."],
  ["429 요청 제한", () => errBody(429, "잠시 후 다시 시도해 주세요."), "잠시 후 다시 시도해 주세요."],
  ["500 서버 오류", () => errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."), "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."],
  ["502 게이트웨이(HTML 본문)", () => html(502), "요청을 처리하지 못했습니다."],
  ["503 일시 중단", () => errBody(503, "분석하지 못했습니다. 잠시 후 다시 시도해 주세요."), "분석하지 못했습니다. 잠시 후 다시 시도해 주세요."],
  ["504 게이트웨이 시간 초과(본문 없음)", () => new Response("", { status: 504 }), "요청을 처리하지 못했습니다."],
  ["네트워크 연결 실패", () => Promise.reject(new TypeError("Failed to fetch")), "서버에 연결하지 못했습니다. 백엔드가 실행 중인지 확인해 주세요."],
];

describe("1-A. 수동 저장 실패: 상황별 현재 동작", () => {
  for (const [name, reply] of SAVE_CASES) {
    it(`[보존] ${name}: 편집 내용 유지, 확정 요청 없음, 저장 버튼 다시 활성(재저장 가능), 불확실 상태로 이동 경고`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      type("고친 보고서");
      await click(saveBtn());
      expect(ta().value).toBe("고친 보고서");
      expect(server.sent("POST confirm")).toHaveLength(0);
      expect(status()).toBe("저장 실패");
      expect(saveBtn().disabled).toBe(false);
      expect(ta().disabled).toBe(false);
      expect(fireBeforeUnload()).toBe(true);
      // 재저장: 서버 정상화 후 다시 누르면 저장 완료
      delete server.reply["PUT report"];
      await click(saveBtn());
      expect(status()).toBe("✓ 저장 완료");
      expect(server.doc.report.text).toBe("고친 보고서");
    });
  }

  for (const [name, reply, reason] of SAVE_CASES) {
    it(`[결함] ${name}: 서버(또는 api.js)가 준 사유가 알림에 보인다`, async () => {
      await mount();
      server.reply["PUT report"] = reply;
      type("고친 보고서");
      await click(saveBtn());
      const shown = errToasts().join(" / ");
      expect(shown, `실제 알림: ${shown}`).toContain(reason);
    });
  }

  it("[관찰] 저장 실패 알림 문구는 상태와 무관하게 한 가지다", async () => {
    const seen = new Set();
    for (const [, reply] of SAVE_CASES) {
      cleanup(); toasts = [];
      await mount();
      server.reply["PUT report"] = reply;
      type("고친 보고서");
      await click(saveBtn());
      errToasts().forEach((t) => seen.add(t));
    }
    // [리뷰 1 수정 후 기대값 변경] 이전: 상태와 무관한 한 가지 문구 → 이후: 기본 문구 + " 사유: " + 상태별 서버/api.js 사유
    expect([...seen]).toEqual([...new Set(SAVE_CASES.map(([, , reason]) => `보고서를 저장하지 못했습니다. 작성 내용은 유지됩니다. 다시 저장해 주세요. 사유: ${reason}`))]);
  });

  it("[보존] 응답 유실(서버는 반영 후 연결 끊김): 저장 결과 확인 필요로 남고, 되돌려도 재저장 요구", async () => {
    await mount();
    server.reply["PUT report"] = ({ body }) => { server.apply("PUT report", body); return Promise.reject(new TypeError("network")); };
    type("고친 보고서");
    await click(saveBtn());
    expect(server.doc.report.text).toBe("고친 보고서"); // 서버엔 반영됨
    expect(status()).toBe("저장 실패");
    type("AI 초안 1"); // 원문으로 되돌림
    expect(status()).toBe("저장 결과 확인 필요 · 다시 저장");
    expect(saveBtn().disabled).toBe(false);
  });

  it("[보존] 200 이지만 응답 내용 불일치(검사 ID/상태/본문): 저장 완료로 처리하지 않는다", async () => {
    for (const bad of [{ id: 2 }, { state: "COMPLETE" }, { text: "다른 글" }]) {
      cleanup(); toasts = [];
      await mount();
      server.reply["PUT report"] = ({ body }) => {
        const r = server.apply("PUT report", body);
        return r.json().then((d) => json(200, bad.text ? { ...d, report: { ...d.report, text: bad.text } } : { ...d, ...bad }));
      };
      type("고친 보고서");
      await click(saveBtn());
      expect(status(), JSON.stringify(bad)).toBe("저장 실패");
      expect(saveBtn().disabled).toBe(false);
    }
  });

  it("[관찰] 401: 분석 화면에서는 request() 가 로그인 화면 이동(location.assign)을 시도하지 않고, 미저장 내용 때문에 beforeunload 경고가 켜져 있다", async () => {
    await mount();
    server.reply["PUT report"] = () => errBody(401, "로그인이 필요합니다.");
    type("고친 보고서");
    await click(saveBtn());
    // [PR #45 정책 변경] 이전: 이동 시도 1회(경고 활성) → 이후: 이동 시도 없음
    expect(navs).toEqual([]);
    expect(ta().value).toBe("고친 보고서");
    expect(fireBeforeUnload()).toBe(true);
  });

  it("[관찰] 409 단계 불일치(다른 탭에서 확정됨): 재저장해도 계속 실패하고 화면 상태(REPORT)는 갱신되지 않는다", async () => {
    await mount();
    server.doc = { ...server.doc, state: "COMPLETE" }; // 다른 탭이 확정
    type("고친 보고서");
    await click(saveBtn());
    await click(saveBtn());
    expect(server.sent("PUT report")).toHaveLength(2);
    expect(server.sent("GET analysis")).toHaveLength(1); // 최초 로딩뿐, 재조회 없음
    expect(status()).toBe("저장 실패");
  });

  it("[결함] 미저장 상태에서 확정 → 저장 409: 확정 요청 없이 서버 사유가 알림에 보인다", async () => {
    await mount();
    server.reply["PUT report"] = () => errBody(409, "보고서 작성 단계가 아닙니다.");
    type("고친 보고서");
    await click(confirmBtn());
    expect(server.sent("POST confirm")).toHaveLength(0);
    expect(errToasts().join(" / ")).toContain("보고서 작성 단계가 아닙니다.");
  });
});

// ══════════════════════════════════════════════════════════════════════
// 리뷰 1. 확정 실패 시 서버 오류 사유와 재조회
// ══════════════════════════════════════════════════════════════════════
describe("1-B. 확정 실패: 재조회(reconcile) 보존 여부와 사유 표시", () => {
  it("[보존] 409 인데 실제로는 다른 탭/이전 요청이 같은 글로 확정 완료 → 재조회로 완료 처리(4xx 를 바로 '실패'로 끝내면 이 경로가 깨짐)", async () => {
    await mount();
    server.reply["POST confirm"] = () => {
      server.doc = { ...server.doc, state: "COMPLETE", report: { ...server.doc.report, confirmed: true } };
      return errBody(409, "보고서 작성 단계가 아닙니다.");
    };
    await click(confirmBtn());
    expect(server.sent("GET analysis")).toHaveLength(2);
    expect(okToasts()).toContain("보고서가 확정된 것을 확인했습니다.");
    expect(screen.queryByRole("textbox")).toBeNull(); // 읽기 화면
  });

  it("[보존] 500 인데 서버는 확정 반영(부분 성공) → 재조회로 완료 처리", async () => {
    await mount();
    server.reply["POST confirm"] = ({ body }) => { server.apply("POST confirm", body); return errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."); };
    await click(confirmBtn());
    expect(okToasts()).toContain("보고서가 확정된 것을 확인했습니다.");
  });

  it("[보존] 응답 유실(서버는 확정 반영) → 재조회로 완료 처리", async () => {
    await mount();
    server.reply["POST confirm"] = ({ body }) => { server.apply("POST confirm", body); return Promise.reject(new TypeError("network")); };
    await click(confirmBtn());
    expect(okToasts()).toContain("보고서가 확정된 것을 확인했습니다.");
  });

  it("[결함] 400 '보고서 내용이 비어 있습니다.'(서버 REPORT 유지) → 서버 사유가 알림에 보인다", async () => {
    await mount();
    server.reply["POST confirm"] = () => errBody(400, "보고서 내용이 비어 있습니다.");
    await click(confirmBtn());
    const shown = errToasts().join(" / ");
    expect(shown, `실제 알림: ${shown}`).toContain("보고서 내용이 비어 있습니다.");
  });

  it("[관찰] 400(서버 REPORT 유지) → 현재는 '저장되었지만 확정하지 못했습니다' 고정 문구, 확정 실패 상태, 재확정 가능", async () => {
    await mount();
    server.reply["POST confirm"] = () => errBody(400, "보고서 내용이 비어 있습니다.");
    await click(confirmBtn());
    // [리뷰 1 수정 후 기대값 변경] 이전: 고정 문구 → 이후: 고정 문구 + " 사유: 보고서 내용이 비어 있습니다."
    expect(errToasts()).toEqual(["보고서 내용은 저장되었지만 확정하지 못했습니다. 다시 시도해 주세요. 사유: 보고서 내용이 비어 있습니다."]);
    expect(status()).toBe("저장 완료 · 확정 실패");
    expect(confirmBtn().disabled).toBe(false);
    expect(ta().disabled).toBe(false);
  });

  it("[관찰] 409 + 서버가 SUMMARY 로 돌아감(다른 탭 '점수 다시 고치기') → 재조회 결과 'unknown' → 확정 결과 확인 필요로 잠김", async () => {
    await mount();
    server.reply["POST confirm"] = () => {
      server.doc = { ...server.doc, state: "SUMMARY", report: null };
      return errBody(409, "보고서 작성 단계가 아닙니다.");
    };
    await click(confirmBtn());
    expect(status()).toBe("확정 결과 확인 필요");
    expect(ta().disabled).toBe(true);
    expect(errToasts().at(-1)).toContain("확정 결과를 확인하지 못했습니다");
    // 상태 확인을 다시 눌러도 계속 unknown, 확정 POST 는 더 보내지 않음
    await click(confirmBtn());
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(status()).toBe("확정 결과 확인 필요");
  });

  it("[보존] 확정 500 + 재조회도 실패 → 확정 결과 확인 필요, 다시 누르면 GET 만(중복 POST 없음), 서버 정상화되면 결과 반영", async () => {
    await mount();
    server.reply["POST confirm"] = () => errBody(500, "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.");
    server.reply["GET analysis"] = () => errBody(503, "잠시 후 다시 시도해 주세요.");
    await click(confirmBtn());
    expect(status()).toBe("확정 결과 확인 필요");
    expect(ta().disabled).toBe(true);
    expect(fireBeforeUnload()).toBe(true);
    delete server.reply["GET analysis"];
    await click(confirmBtn());
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(status()).toBe("저장 완료 · 확정 실패"); // 서버 REPORT → 재확정 가능 상태
  });

  it("[관찰] 확정 401 → 재조회 GET 도 401: 로그인 이동 시도 없음, 확정 결과 확인 필요, 확정 불확실 보호로 이동 경고 활성", async () => {
    await mount();
    server.reply["POST confirm"] = () => errBody(401, "로그인이 필요합니다.");
    server.reply["GET analysis"] = () => errBody(401, "로그인이 필요합니다.");
    await click(confirmBtn());
    // [PR #45 정책 변경] 이전: 이동 시도 2회(경고 없음) → 이후: 이동 시도 없음. 재조회는 그대로 시도하고 확정 불확실 상태로 남는다
    expect(navs).toEqual([]);
    expect(server.sent("GET analysis").length).toBeGreaterThanOrEqual(2);
    expect(status()).toBe("확정 결과 확인 필요");
    // 이동 시도가 없으므로 '이동 순간 경고 없음'은 더 관찰할 수 없다. 남는 상태는 확정 불확실이라 [보존] 확정 500 테스트와 같이 경고가 켜진다
    expect(fireBeforeUnload()).toBe(true);
  });
});

// ══════════════════════════════════════════════════════════════════════
// 리뷰 3. 응답하지 않는 요청
// ══════════════════════════════════════════════════════════════════════
describe("3-A. 응답 없는 저장·확정·재조회: 화면 잠김 재현(가짜 타이머)", () => {
  it("[관찰] 저장 PUT 무응답 → 10분이 지나도 '저장 중', 편집창·저장·확정 버튼 잠김, 이동 경고만 유지", async () => {
    await mount();
    server.reply["PUT report"] = hang;
    type("고친 보고서");
    await click(saveBtn());
    await advance(10 * 60 * 1000);
    expect(status()).toBe("저장 중");
    expect(ta().disabled).toBe(true);
    expect(saveBtn().disabled).toBe(true);
    expect(confirmBtn().disabled).toBe(true);
    expect(fireBeforeUnload()).toBe(true);
    // 다시 눌러도 요청이 더 나가지 않음(복구 수단 없음)
    await click(saveBtn());
    expect(server.sent("PUT report")).toHaveLength(1);
  });

  // 알려진 결함: 요청 타임아웃 및 안전한 재시도 정책 구현 후 it으로 복원한다.
  it.fails("[알려진 결함] 저장 PUT 무응답 → 60초 안에 편집 잠금이 해제된다", async () => {
    await mount();
    server.reply["PUT report"] = hang;
    type("고친 보고서");
    await click(saveBtn());
    await advance(60 * 1000);
    expect(ta().disabled).toBe(false);
  });

  it("[관찰] 확정 POST 무응답(미저장 없음) → '확정 처리 중' 잠김 지속, beforeunload 경고 없음(알려진 한계 D6)", async () => {
    await mount();
    server.reply["POST confirm"] = hang;
    await click(confirmBtn());
    await advance(10 * 60 * 1000);
    expect(status()).toBe("확정 처리 중");
    expect(ta().disabled).toBe(true);
    expect(confirmBtn().disabled).toBe(true);
    expect(fireBeforeUnload()).toBe(false);
  });

  it("[관찰] 확정 POST 500 → 재조회 GET 무응답 → '확정 처리 중' 잠김 지속", async () => {
    await mount();
    server.reply["POST confirm"] = () => errBody(500, "x");
    let n = 0;
    server.reply["GET analysis"] = () => (++n === 1 ? hang() : json(200, server.doc));
    await click(confirmBtn());
    await advance(10 * 60 * 1000);
    expect(status()).toBe("확정 처리 중");
    expect(ta().disabled).toBe(true);
  });

  it("[관찰] 저장 무응답 중에는 페이지 전체 busy 라 다른 구역 버튼도 같이 잠긴다(run 공유)", async () => {
    await mount();
    server.reply["PUT report"] = hang;
    type("고친 보고서");
    await click(saveBtn());
    const enabled = screen.queryAllByRole("button").filter((b) => !b.disabled).map((b) => b.textContent.trim());
    expect(enabled.filter((t) => /저장|확정|되돌리기|다시 고치기/.test(t))).toEqual([]);
  });

  it("[보존] 무응답 중 화면을 떠난(언마운트) 뒤 늦게 응답이 와도 오류 없이 무시된다", async () => {
    const d = deferred();
    const r = await mount();
    server.reply["PUT report"] = () => d.p;
    type("고친 보고서");
    await click(saveBtn());
    r.unmount();
    d.resolve(json(200, { ...server.doc, report: { ...server.doc.report, text: "고친 보고서" } }));
    await flush();
    const reactErrors = console.error.mock.calls.filter((c) => !String(c[0]?.message || c[0]).includes("Not implemented"));
    expect(reactErrors).toEqual([]);
  });

  it("[관찰] lib/api.js: saveReport·confirmReport·getAnalysis 에 AbortSignal 을 넘길 자리가 없다(fetch init 에 signal 없음)", async () => {
    server = createServer(makeDoc());
    const ac = new AbortController();
    await api.saveReport(1, "x", { signal: ac.signal });
    await api.confirmReport(1, { signal: ac.signal });
    await api.getAnalysis(1, { signal: ac.signal });
    expect(server.calls.map((c) => c.signal)).toEqual([undefined, undefined, undefined]);
    expect(api.saveReport.length).toBe(2);
    expect(api.confirmReport.length).toBe(1);
    expect(api.getAnalysis.length).toBe(1);
  });
});

// ══════════════════════════════════════════════════════════════════════
// 리뷰 3. Promise.race 로 잠금만 푸는 방식의 위험 (API 단 모델 실험, 화면 코드 변경 없음)
//  - 요청은 이미 서버에 도착했고 처리 순서는 서버가 정한다고 가정한 모델
// ══════════════════════════════════════════════════════════════════════
describe("3-B. 요청 취소 없는 타임아웃(Promise.race) 모델", () => {
  const withTimeout = (p, ms) => Promise.race([p, new Promise((_, rej) => setTimeout(() => rej(new Error("timeout")), ms))]);

  it("[관찰] 저장 A 타임아웃 → 사용자가 B 로 고쳐 저장 성공 → 늦게 처리된 A 가 서버를 덮어씀(화면은 B 저장 완료로 믿음)", async () => {
    server = createServer(makeDoc());
    const gate = deferred();
    server.reply["PUT report"] = ({ body }) => (body.text === "A" ? gate.p.then(() => server.apply("PUT report", body)) : server.apply("PUT report", body));
    const a = withTimeout(api.saveReport(1, "A"), 30000).catch((e) => e.message);
    await vi.advanceTimersByTimeAsync(30000);
    expect(await a).toBe("timeout");
    const b = await api.saveReport(1, "B");
    expect(b.report.text).toBe("B");
    gate.resolve();
    await vi.advanceTimersByTimeAsync(0);
    expect(server.doc.report.text).toBe("A"); // 마지막으로 처리된 늦은 요청이 이김
  });

  it("[관찰] 확정 타임아웃 → 사용자가 확정 다시 누름 → POST 2회(중복), 한쪽은 409", async () => {
    server = createServer(makeDoc());
    const gate = deferred();
    let n = 0;
    server.reply["POST confirm"] = ({ body }) => (++n === 1 ? gate.p.then(() => server.apply("POST confirm", body)) : server.apply("POST confirm", body));
    const first = withTimeout(api.confirmReport(1), 30000).catch((e) => e.message);
    await vi.advanceTimersByTimeAsync(30000);
    expect(await first).toBe("timeout");
    const second = await api.confirmReport(1);
    expect(second.state).toBe("COMPLETE");
    gate.resolve();
    await vi.advanceTimersByTimeAsync(0);
    expect(server.sent("POST confirm")).toHaveLength(2);
  });

  it("[관찰] 확정 타임아웃 → 사용자가 글을 고쳐 저장 → 늦게 처리된 확정이 '고친 글'을 확정해 버림(사용자 의도와 다른 글 확정)", async () => {
    server = createServer(makeDoc());
    const gate = deferred();
    server.reply["POST confirm"] = ({ body }) => gate.p.then(() => server.apply("POST confirm", body));
    const c = withTimeout(api.confirmReport(1), 30000).catch((e) => e.message);
    await vi.advanceTimersByTimeAsync(30000);
    expect(await c).toBe("timeout");
    await api.saveReport(1, "확정 실패로 알고 더 고친 글"); // 서버 아직 REPORT → 저장 성공
    gate.resolve();
    await vi.advanceTimersByTimeAsync(0);
    expect(server.doc.state).toBe("COMPLETE");
    expect(server.doc.report.text).toBe("확정 실패로 알고 더 고친 글");
  });

  it("[관찰] AbortController 로 취소해도 이미 도착한 요청의 서버 처리는 되돌릴 수 없다(모델): 취소 후 서버엔 반영", async () => {
    server = createServer(makeDoc());
    const gate = deferred();
    const ac = new AbortController();
    // 가정: 공통 request 가 signal 을 fetch 에 넘기도록 바뀌었다고 치고 fetch 를 직접 호출
    server.reply["PUT report"] = ({ body, init }) => new Promise((res, rej) => {
      gate.p.then(() => server.apply("PUT report", body)); // 서버는 받은 요청을 계속 처리
      init.signal?.addEventListener("abort", () => rej(new DOMException("aborted", "AbortError")));
    });
    const p = fetch("http://localhost:8080/api/exams/1/report", { method: "PUT", body: JSON.stringify({ text: "A" }), signal: ac.signal }).catch((e) => e.name);
    ac.abort();
    expect(await p).toBe("AbortError");
    gate.resolve();
    await vi.advanceTimersByTimeAsync(0);
    expect(server.doc.report.text).toBe("A");
  });
});
