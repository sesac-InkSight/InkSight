// PR #36 통합 후 보고서 화면 영향 검증 (#32 ReportSection + PR #36 lib/api.js)
// - 실제 lib/api.js(request, failure, redirectToLogin, downloadDocx)를 그대로 쓰고 fetch 만 가로챈다.
// - 실제 page.js, ReportSection.js, SummarySection.js 를 렌더링한다. Toast 는 기록용으로만 바꾼다.
// - jsdom 은 실제 화면 이동을 하지 않고 "Not implemented: navigation" 오류를 console.error 로 알린다.
//   그 순간 beforeunload 를 쏴서 "실제 브라우저였다면 이동 경고가 떴는지"를 같이 기록한다.
import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import React from "react";
import { render, screen, fireEvent, act, cleanup } from "@testing-library/react";
import fs from "node:fs";
import path from "node:path";

const g = globalThis;
g.IS_REACT_ACT_ENVIRONMENT = true;
vi.mock("@/components/Toast", () => ({ useToast: () => g.__toast }));
vi.mock("next/navigation", () => ({ usePathname: () => "/exams/1/analysis", useParams: () => ({ id: "1" }), useRouter: () => ({ push() {}, replace() {} }) }));
vi.mock("@/components/ReplaceWordsModal", () => ({ default: () => null }));
vi.mock("@/app/exams/[id]/analysis/CodingSection", () => ({ default: () => null }));

const { api, API_BASE } = await import("@/lib/api");
const { default: AnalysisPage } = await import("@/app/exams/[id]/analysis/page.js");

const APP_COPY = path.resolve(__dirname, "../../app-copy");
const DOCX_URL = `${API_BASE}/api/exams/1/report.docx`;

// ── 가짜 백엔드(fetch) ────────────────────────────────────────────────
let server, toasts, navs, nativeAnchorClicks, objectUrls, revoked;

function makeDoc(state = "REPORT", text = "AI 초안 1") {
  return {
    id: 1, clientCode: "C-1", examDate: "2026-12-01", state, responses: [],
    summary: { confirmed: true, values: { 상단부: {} }, overrides: {}, notes: [] },
    report: { aiDraft: "AI 초안 1", text, basis: { R: "20" }, aiModel: "dummy-model", confirmed: state === "COMPLETE" },
  };
}
const json = (status, body, headers = {}) =>
  new Response(body === undefined ? "" : JSON.stringify(body), { status, headers: { "Content-Type": "application/json", ...headers } });
const deferred = () => { let resolve; const p = new Promise((r) => (resolve = r)); return { p, resolve }; };

function createServer(doc) {
  const s = {
    doc, calls: [], reply: {}, // reply["PUT report"] = (req) => Response | Promise<Response>
    sent: (key) => s.calls.filter((c) => c.key === key),
  };
  globalThis.fetch = vi.fn(async (url, init = {}) => {
    const method = init.method || "GET";
    const u = new URL(String(url));
    const p = u.pathname;
    let key;
    if (method === "GET" && p === "/api/analysis") key = "GET analysis";
    else if (method === "PUT" && p === "/api/exams/1/report") key = "PUT report";
    else if (method === "POST" && p === "/api/exams/1/report/confirm") key = "POST confirm";
    else if (method === "POST" && p === "/api/exams/1/report/reopen") key = "POST reopen";
    else if (method === "GET" && p === "/api/exams/1/report.docx") key = "GET docx";
    else key = `${method} ${p}`;
    const body = init.body ? JSON.parse(init.body) : undefined;
    s.calls.push({ key, url: String(url), credentials: init.credentials, body });
    if (s.reply[key]) return s.reply[key]({ body });
    // 기본 동작: ReportService 규칙의 최소 흉내
    if (key === "GET analysis") return json(200, s.doc);
    if (key === "PUT report") { s.doc = { ...s.doc, report: { ...s.doc.report, text: body.text } }; return json(200, s.doc); }
    if (key === "POST confirm") { s.doc = { ...s.doc, state: "COMPLETE", report: { ...s.doc.report, confirmed: true } }; return json(200, s.doc); }
    if (key === "POST reopen") { s.doc = { ...s.doc, state: "REPORT", report: { ...s.doc.report, confirmed: false } }; return json(200, s.doc); }
    if (key === "GET docx") return docxOk();
    return json(404, { message: "not found" });
  });
  return s;
}
const docxOk = (cd = "attachment; filename*=UTF-8''%EA%B2%B0%EA%B3%BC%EC%A7%80_C-1.docx") =>
  new Response(new Blob(["PK fake docx"]), {
    status: 200,
    headers: { "Content-Type": "application/vnd.openxmlformats-officedocument.wordprocessingml.document", ...(cd ? { "Content-Disposition": cd } : {}) },
  });
