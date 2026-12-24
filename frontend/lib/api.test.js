import { afterEach, expect, it, vi } from "vitest";
import { api } from "./api";

afterEach(() => vi.unstubAllGlobals());

// 화면과 서버의 도메인이 다르면 document.cookie로는 서버 쿠키를 읽을 수 없다
it("CSRF 헤더에는 쿠키가 아니라 응답 본문의 토큰을 담는다", async () => {
  const json = (body) => new Response(JSON.stringify(body), { headers: { "Content-Type": "application/json" } });
  const fetch = vi.fn(async (url) =>
    url.endsWith("/api/account/csrf") ? json({ headerName: "X-XSRF-TOKEN", token: "from-body" }) : json({}),
  );
  vi.stubGlobal("fetch", fetch);

  await api.resetPassword("a@b.com");

  expect(fetch.mock.calls.at(-1)[1].headers["X-XSRF-TOKEN"]).toBe("from-body");
});
