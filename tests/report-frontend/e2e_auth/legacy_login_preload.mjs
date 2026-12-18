// 기존 브라우저 E2E(비로그인 시절 작성)를 "수정 없이" PR #39 로그인 정책에서 돌리기 위한 preload.
// node --import ./legacy_login_preload.mjs <script>
// - 테스트 계정으로 로그인한 세션 1개를 만든다.
// - Node fetch: API 주소 요청에 그 세션 쿠키를 붙인다.
// - Playwright: chromium.launch → browser.newContext 결과에 같은 세션 쿠키를 넣는다(로그인한 브라우저).
// - 서버 세션 timeout(격리 서버 1분) 때문에 20초마다 /api/account/me 로 세션을 유지한다.
import path from "node:path";
import { pathToFileURL } from "node:url";
import { Client, signupOrLogin, API } from "./lib.mjs";

const c = new Client("legacy");
await signupOrLogin(c, process.env.LEGACY_EMAIL ?? "pr40-legacy@example.test", "Synth1234pw");
const sid = c.cookies.JSESSIONID;
if (!sid) throw new Error("legacy preload: 세션 쿠키 없음");

const nativeFetch = globalThis.fetch;
globalThis.fetch = (url, init = {}) => {
  if (String(url).startsWith(API)) {
    const h = new Headers(init.headers || {});
    const prev = h.get("Cookie");
    h.set("Cookie", (prev ? prev + "; " : "") + `JSESSIONID=${sid}`);
    init = { ...init, headers: h };
  }
  return nativeFetch(url, init);
};
const keep = setInterval(() => nativeFetch(API + "/api/account/me", { headers: { Cookie: `JSESSIONID=${sid}` } }).catch(() => {}), 20_000);
keep.unref();

const PW_DIR = process.env.PLAYWRIGHT_DIR ?? "C:/Users/green/Desktop/Claude_작업/pr40_fix1_verify/repo/tests/report-frontend/browser-e2e/node_modules/playwright";
const pw = await import(pathToFileURL(path.join(PW_DIR, "index.mjs")).href);
const launch = pw.chromium.launch.bind(pw.chromium);
pw.chromium.launch = async (...a) => {
  const browser = await launch(...a);
  const newContext = browser.newContext.bind(browser);
  browser.newContext = async (...o) => {
    const ctx = await newContext(...o);
    await ctx.addCookies([{ name: "JSESSIONID", value: sid, domain: "localhost", path: "/", httpOnly: true, sameSite: "Lax" }]);
    return ctx;
  };
  return browser;
};
console.error(`[legacy preload] 로그인 세션 주입(JSESSIONID …${sid.slice(-6)})`);