const r401 = () => json(401, { status: 401, message: "로그인이 필요합니다." });

// ── 화면 도우미 ───────────────────────────────────────────────────────
const tick = async () => { await act(() => vi.advanceTimersByTimeAsync(0)); };
const flush = async () => { for (let i = 0; i < 8; i++) await tick(); };
const ta = () => screen.getByRole("textbox");
const type = (v) => act(() => { fireEvent.change(ta(), { target: { value: v } }); });
const click = async (el) => { await act(() => { fireEvent.click(el); }); await flush(); };
const status = () => screen.queryByRole("status")?.textContent.trim() ?? null;
const saveBtn = () => screen.getByRole("button", { name: /^(보고서 저장|저장 중\.\.\.)$/ });
const confirmBtn = () => screen.getByRole("button", { name: /^(보고서 확정|확정 중\.\.\.|확정 상태 확인|확인 중\.\.\.)$/ });
const wordBtn = () => screen.getByRole("button", { name: /Word/ });
const reopenBtn = () => screen.getByRole("button", { name: "보고서 다시 고치기" });
const errToasts = () => toasts.filter((t) => t[1] === "error").map((t) => t[0]);
const okToasts = () => toasts.filter((t) => t[1] !== "error").map((t) => t[0]);
const fireBeforeUnload = () => {
  const ev = new Event("beforeunload", { cancelable: true });
  window.dispatchEvent(ev);
  return ev.defaultPrevented;
};

async function mount(doc) {
  server = createServer(doc);
  window.history.replaceState(null, "", "/exams/1/analysis");
  render(React.createElement(AnalysisPage));
  await flush();
}

beforeEach(() => {
  vi.useFakeTimers();
  toasts = []; navs = []; nativeAnchorClicks = []; objectUrls = []; revoked = [];
  g.__toast = (m, k) => toasts.push([m, k]);
  vi.spyOn(window, "confirm").mockReturnValue(true);
  vi.spyOn(window, "scrollTo").mockImplementation(() => {});
  Element.prototype.scrollIntoView = () => {};
  // 실제 화면 이동 감지: jsdom 은 location.assign 을 "navigation" 미구현 오류로 알린다.
  vi.spyOn(console, "error").mockImplementation((...a) => {
    const msg = String(a[0]?.message || a[0]);
    if (msg.includes("Not implemented: navigation")) {
      navs.push({ warned: fireBeforeUnload(), text: screen.queryByRole("textbox")?.value ?? null });
    }
  });
  // 다운로드용 임시 <a download> 클릭은 기록만 한다(jsdom 이동 방지)
  vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(function () {
    nativeAnchorClicks.push({ href: this.href, download: this.download, attached: document.body.contains(this) });
  });
  URL.createObjectURL = vi.fn((blob) => { objectUrls.push(blob); return "blob:fake/" + objectUrls.length; });
  URL.revokeObjectURL = vi.fn((u) => revoked.push(u));
});
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.restoreAllMocks();
});

