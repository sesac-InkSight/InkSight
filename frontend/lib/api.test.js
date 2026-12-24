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
it("CSRF 헤더에는 쿠키가 아니라 응답 본문의 토큰을 담고, 한 번 받은 토큰은 로그인 뒤에도 쓴다", async () => {
  const s = server(token("from-body"), json({}), json({}));

  await api.accountLogin({});
  await api.accountLogout();

  expect(s.paths()).toEqual(["/api/account/csrf", "/api/account/login", "/api/account/logout"]);
  expect(s.header()).toBe("from-body");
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
