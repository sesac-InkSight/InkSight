// PR #45: lib/api.js AUTH_PAGES 에 분석 화면(/exams/{id}/analysis)이 추가됨.
// 401 을 받았을 때 화면별로 로그인 이동(location.assign)을 하는지 실제 lib/api.js(app-copy)로 확인한다.
// 실제 백엔드 대신 fetch 를 가로챈다. jsdom 은 location.assign 을 "Not implemented: navigation" 오류로 알리므로 그 알림으로 이동 시도를 센다.
// 테스트가 바꾸는 전역(fetch, window.location)은 각 테스트가 끝나면 원래 값으로 되돌리고, 되돌려졌는지 확인한다.
import { describe, it, expect, vi, beforeEach, afterEach, afterAll } from "vitest";

const { api, resetCsrf, ApiError } = await import("@/lib/api");

const r401 = () =>
  new Response(JSON.stringify({ status: 401, message: "로그인이 필요합니다." }), {
    status: 401,
    headers: { "Content-Type": "application/json" },
  });

// 원래 전역 값. jsdom 의 window.location 은 설정 불가(unforgeable) 속성일 수 있으므로 속성 설명자째 보관한다
const ORIGINAL_FETCH = globalThis.fetch;
const ORIGINAL_LOCATION = window.location;
const ORIGINAL_LOCATION_DESC = Object.getOwnPropertyDescriptor(window, "location");

function restoreLocation() {
  if (window.location === ORIGINAL_LOCATION) return;
  if (ORIGINAL_LOCATION_DESC) Object.defineProperty(window, "location", ORIGINAL_LOCATION_DESC);
  else window.location = ORIGINAL_LOCATION;
}