// ══════════════════════════════════════════════════════════════════════
describe("1. 삭제된 api.docxUrl() 참조", () => {
  it("1-1 lib/api.js 에 docxUrl 이 없고 downloadDocx 함수가 있다", () => {
    expect(api.docxUrl).toBeUndefined();
    expect(typeof api.downloadDocx).toBe("function");
  });

  it("1-2 최신 frontend 복사본(app/components/lib) 어디에도 docxUrl 참조가 없다", () => {
    const hits = [];
    const walk = (dir) => {
      for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
        const p = path.join(dir, e.name);
        if (e.isDirectory()) walk(p);
        else if (/\.(m?js|jsx|ts|tsx)$/.test(e.name) && fs.readFileSync(p, "utf-8").includes("docxUrl")) hits.push(p);
      }
    };
    ["app", "components", "lib"].forEach((d) => walk(path.join(APP_COPY, d)));
    expect(hits).toEqual([]);
  });

  it("1-3 ReportSection.js 는 downloadDocx 를 run 으로 감싸 호출하고 report.docx 링크(<a href>)를 쓰지 않는다", () => {
    const src = fs.readFileSync(path.join(APP_COPY, "app/exams/[id]/analysis/ReportSection.js"), "utf-8");
    expect(src).toMatch(/run\(\(\)\s*=>\s*api\.downloadDocx\(doc\.id\)\)/);
    expect(src).not.toMatch(/report\.docx/);
    expect(src).not.toMatch(/<a[^>]*Word/);
  });
});

