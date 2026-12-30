import { afterEach, beforeEach, expect, it, vi } from "vitest";

// 토큰은 모듈에 저장되므로 시험마다 새로 읽는다
let api;
beforeEach(async () => {
  vi.resetModules();
  ({ api } = await import("./api"));
});
afterEach(() => vi.unstubAllGlobals());

const json = (body, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
const token = (value) => json({ headerName: "X-XSRF-TOKEN", token: value });

// 정해 둔 응답을 차례로 돌려주고, 부른 주소를 남긴다
function server(...responses) {
  const fetch = vi.fn(async () => responses.shift());
  vi.stubGlobal("fetch", fetch);
  return {
    paths: () => fetch.mock.calls.map(([url]) => new URL(url).pathname),
    header: () => fetch.mock.calls.at(-1)[1].headers["X-XSRF-TOKEN"],
  };
}

// 화면과 서버의 도메인이 다르면 document.cookie로는 서버 쿠키를 읽을 수 없다
it("CSRF 헤더에는 쿠키가 아니라 응답 본문의 토큰을 담고, 로그인하면 새 토큰을 받아 계속 쓴다", async () => {
  const s = server(token("before-login"), json({}), token("after-login"), json({}), json({}));

  await api.accountLogin({});
  expect(s.header()).toBe("before-login");

  await api.updateWork("병원"); // 로그인하면 서버가 토큰을 바꾸므로 새로 받는다
  expect(s.header()).toBe("after-login");

  await api.accountLogout(); // 새로 받은 토큰은 다시 받지 않고 쓴다
  expect(s.header()).toBe("after-login");

  expect(s.paths()).toEqual([
    "/api/account/csrf",
    "/api/account/login",
    "/api/account/csrf",
    "/api/account/work",
    "/api/account/logout",
  ]);
});

it("조회할 때는 토큰을 받지 않는다", async () => {
  const s = server(json({}));

  await api.accountMe();

  expect(s.paths()).toEqual(["/api/account/me"]);
});

it("403이면 토큰을 새로 받아 한 번만 다시 보낸다", async () => {
  const s = server(token("old"), json({}, 403), token("new"), json({}));

  await api.resetPassword("a@b.com");

  expect(s.header()).toBe("new");
  expect(s.paths()).toHaveLength(4);
});

it("토큰 받기에 실패하면 서버의 사유를 알리고 저장하지 않는다", async () => {
  const s = server(json({ message: "점검 중" }, 503), token("later"), json({}));

  await expect(api.resetPassword("a@b.com")).rejects.toMatchObject({ status: 503, message: "점검 중" });
  await api.resetPassword("a@b.com");

  expect(s.header()).toBe("later");
});

it("다시 보내도 403이면 더 보내지 않고 오류를 알린다", async () => {
  const s = server(token("old"), json({}, 403), token("new"), json({ message: "거부" }, 403));

  await expect(api.resetPassword("a@b.com")).rejects.toMatchObject({ status: 403, message: "거부" });
  expect(s.paths()).toHaveLength(4);
});

// 지금 pathname 화면에서 path 요청이 401을 받았을 때 옮겨 간 주소들
async function movedTo(pathname, call) {
  const assign = vi.fn();
  vi.stubGlobal("window", { location: { pathname, assign } });
  server(json({}, 401), json({}, 401));
  await expect(call()).rejects.toMatchObject({ status: 401 });
  return assign.mock.calls.map(([url]) => url);
}

it("로그인이 풀리면 요청에 맞는 로그인 화면으로 보낸다", async () => {
  expect(await movedTo("/account", () => api.accountMe().then(() => api.listExams()))).toEqual([]); // me의 401은 정상 답
  expect(await movedTo("/", () => api.listExams())).toEqual(["/login"]);
  expect(await movedTo("/admin/inquiries", () => api.inquiryCounts())).toEqual(["/admin/login"]);
});

it("입력 중인 검사 기록·분석 화면과 로그인 화면에서는 옮기지 않는다", async () => {
  for (const page of ["/exams/3/record", "/exams/3/analysis", "/admin/notices", "/login", "/admin/login", "/reset-password"]) {
    expect(await movedTo(page, () => api.listExams()), page).toEqual([]);
  }
});

it("파일 내려받기도 로그인이 풀리면 로그인 화면으로 보낸다", async () => {
  expect(await movedTo("/", () => api.downloadDocx(1))).toEqual(["/login"]);
  expect(await movedTo("/admin/ai", () => api.downloadAiFeedback())).toEqual(["/admin/login"]);
  expect(await movedTo("/exams/3/record", () => api.downloadDocx(3))).toEqual([]);
});