let navs;
beforeEach(() => {
  resetCsrf();
  navs = 0;
  vi.spyOn(console, "error").mockImplementation((...a) => {
    if (String(a[0]?.message || a[0]).includes("Not implemented: navigation")) navs++;
  });
  globalThis.fetch = vi.fn(async (url) => {
    if (String(url).endsWith("/api/auth/csrf")) {
      return new Response(JSON.stringify({ headerName: "X-CSRF-TOKEN", token: "t" }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    }
    return r401();
  });
});
afterEach(() => {
  vi.restoreAllMocks();
  globalThis.fetch = ORIGINAL_FETCH;
  restoreLocation();
  window.history.replaceState(null, "", "/");
  // 복원 확인: 원래 fetch·location 객체이고, location 이 다시 history 와 연동된다
  expect(globalThis.fetch).toBe(ORIGINAL_FETCH);
  expect(window.location).toBe(ORIGINAL_LOCATION);
  expect(window.location.pathname).toBe("/");
});
afterAll(() => {
  globalThis.fetch = ORIGINAL_FETCH;
  restoreLocation();
});

// 401 이 실제로 ApiError(401, 서버 사유)로 던져졌는지 확인한다
function expect401(err) {
  expect(err).toBeInstanceOf(ApiError);
  expect(err.status).toBe(401);
  expect(err.message).toBe("로그인이 필요합니다.");
}

async function call401(pathname, fn) {
  window.history.replaceState(null, "", pathname);
  const err = await fn().catch((e) => e);
  expect401(err);
  return navs;
}

const examCall = () => api.getAnalysis(1); // /api/analysis
const reportSave = () => api.saveReport(1, "x"); // PUT /api/exams/1/report
const reportConfirm = () => api.confirmReport(1);
const reportReopen = () => api.reopenReport(1);
const adminCall = () => api.inquiryCounts(); // /api/admin/...

describe("PR #45 분석 화면은 401 이어도 로그인 화면으로 옮기지 않는다", () => {
  it.each([
    ["/exams/1/analysis", reportSave],
    ["/exams/1/analysis", reportConfirm],
    ["/exams/1/analysis", reportReopen],
    ["/exams/1/analysis", examCall],
    ["/exams/42/analysis/", reportSave],
    ["/exams/1/record", examCall], // 기존 예외 유지
    ["/login", examCall],
    ["/admin/login", adminCall],
    ["/signup", examCall],
    ["/forgot-password", examCall],
    ["/reset-password", examCall],
  ])("%s 에서 401 → 이동 시도 0회 (%#)", async (p, fn) => {
    expect(await call401(p, fn)).toBe(0);
  });

  it("분석 화면 주소에 #report 같은 해시·쿼리가 붙어도 예외(pathname 기준)", async () => {
    window.history.replaceState(null, "", "/exams/1/analysis?x=1#report");
    expect(window.location.search).toBe("?x=1");
    expect(window.location.hash).toBe("#report");
    const err = await reportSave().catch((e) => e);
    expect401(err);
    expect(globalThis.fetch).toHaveBeenCalledWith(expect.stringContaining("/api/exams/1/report"), expect.anything());
    expect(navs).toBe(0);
  });
});

describe("다른 화면의 기존 로그인 이동 정책은 그대로다", () => {
  it.each([
    ["/", examCall],
    ["/notices", examCall],
    ["/exams/1/ocr", examCall],
    ["/account/password", examCall],
    ["/exams/1/analysisx", examCall], // 접두어만 같은 주소는 예외 아님
    ["/exams/abc/analysis", examCall], // 숫자 id 만 예외
    ["/exams/1/analysis-old", reportSave],
    ["/x/exams/1/analysis", examCall], // 시작 위치 고정
    ["/admin", adminCall],
    ["/admin/users", adminCall],
  ])("%s 에서 401 → 이동 시도 1회 (%#)", async (p, fn) => {
    expect(await call401(p, fn)).toBe(1);
  });

  it("관리자 API 401 은 /admin/login, 그 밖의 API 401 은 /login 으로 보낸다(이동 대상)", async () => {
    // jsdom 은 이동 대상을 알리지 않으므로 location 을 잠시 바꿔 assign 대상 주소를 기록한다
    const targets = [];
    const errs = [];
    const fake = { pathname: "/admin/users", assign: (u) => targets.push(u) };
    try {
      Object.defineProperty(window, "location", { configurable: true, writable: true, value: fake });
      expect(window.location).toBe(fake);
      errs.push(await adminCall().catch((e) => e));
      window.location.pathname = "/";
      errs.push(await examCall().catch((e) => e));
      window.location.pathname = "/exams/1/analysis";
      errs.push(await reportSave().catch((e) => e));
      errs.push(await adminCall().catch((e) => e));
    } finally {
      restoreLocation();
    }
    expect(window.location).toBe(ORIGINAL_LOCATION);
    expect(errs).toHaveLength(4);
    errs.forEach(expect401);
    expect(targets).toEqual(["/admin/login", "/login"]);
  });

  it("로그인 상태 조회·로그인 요청(AUTH_FLOW) 401 은 어느 화면에서든 이동하지 않는다", async () => {
    window.history.replaceState(null, "", "/");
    const e1 = await api.me().catch((e) => e);
    expect401(e1);
    window.history.replaceState(null, "", "/notices");
    const e2 = await api.accountMe().catch((e) => e);
    expect401(e2);
    // 실제로 AUTH_FLOW 주소(/api/auth/me, /api/account/me)로 요청이 나갔는지 확인
    const urls = globalThis.fetch.mock.calls.map(([u]) => String(u));
    expect(urls.some((u) => /\/api\/auth\/me$/.test(u))).toBe(true);
    expect(urls.some((u) => /\/api\/account\/me$/.test(u))).toBe(true);
    expect(navs).toBe(0);
  });

  it("Word 다운로드(downloadDocx) 401 은 원래부터 이동하지 않고 오류만 던진다(분석 화면·다른 화면 모두)", async () => {
    window.history.replaceState(null, "", "/exams/1/analysis");
    const e1 = await api.downloadDocx(1).catch((e) => e);
    window.history.replaceState(null, "", "/");
    const e2 = await api.downloadDocx(1).catch((e) => e);
    expect([e1.status, e2.status]).toEqual([401, 401]);
    expect(e1.message).toBe("로그인이 필요합니다.");
    expect(navs).toBe(0);
  });
});