// ══════════════════════════════════════════════════════════════════════
describe("2. Word 다운로드", () => {
  it("2-1 확정 상태: 링크가 아닌 활성 버튼으로 보이고 편집 화면에서는 보이지 않는다", async () => {
    await mount(makeDoc("REPORT"));
    expect(screen.queryByRole("button", { name: /Word/ })).toBeNull();
    expect(screen.queryByRole("link", { name: /Word/ })).toBeNull();
    cleanup();
    await mount(makeDoc("COMPLETE"));
    expect(wordBtn().tagName).toBe("BUTTON");
    expect(wordBtn().disabled).toBe(false);
    expect(screen.queryByRole("link", { name: /Word/ })).toBeNull();
  });

  it("2-2 정상 다운로드: 인증 쿠키 포함 GET → blob 저장, 서버 파일명(UTF-8) 사용, 임시 주소 1초 뒤 해제, 확인창·오류 없음", async () => {
    await mount(makeDoc("COMPLETE"));
    await click(wordBtn());
    const dl = server.sent("GET docx");
    expect(dl).toHaveLength(1);
    expect(dl[0].url).toBe(DOCX_URL);
    expect(dl[0].credentials).toBe("include");
    expect(objectUrls).toHaveLength(1);
    expect(objectUrls[0]).toBeInstanceOf(Blob);
    expect(nativeAnchorClicks).toEqual([{ href: "blob:fake/1", download: "결과지_C-1.docx", attached: true }]);
    expect(document.querySelectorAll("a[download]")).toHaveLength(0); // 임시 링크는 바로 제거
    expect(revoked).toEqual([]);
    await act(() => vi.advanceTimersByTimeAsync(1000));
    expect(revoked).toEqual(["blob:fake/1"]);
    expect(window.confirm).not.toHaveBeenCalled();
    expect(navs).toEqual([]);
    expect(errToasts()).toEqual([]);
    expect(wordBtn().disabled).toBe(false); // 끝나면 다시 누를 수 있다
  });

  it("2-3 Content-Disposition 이 없으면 기본 파일명 결과지_{id}.docx", async () => {
    await mount(makeDoc("COMPLETE"));
    server.reply["GET docx"] = () => docxOk(null);
    await click(wordBtn());
    expect(nativeAnchorClicks.map((c) => c.download)).toEqual(["결과지_1.docx"]);
  });

  const failures = [
    ["409 JSON 사유", () => json(409, { status: 409, message: "작성 완료된 보고서만 내려받을 수 있습니다." }), "작성 완료된 보고서만 내려받을 수 있습니다."],
    ["500 JSON 사유", () => json(500, { status: 500, message: "Word 파일 생성 중 오류가 발생했습니다." }), "Word 파일 생성 중 오류가 발생했습니다."],
    ["404 JSON 사유", () => json(404, { status: 404, message: "검사를 찾을 수 없습니다." }), "검사를 찾을 수 없습니다."],
    ["500 본문 HTML(JSON 아님)", () => new Response("<html>err</html>", { status: 500, headers: { "Content-Type": "text/html" } }), "Word 파일을 만들지 못했습니다."],
    ["500 JSON 이지만 message 없음", () => json(500, { status: 500 }), "Word 파일을 만들지 못했습니다."],
    ["네트워크 끊김", () => Promise.reject(new TypeError("Failed to fetch")), "서버에 연결하지 못했습니다. 백엔드가 실행 중인지 확인해 주세요."],
  ];
  for (const [label, reply, message] of failures) {
    it(`2-4 다운로드 실패(${label}) → 서버 사유를 오류 알림으로 표시, 파일 저장 없음, 버튼 다시 활성`, async () => {
      await mount(makeDoc("COMPLETE"));
      server.reply["GET docx"] = reply;
      await click(wordBtn());
      expect(server.sent("GET docx")).toHaveLength(1);
      expect(errToasts()).toEqual([message]);
      expect(objectUrls).toEqual([]);
      expect(nativeAnchorClicks).toEqual([]);
      expect(navs).toEqual([]);
      expect(wordBtn().disabled).toBe(false);
      expect(reopenBtn().disabled).toBe(false);
      expect(screen.getByText("AI 초안 1")).toBeTruthy(); // 완료 화면 유지
    });
  }

  it("2-5 다운로드 401 → 사유 알림만 표시하고 로그인 화면으로 옮기지 않는다(downloadDocx 는 request() 를 거치지 않음)", async () => {
    await mount(makeDoc("COMPLETE"));
    server.reply["GET docx"] = r401;
    await click(wordBtn());
    expect(errToasts()).toEqual(["로그인이 필요합니다."]);
    expect(navs).toEqual([]);
    expect(objectUrls).toEqual([]);
  });

  it("2-6 다운로드 진행 중: Word·다시 고치기 버튼 비활성, 연타해도 요청 1번", async () => {
    await mount(makeDoc("COMPLETE"));
    const d = deferred();
    server.reply["GET docx"] = () => d.p;
    await click(wordBtn());
    expect(wordBtn().disabled).toBe(true);
    expect(reopenBtn().disabled).toBe(true);
    await click(wordBtn());
    await click(wordBtn());
    expect(server.sent("GET docx")).toHaveLength(1);
    await act(async () => d.resolve(docxOk())); await flush();
    expect(nativeAnchorClicks).toHaveLength(1);
    expect(wordBtn().disabled).toBe(false);
    expect(reopenBtn().disabled).toBe(false);
  });

  it("2-7 '보고서 다시 고치기' 진행 중에는 Word 버튼 비활성 → 눌러도 다운로드 요청 없음", async () => {
    await mount(makeDoc("COMPLETE"));
    const d = deferred();
    server.reply["POST reopen"] = () => d.p;
    await click(reopenBtn());
    expect(wordBtn().disabled).toBe(true);
    expect(reopenBtn().disabled).toBe(true);
    await click(wordBtn());
    expect(server.sent("GET docx")).toHaveLength(0);
    server.doc = { ...server.doc, state: "REPORT" };
    await act(async () => d.resolve(json(200, server.doc))); await flush();
    expect(screen.queryByRole("button", { name: /Word/ })).toBeNull(); // 편집 상태로 바뀌면 버튼 사라짐
    expect(ta().value).toBe("AI 초안 1");
  });

  it("2-8 '다시 고치기' 실패 후에는 Word 버튼이 다시 활성화되고 다운로드가 정상 동작한다", async () => {
    await mount(makeDoc("COMPLETE"));
    server.reply["POST reopen"] = () => json(409, { status: 409, message: "작성 완료된 보고서가 없습니다." });
    await click(reopenBtn());
    expect(errToasts()).toEqual(["작성 완료된 보고서가 없습니다."]);
    expect(wordBtn().disabled).toBe(false);
    await click(wordBtn());
    expect(server.sent("GET docx")).toHaveLength(1);
    expect(nativeAnchorClicks).toHaveLength(1);
  });

  it("2-9 수동 저장 → 확정 → 바로 다운로드: 확정된 내용 기준으로 1번 내려받는다(확정 흐름과 연결)", async () => {
    await mount(makeDoc("REPORT"));
    await type("임상심리사가 고친 보고서");
    await click(saveBtn());
    await click(confirmBtn());
    expect(server.doc.state).toBe("COMPLETE");
    expect(server.doc.report.text).toBe("임상심리사가 고친 보고서");
    await click(wordBtn());
    expect(server.sent("GET docx")).toHaveLength(1);
    expect(okToasts()).toContain("보고서를 확정했습니다. 이제 내려받을 수 있습니다.");
    expect(errToasts()).toEqual([]);
  });
});

// ══════════════════════════════════════════════════════════════════════
describe("3. 인증 만료(401)가 보고서에 미치는 영향 (실제 lib/api.js redirectToLogin)", () => {
  it("3-1 수동 저장 401: 분석 화면 유지(로그인 이동 없음), 이동 경고(beforeunload) 활성, 입력 내용 유지, 저장 실패 표시", async () => {
    await mount(makeDoc("REPORT"));
    await type("저장 안 된 소견");
    server.reply["PUT report"] = r401;
    await click(saveBtn());
    expect(server.sent("PUT report")).toHaveLength(1);
    // [PR #45 정책 변경] 이전: 로그인 이동 시도 1회(그 순간 경고 활성) → 이후: 이동 시도 없음, 분석 화면 유지
    expect(navs).toEqual([]);
    expect(window.location.pathname).toBe("/exams/1/analysis");
    expect(ta().value).toBe("저장 안 된 소견");
    expect(status()).toBe("저장 실패");
    // [PR #40 리뷰 1 기대값 변경] 이전: 사유 없는 기본 문구 → 이후: 기본 문구 + " 사유: " + 서버 message
    expect(errToasts()).toEqual(["보고서를 저장하지 못했습니다. 작성 내용은 유지됩니다. 다시 저장해 주세요. 사유: 로그인이 필요합니다."]);
    expect(fireBeforeUnload()).toBe(true);
    expect(saveBtn().disabled).toBe(false);
    expect(server.doc.report.text).toBe("AI 초안 1");
  });

  it("3-2 401 후 화면 유지 → 다른 탭에서 다시 로그인 → 같은 화면에서 다시 저장하면 정상 저장되고 경고 해제", async () => {
    await mount(makeDoc("REPORT"));
    await type("저장 안 된 소견");
    server.reply["PUT report"] = r401;
    await click(saveBtn());
    delete server.reply["PUT report"];
    await click(saveBtn());
    expect(server.sent("PUT report").map((c) => c.body.text)).toEqual(["저장 안 된 소견", "저장 안 된 소견"]);
    expect(server.doc.report.text).toBe("저장 안 된 소견");
    expect(status()).toBe("✓ 저장 완료");
    expect(fireBeforeUnload()).toBe(false);
    // [PR #45 정책 변경] 이전: 첫 401 때 이동 시도 1회 → 이후: 이동 시도 없음
    expect(navs).toEqual([]);
  });

  it("3-3 미저장 상태에서 확정 → 저장 PUT 401 → 확정 POST 를 보내지 않는다, 화면 유지, 입력 유지, 이동 경고 활성", async () => {
    await mount(makeDoc("REPORT"));
    await type("확정하려던 소견");
    server.reply["PUT report"] = r401;
    await click(confirmBtn());
    expect(server.sent("PUT report")).toHaveLength(1);
    expect(server.sent("POST confirm")).toHaveLength(0);
    expect(server.doc.state).toBe("REPORT");
    // [PR #45 정책 변경] 이전: 이동 시도 1회(경고 활성) → 이후: 이동 시도 없음
    expect(navs).toEqual([]);
    expect(window.location.pathname).toBe("/exams/1/analysis");
    expect(ta().value).toBe("확정하려던 소견");
    // [PR #40 리뷰 1 기대값 변경] 이전: 사유 없음 → 이후: 서버 사유 추가
    expect(errToasts()).toEqual(["보고서를 저장하지 못해 확정하지 않았습니다. 다시 시도해 주세요. 사유: 로그인이 필요합니다."]);
    expect(fireBeforeUnload()).toBe(true);
  });

  it("3-4 저장 완료 후 확정 POST 401 → 상태 조회도 401: 확정 안 됨, 서버엔 저장본 보존, 화면 유지(이동 시도 없음)", async () => {
    await mount(makeDoc("REPORT"));
    await type("이미 저장한 소견");
    await click(saveBtn());
    expect(server.doc.report.text).toBe("이미 저장한 소견");
    server.reply["POST confirm"] = r401;
    server.reply["GET analysis"] = r401;
    await click(confirmBtn());
    expect(server.sent("POST confirm")).toHaveLength(1);
    expect(server.doc.state).toBe("REPORT");
    expect(server.doc.report.text).toBe("이미 저장한 소견");
    // [PR #45 정책 변경] 이전: 확정 POST 401, 상태 조회 GET 401 → 이동 시도 2번(경고 없음) → 이후: 이동 시도 없음
    expect(navs).toEqual([]);
    expect(window.location.pathname).toBe("/exams/1/analysis");
    expect(ta().value).toBe("이미 저장한 소견");
    expect(server.sent("GET analysis").length).toBeGreaterThanOrEqual(2); // 최초 로딩 + 확정 상태 조회
    expect(status()).toBe("확정 결과 확인 필요");
    // [PR #40 리뷰 1 기대값 변경] 이전: 사유 없음 → 이후: 확정 POST의 서버 사유 추가
    expect(errToasts()).toEqual(["보고서 확정 결과를 확인하지 못했습니다. 확정 상태를 다시 확인하거나 화면을 새로고침해 주세요. 사유: 로그인이 필요합니다."]);
  });

  it("3-5 401 뒤 사용자가 화면을 새로 열면 미저장 내용은 복구되지 않는다: 자동 이동 없음, 브라우저 저장소에 사본을 남기지 않음", async () => {
    localStorage.clear(); sessionStorage.clear();
    await mount(makeDoc("REPORT"));
    await type("나가면 사라지는 소견");
    server.reply["PUT report"] = r401;
    await click(saveBtn());
    // [PR #45 정책 변경] 이전: 이동 시도 순간 경고 활성 → 이후: 이동 시도 없음, 경고는 사용자가 떠날 때를 위해 활성
    expect(navs).toEqual([]);
    expect(fireBeforeUnload()).toBe(true);
    expect(localStorage.length + sessionStorage.length).toBe(0);
    // 로그인 후 같은 검사를 다시 연 상황(새 페이지 로드)
    cleanup();
    delete server.reply["PUT report"];
    render(React.createElement(AnalysisPage));
    await flush();
    expect(ta().value).toBe("AI 초안 1");
    expect(screen.queryByDisplayValue("나가면 사라지는 소견")).toBeNull();
  });

  it("3-6 확정 상태(편집 아님)에서 '다시 고치기' 401 → 화면 유지(이동 시도 없음), 경고 없음, 보고서 상태 변화 없음", async () => {
    await mount(makeDoc("COMPLETE"));
    server.reply["POST reopen"] = r401;
    await click(reopenBtn());
    // [PR #45 정책 변경] 이전: 경고 없이 이동 시도 1회 → 이후: 이동 시도 없음
    expect(navs).toEqual([]);
    expect(fireBeforeUnload()).toBe(false);
    expect(window.location.pathname).toBe("/exams/1/analysis");
    expect(server.doc.state).toBe("COMPLETE");
    expect(errToasts()).toEqual(["로그인이 필요합니다."]);
  });

  it("3-7 확정 결과 불확실(3-4) 상태에서 재로그인 후 '확정 상태 확인' → 실제 상태 조회 후 다시 확정 가능", async () => {
    await mount(makeDoc("REPORT"));
    await type("이미 저장한 소견");
    await click(saveBtn());
    server.reply["POST confirm"] = r401;
    server.reply["GET analysis"] = r401;
    await click(confirmBtn());
    delete server.reply["POST confirm"];
    delete server.reply["GET analysis"];
    await click(confirmBtn()); // "확정 상태 확인" → 조회 결과 REPORT → 다시 확정하라는 안내
    expect(server.sent("POST confirm")).toHaveLength(1); // 중복 확정 POST 없음
    expect(errToasts().at(-1)).toBe("보고서가 아직 확정되지 않았습니다. 다시 확정해 주세요.");
    await click(confirmBtn());
    expect(server.sent("POST confirm")).toHaveLength(2);
    expect(server.doc.state).toBe("COMPLETE");
    expect(wordBtn().disabled).toBe(false);
  });
});
