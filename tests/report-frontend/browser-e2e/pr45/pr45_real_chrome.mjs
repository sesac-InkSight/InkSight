// [실제 Chrome + 실제 Spring(격리 H2, AI dummy, 세션 1분) + next start] PR #45 분석 화면 401 정책 검증
// 표기: [REAL] 실서버 응답만 / [ROUTE] 특정 요청만 Playwright 로 가로챈 부분 모의
//
// 실행 (위치: tests/report-frontend/browser-e2e/pr45/)
//   필수 환경변수
//     E2E_DATA_DIR  격리 Spring 의 검사 저장 폴더(INKSIGHT_STORAGEPATH 와 같은 곳). 프로젝트 backend/data·저장소 안은 거부
//     E2E_API_URL   격리 Spring 주소. http + localhost / 127.0.0.1 / [::1] 만 허용 (예: http://localhost:18480)
//     E2E_FE_URL    next start 주소. 같은 로컬 제한 (예: http://localhost:13480)
//     E2E_OUT_DIR   결과 JSON·다운로드 파일을 둘 폴더(절대경로). 저장소·테스트 패키지·E2E_DATA_DIR 밖이어야 함, 없으면 만든다
//   선택 환경변수
//     PLAYWRIGHT_DIR  playwright 패키지 폴더. 없으면 ../node_modules/playwright (e2e_auth/lib.mjs 기본값)
//   예) E2E_DATA_DIR=/c/tmp/inksight-e2e/data E2E_API_URL=http://localhost:18480 E2E_FE_URL=http://localhost:13480 \
//       E2E_OUT_DIR=/c/tmp/inksight-e2e/out node pr45_real_chrome.mjs
//   e2e_auth/lib.mjs 는 이 파일 기준 상대경로(../../e2e_auth/lib.mjs)로 불러온다.
//
// 종료 코드: 0 = 27개 전부 PASS / 1 = FAIL·누락·예외·외부 요청 차단·데이터 폴더 불일치 / 2 = 실행 전 안전 점검에서 거부(서버·브라우저 접근 없음)
// AI 는 서버 쪽 dummy 설정에 맡긴다. 이 스크립트는 AI·외부 서비스를 직접 부르지 않고, 브라우저의 로컬 외 요청은 막고 실패로 처리한다.
import fs from "node:fs";
import path from "node:path";
import { pathToFileURL, fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const PKG_ROOT = path.resolve(HERE, "../.."); // tests/report-frontend
const LIB_URL = new URL("../../e2e_auth/lib.mjs", import.meta.url);

export const EXPECTED_IDS = [
  "A1", "A2", "A3", "A4", "A5", "A7", "A8",
  "B1", "B2", "B3", "B4", "B5", "B6", "B7", "B8",
  "C1", "C2", "C3",
  "D1", "D2", "D3", "D4",
  "E1", "E2",
  "F1", "F2", "F3",
];

export class SafetyError extends Error {}

const LOOPBACK_HOSTS = new Set(["localhost", "127.0.0.1", "[::1]"]);
export const isLoopbackHost = (host) => LOOPBACK_HOSTS.has(String(host).toLowerCase());

// 로컬 http 주소만 받는다(경로·쿼리·계정 정보 없는 원점 주소). 반환: origin
export function localOrigin(name, value) {
  const v = value?.trim();
  if (!v) throw new SafetyError(`${name} 을(를) 지정해 주세요 (예: http://localhost:<포트>).`);
  let u;
  try { u = new URL(v); } catch { throw new SafetyError(`${name} 이(가) 올바른 주소가 아닙니다: ${v}`); }
  if (u.protocol !== "http:") throw new SafetyError(`${name} 은(는) http 로컬 주소만 허용합니다: ${v}`);
  if (!isLoopbackHost(u.hostname)) throw new SafetyError(`${name} 은(는) localhost / 127.0.0.1 / [::1] 만 허용합니다: ${v}`);
  if (u.username || u.password || (u.pathname !== "/" && u.pathname !== "") || u.search || u.hash) {
    throw new SafetyError(`${name} 에는 경로·쿼리·계정 정보 없이 원점 주소만 적어 주세요: ${v}`);
  }
  return u.origin;
}

const norm = (p) => (process.platform === "win32" ? p.toLowerCase() : p);
// child 가 parent 와 같거나 그 안에 있으면 true
export function isInside(parent, child) {
  const r = path.relative(norm(parent), norm(child));
  return r === "" || (r !== ".." && !r.startsWith(".." + path.sep) && !path.isAbsolute(r));
}
const real = (p) => (fs.existsSync(p) ? fs.realpathSync.native(p) : path.resolve(p));

// 이 파일에서 위로 올라가며 .git(폴더 또는 파일)이 있는 첫 폴더 = 저장소 루트. 없으면 null
export function findRepoRoot(start) {
  let d = path.resolve(start);
  for (;;) {
    if (fs.existsSync(path.join(d, ".git"))) return d;
    const up = path.dirname(d);
    if (up === d) return null;
    d = up;
  }
}

// 결과 폴더: 명시적 절대경로만, 금지 구역(저장소·테스트 패키지·데이터 폴더) 밖. 반환: 실제 경로
export function resolveOutDir(value, forbidden) {
  const v = value?.trim();
  if (!v) throw new SafetyError("E2E_OUT_DIR 에 저장소 밖 결과 폴더(절대경로)를 지정해 주세요.");
  if (!path.isAbsolute(v)) throw new SafetyError(`E2E_OUT_DIR 은 절대경로여야 합니다: ${v}`);
  const want = path.resolve(v);
  // 만들기 전에 먼저 검사해서 금지 구역 안에 폴더를 만들지 않는다
  for (const { label, dir } of forbidden) {
    if (dir && isInside(real(dir), want)) throw new SafetyError(`E2E_OUT_DIR 이 ${label} 안에 있습니다: ${want}`);
  }
  fs.mkdirSync(want, { recursive: true });
  const out = fs.realpathSync.native(want);
  for (const { label, dir } of forbidden) {
    if (dir && isInside(real(dir), out)) throw new SafetyError(`E2E_OUT_DIR(실제 경로)이 ${label} 안에 있습니다: ${out}`);
  }
  return out;
}

// 최종 판정: recorder.save() 반환값과 실제 기록·결과 파일을 함께 검사한다
export function verdict({ saveReturn, results, expectedIds, fatal = null, blocked = [], resultFile }) {
  const problems = [];
  if (fatal) problems.push(`실행 중 예외: ${fatal.message ?? fatal}`);
  if (blocked.length) problems.push(`로컬 외 요청 ${blocked.length}건 차단: ${blocked.slice(0, 5).join(", ")}`);
  if (typeof saveReturn !== "boolean") problems.push(`save() 반환값이 boolean 이 아님: ${JSON.stringify(saveReturn)}`);
  const checks = (results ?? []).filter((r) => !r.info);
  const ids = checks.map((r) => r.id);
  const missing = expectedIds.filter((id) => !ids.includes(id));
  const dup = [...new Set(ids.filter((id, i) => ids.indexOf(id) !== i))];
  const extra = [...new Set(ids.filter((id) => !expectedIds.includes(id)))];
  const failed = checks.filter((r) => r.pass !== true).map((r) => r.id);
  if (missing.length) problems.push(`누락된 검증: ${missing.join(", ")}`);
  if (dup.length) problems.push(`중복 기록된 검증: ${dup.join(", ")}`);
  if (extra.length) problems.push(`예상 밖 검증: ${extra.join(", ")}`);
  if (failed.length) problems.push(`FAIL: ${failed.join(", ")}`);
  if (checks.length !== expectedIds.length) problems.push(`검증 수 ${checks.length} ≠ ${expectedIds.length}`);
  if (saveReturn === true && failed.length) problems.push("save() 가 true 인데 FAIL 기록이 있음");
  if (saveReturn === false && !failed.length) problems.push("save() 가 false 를 반환함");
  try {
    const saved = JSON.parse(fs.readFileSync(resultFile, "utf8"));
    if (!Array.isArray(saved) || saved.length !== (results ?? []).length) problems.push("결과 파일 내용이 기록과 다름");
  } catch (e) {
    problems.push(`결과 파일을 읽지 못함: ${e.message}`);
  }
  return { ok: problems.length === 0, problems };
}

const countFiles = (d) => {
  if (!fs.existsSync(d)) return 0;
  let n = 0;
  for (const f of fs.readdirSync(d, { withFileTypes: true })) n += f.isDirectory() ? countFiles(path.join(d, f.name)) : 1;
  return n;
};

async function main() {
  // ── 1. 실행 전 안전 점검(여기서 거부되면 서버·브라우저에 접근하지 않는다) ──
  const APP = localOrigin("E2E_FE_URL", process.env.E2E_FE_URL);
  const apiOrigin = localOrigin("E2E_API_URL", process.env.E2E_API_URL);
  if (!process.env.E2E_DATA_DIR?.trim()) throw new SafetyError("E2E_DATA_DIR 에 격리 테스트 데이터 경로를 지정해 주세요.");
  if (!fs.existsSync(process.env.E2E_DATA_DIR.trim())) throw new SafetyError(`E2E_DATA_DIR 폴더가 없습니다: ${process.env.E2E_DATA_DIR.trim()}`);
  let lib;
  try {
    lib = await import(LIB_URL.href); // lib 가 E2E_DATA_DIR 를 검사하고 프로젝트 backend/data 를 거부한다
  } catch (e) {
    throw new SafetyError(`e2e_auth/lib.mjs 안전 점검 실패: ${e.message}`);
  }
  const { Client, signupOrLogin, login: apiLogin, seedReport, dataHashes, sameHashes, recorder, API, PW_DIR, DATA_DIR } = lib;
  if (localOrigin("lib API", API) !== apiOrigin) throw new SafetyError(`lib.mjs API(${API}) 와 E2E_API_URL(${apiOrigin}) 이 다릅니다.`);
  const repoRoot = findRepoRoot(HERE);
  if (repoRoot && isInside(real(repoRoot), DATA_DIR)) throw new SafetyError(`E2E_DATA_DIR 이 저장소 안에 있습니다: ${DATA_DIR}`);
  const OUT = resolveOutDir(process.env.E2E_OUT_DIR, [
    { label: "저장소", dir: repoRoot },
    { label: "테스트 패키지", dir: PKG_ROOT },
    { label: "E2E_DATA_DIR", dir: DATA_DIR },
  ]);
  const RESULT_FILE = path.join(OUT, "pr45_real_chrome_result.json");
  const DL = path.join(OUT, "dl"); fs.mkdirSync(DL, { recursive: true });
  console.log(`[설정] FE=${APP} API=${apiOrigin} DATA=${DATA_DIR} OUT=${OUT}`);

  const { chromium } = await import(pathToFileURL(path.join(PW_DIR, "index.mjs")).href);
  const { check, info, save, results } = recorder(RESULT_FILE);
  const blocked = [];
  let browser = null;
  let fatal = null;

  try {
    // ── 2. 시나리오 ──
    const EMAIL = "pr45-browser@example.test", PW = "Synth1234pw";
    const SAVE_BASE = "보고서를 저장하지 못했습니다. 작성 내용은 유지됩니다. 다시 저장해 주세요.";
    const LOGIN_REASON = "사유: 로그인이 필요합니다.";

    const checker = new Client("checker");
    await signupOrLogin(checker, EMAIL, PW);
    const serverDoc = async (id) => {
      const r = await checker.raw("GET", `/api/analysis?examId=${id}`);
      if (r.status === 401) { await apiLogin(checker, EMAIL, PW); return checker.ok("GET", `/api/analysis?examId=${id}`); }
      if (r.status !== 200) throw new Error("serverDoc " + r.status);
      return r.json;
    };
    const ensureChecker = async () => { const r = await checker.raw("GET", "/api/account/me"); if (!r.json?.loggedIn) await apiLogin(checker, EMAIL, PW); };
    // 첫 검사 생성 때 API 서버가 실제로 E2E_DATA_DIR 에 쓰는지 확인한다(다른 서버·다른 데이터 폴더 사용 방지)
    let dataDirConfirmed = false;
    const newExam = async (code) => {
      await ensureChecker();
      const before = countFiles(path.join(DATA_DIR, "exams"));
      const id = (await seedReport(checker, code)).id;
      if (!dataDirConfirmed) {
        if (countFiles(path.join(DATA_DIR, "exams")) <= before) throw new SafetyError(`API 서버가 E2E_DATA_DIR(${DATA_DIR}) 에 검사 파일을 만들지 않았습니다. 격리 서버의 저장 폴더를 확인해 주세요.`);
        dataDirConfirmed = true;
      }
      return id;
    };

    browser = await chromium.launch({ channel: "chrome", headless: true });

    async function newCtx() {
      const ctx = await browser.newContext({ acceptDownloads: true, locale: "ko-KR" });
      // 로컬(loopback) 밖으로 나가는 요청은 막고 기록한다 → 1건이라도 있으면 최종 판정 실패
      await ctx.route("**/*", (route) => {
        const u = new URL(route.request().url());
        if (u.protocol === "data:" || u.protocol === "blob:" || (u.protocol === "http:" && isLoopbackHost(u.hostname))) return route.continue();
        blocked.push(u.href);
        return route.abort("blockedbyclient");
      });
      await ctx.addInitScript(() => {
        window.__toasts = [];
        new MutationObserver(() => {
          document.querySelectorAll('div[role="status"][class*="toast"]').forEach((el) => {
            const t = el.textContent.trim();
            if (t && el.dataset.seen !== t) { el.dataset.seen = t; window.__toasts.push(t); }
          });
        }).observe(document, { subtree: true, childList: true, characterData: true });
      });
      return ctx;
    }
    async function newPage(ctx) {
      const page = await ctx.newPage();
      page.__dialogs = []; page.__policy = "dismiss"; page.__reqs = []; page.__navs = [];
      page.on("dialog", async (d) => { page.__dialogs.push({ type: d.type(), msg: d.message() }); page.__policy === "accept" ? await d.accept() : await d.dismiss(); });
      page.on("request", (r) => { const u = new URL(r.url()); if (u.origin === new URL(API).origin && u.pathname.startsWith("/api/")) page.__reqs.push(`${r.method()} ${u.pathname}`); });
      page.on("response", (r) => { const u = new URL(r.url()); if (u.origin === new URL(API).origin && r.status() === 401) page.__reqs.push(`401 ${r.request().method()} ${u.pathname}`); });
      page.on("framenavigated", (f) => { if (f === page.mainFrame()) page.__navs.push(new URL(f.url()).pathname); });
      return page;
    }
    const toasts = (page) => page.evaluate(() => window.__toasts.slice());
    const lastToast = async (page) => (await toasts(page)).at(-1) ?? null;
    const statusPill = (page) => page.locator('#report span[role="status"]').textContent().catch(() => null);
    const ta = (page) => page.locator("#report textarea");
    const reqCount = (page, key) => page.__reqs.filter((r) => r === key).length;
    const count401 = (page) => page.__reqs.filter((r) => r.startsWith("401 ")).length;
    const settle = (page, ms = 1500) => page.waitForTimeout(ms);
    const path_ = (page) => new URL(page.url()).pathname;
    async function uiLogin(page) {
      await page.goto(`${APP}/login`);
      await page.getByPlaceholder("name@hospital.com").fill(EMAIL);
      await page.locator('input[type="password"]').fill(PW);
      await page.getByRole("button", { name: "로그인" }).click();
      await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10000 });
    }
    async function openReport(page, id) {
      await page.goto(`${APP}/exams/${id}/analysis#report`);
      await page.waitForSelector("#report textarea, #report button:has-text('Word')", { timeout: 15000 });
    }
    async function logoutOtherTab(ctx) {
      const p2 = await newPage(ctx);
      await p2.goto(`${APP}/`);
      await p2.getByRole("button", { name: "로그아웃" }).click();
      await p2.waitForTimeout(800);
      return p2;
    }
    // 401 직후 화면 상태 묶음: 주소 유지 + 401 이후 새 이동 없음 + 로그인 화면 아님
    const stayed = (page, id, navMark) => path_(page) === `/exams/${id}/analysis` && page.__navs.length === navMark;


    // ═════ A. 수동 저장 401(다른 탭 로그아웃) → 화면 유지·내용 유지·안내 → 다른 탭 재로그인 → 재저장 ═════
    {
      const id = await newExam("SYN-45-A");
      const ctx = await newCtx(); const page = await newPage(ctx);
      await uiLogin(page); await openReport(page, id);
      await ta(page).fill("세션 끊긴 뒤 미저장 소견");
      const p2 = await logoutOtherTab(ctx);
      const before = dataHashes();
      const nav0 = page.__navs.length; page.__dialogs = []; page.__reqs = [];
      await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page, 2500);
      check("A1", "[REAL] 저장 PUT 실제 401 → 분석 화면 유지(로그인 이동 없음), 이동 경고 창 안 뜸", reqCount(page, `401 PUT /api/exams/${id}/report`) === 1 && stayed(page, id, nav0) && page.__dialogs.length === 0, { url: page.url(), navs: page.__navs.slice(nav0), dialogs: page.__dialogs, reqs: page.__reqs });
      check("A2", "[REAL] 작성 내용 유지, 상태 '저장 실패', 편집 가능, 저장 버튼 활성", (await ta(page).inputValue()) === "세션 끊긴 뒤 미저장 소견" && (await statusPill(page)) === "저장 실패" && !(await ta(page).isDisabled()) && !(await page.getByRole("button", { name: "보고서 저장" }).isDisabled()), { pill: await statusPill(page) });
      check("A3", "[REAL] 오류 안내: 저장 실패 문구 + '사유: 로그인이 필요합니다.'", (await toasts(page)).includes(`${SAVE_BASE} ${LOGIN_REASON}`), { toasts: await toasts(page) });
      check("A4", "[REAL] 401 저장 시도로 서버 검사 파일 불변, 서버 본문 그대로", sameHashes(before, dataHashes()) && (await serverDoc(id)).report.text !== "세션 끊긴 뒤 미저장 소견");
      // 사용자가 스스로 떠나려 하면 미저장 경고가 여전히 지켜 준다(새로고침 시도 → beforeunload → 머무르기)
      page.__dialogs = [];
      await page.reload({ timeout: 3000 }).catch(() => {});
      await settle(page, 800);
      check("A5", "[브라우저] 401 후 사용자가 새로고침 시도 → beforeunload 경고, 머무르면 내용 유지", page.__dialogs.some((d) => d.type === "beforeunload") && (await ta(page).inputValue()) === "세션 끊긴 뒤 미저장 소견", { dialogs: page.__dialogs });
      const ui = {
        topbarEmail: await page.getByText(EMAIL).count(),
        loginLinkInPage: await page.locator('main a[href="/login"]').count(),
        alertBanner: await page.locator('main [role="alert"]').count(),
      };
      info("A6", "[관찰] 401 후 분석 화면의 로그인 안내 수단: 알림(토스트)뿐. 검사 기록 화면 같은 '새 탭에서 로그인' 띠·링크는 없음, TopBar 는 로그인 상태로 표시", ui);
      await uiLogin(p2);
      page.__reqs = [];
      await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
      check("A7", "[REAL] 다른 탭 재로그인 후 같은 화면에서 저장 재시도 → 서버 반영, '✓ 저장 완료', 화면 유지", (await serverDoc(id)).report.text === "세션 끊긴 뒤 미저장 소견" && (await statusPill(page)) === "✓ 저장 완료" && path_(page) === `/exams/${id}/analysis`, { pill: await statusPill(page) });
      page.__dialogs = [];
      await page.getByRole("link", { name: "내담자 리스트" }).click(); await page.waitForTimeout(1000);
      check("A8", "[REAL] 재저장 성공 후 이동 경고 해제(내담자 리스트 바로 이동)", page.__dialogs.length === 0 && path_(page) === "/", { dialogs: page.__dialogs, url: page.url() });
      await ctx.close();
    }


    // ═════ B. 미저장 상태에서 확정 → PUT 401 → 확정 POST 없음 / 저장 후 확정 POST 401 + 재조회 401 → 확정 불확실 → 재로그인 → '확정 상태 확인' ═════
    {
      const id = await newExam("SYN-45-B");
      const ctx = await newCtx(); const page = await newPage(ctx);
      await uiLogin(page); await openReport(page, id);
      await ta(page).fill("확정하려던 소견");
      const p2 = await logoutOtherTab(ctx);
      const nav0 = page.__navs.length; page.__reqs = []; page.__dialogs = [];
      await page.getByRole("button", { name: "보고서 확정" }).click(); await settle(page, 2500);
      check("B1", "[REAL] 미저장 확정 → PUT 401, 확정 POST 0회, 화면 유지, 내용 유지, 서버 REPORT", reqCount(page, `401 PUT /api/exams/${id}/report`) === 1 && reqCount(page, `POST /api/exams/${id}/report/confirm`) === 0 && stayed(page, id, nav0) && (await ta(page).inputValue()) === "확정하려던 소견" && (await serverDoc(id)).state === "REPORT", { reqs: page.__reqs, navs: page.__navs.slice(nav0) });
      check("B2", "[REAL] 안내 '저장하지 못해 확정하지 않았습니다 … 사유: 로그인이 필요합니다.'", (await toasts(page)).includes("보고서를 저장하지 못해 확정하지 않았습니다. 다시 시도해 주세요. " + LOGIN_REASON), { last: await lastToast(page) });
      // 재로그인 → 저장 → 다시 로그아웃 → 확정 POST 401 + 재조회 GET 401
      await uiLogin(p2);
      await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
      check("B3", "[REAL] 재로그인 후 저장 성공", (await serverDoc(id)).report.text === "확정하려던 소견" && (await statusPill(page)) === "✓ 저장 완료");
      await p2.goto(`${APP}/`); await p2.getByRole("button", { name: "로그아웃" }).click(); await p2.waitForTimeout(800);
      const nav1 = page.__navs.length; page.__reqs = []; page.__dialogs = [];
      await page.getByRole("button", { name: "보고서 확정" }).click(); await settle(page, 2500);
      check("B4", "[REAL] 저장본 확정 POST 401 → 상태 재조회 GET 401 → 화면 유지, 이동 없음", reqCount(page, `401 POST /api/exams/${id}/report/confirm`) === 1 && page.__reqs.some((r) => r.startsWith("401 GET /api/analysis")) && stayed(page, id, nav1) && page.__dialogs.length === 0, { reqs: page.__reqs, navs: page.__navs.slice(nav1) });
      check("B5", "[REAL] 확정 불확실 정책 유지: '확정 결과 확인 필요', 편집 잠금, '확정 상태 확인' 버튼, 사유 안내, 서버 REPORT", (await statusPill(page)) === "확정 결과 확인 필요" && (await ta(page).isDisabled()) && (await page.getByRole("button", { name: "확정 상태 확인" }).count()) === 1 && (await toasts(page)).includes("보고서 확정 결과를 확인하지 못했습니다. 확정 상태를 다시 확인하거나 화면을 새로고침해 주세요. " + LOGIN_REASON) && (await serverDoc(id)).state === "REPORT", { pill: await statusPill(page), last: await lastToast(page) });
      page.__dialogs = [];
      await page.getByRole("link", { name: "내담자 리스트" }).click(); await page.waitForTimeout(800);
      check("B6", "[브라우저] 확정 불확실 상태에서 내부 링크 → '확정 결과가 확인되지 않았습니다' 확인창, 취소 시 머무름", page.__dialogs.some((d) => d.msg.includes("확정 결과가 확인되지 않았습니다")) && path_(page) === `/exams/${id}/analysis`, { dialogs: page.__dialogs });
      // 재로그인 후 '확정 상태 확인' → GET 만, POST 추가 없음 → 다시 확정
      await uiLogin(p2);
      page.__reqs = [];
      await page.getByRole("button", { name: "확정 상태 확인" }).click(); await settle(page);
      check("B7", "[REAL] 재로그인 후 '확정 상태 확인' → POST 없이 GET 만, '아직 확정되지 않았습니다. 다시 확정해 주세요.'", reqCount(page, `POST /api/exams/${id}/report/confirm`) === 0 && page.__reqs.some((r) => r === "GET /api/analysis") && (await toasts(page)).includes("보고서가 아직 확정되지 않았습니다. 다시 확정해 주세요."), { reqs: page.__reqs, last: await lastToast(page) });
      await page.getByRole("button", { name: "보고서 확정" }).click(); await settle(page);
      check("B8", "[REAL] 다시 확정 → 서버 COMPLETE, 완료 화면(Word 버튼)", (await serverDoc(id)).state === "COMPLETE" && (await page.getByRole("button", { name: /Word/ }).count()) === 1);
      await ctx.close();
    }


    // ═════ C. 저장 불확실(5xx) 뒤 401 → 불확실 유지 → 재로그인 저장 시 해제 [ROUTE+REAL] ═════
    {
      const id = await newExam("SYN-45-C");
      const ctx = await newCtx(); const page = await newPage(ctx);
      await uiLogin(page); await openReport(page, id);
      const orig = await ta(page).inputValue();
      const putUrl = `**/api/exams/${id}/report`;
      await page.route(putUrl, (r) => r.request().method() === "PUT" ? r.fulfill({ status: 500, contentType: "application/json", body: JSON.stringify({ status: 500, message: "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요." }) }) : r.continue());
      await ta(page).fill("5xx 뒤 고친 글");
      await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
      await page.unroute(putUrl);
      const p2 = await logoutOtherTab(ctx);
      const nav0 = page.__navs.length; page.__reqs = [];
      await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page, 2500);
      check("C1", "[REAL] 500 뒤 재저장 실제 401 → 화면 유지, 내용 유지, 사유 안내", reqCount(page, `401 PUT /api/exams/${id}/report`) === 1 && stayed(page, id, nav0) && (await ta(page).inputValue()) === "5xx 뒤 고친 글" && (await toasts(page)).includes(`${SAVE_BASE} ${LOGIN_REASON}`), { reqs: page.__reqs });
      await ta(page).fill(orig); await settle(page, 300);
      check("C2", "[REAL] 기존 저장 불확실성 정책 유지: 서버와 같은 내용으로 되돌려도 '저장 결과 확인 필요 · 다시 저장'", (await statusPill(page)) === "저장 결과 확인 필요 · 다시 저장", { pill: await statusPill(page) });
      await uiLogin(p2);
      await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
      check("C3", "[REAL] 재로그인 후 정상 저장 → 불확실 해제 '✓ 저장 완료', 서버 일치", (await statusPill(page)) === "✓ 저장 완료" && (await serverDoc(id)).report.text === orig, { pill: await statusPill(page) });
      await ctx.close();
    }


    // ═════ D. 확정 상태: Word 다운로드 401 / 다시 고치기 401 → 화면 유지 → 재로그인 후 성공 [REAL] ═════
    {
      const id = await newExam("SYN-45-D");
      await checker.ok("POST", `/api/exams/${id}/report/confirm`);
      const ctx = await newCtx(); const page = await newPage(ctx);
      await uiLogin(page); await openReport(page, id);
      const p2 = await logoutOtherTab(ctx);
      let downloaded = 0; page.on("download", () => { downloaded++; });
      const nav0 = page.__navs.length; page.__dialogs = []; page.__reqs = [];
      await page.getByRole("button", { name: /Word/ }).click(); await settle(page, 2000);
      check("D1", "[REAL] Word 다운로드 실제 401 → '로그인이 필요합니다.' 안내, 파일 없음, 화면 유지", reqCount(page, `401 GET /api/exams/${id}/report.docx`) === 1 && (await toasts(page)).includes("로그인이 필요합니다.") && downloaded === 0 && stayed(page, id, nav0) && page.__dialogs.length === 0, { reqs: page.__reqs, last: await lastToast(page) });
      page.__reqs = [];
      await page.getByRole("button", { name: "보고서 다시 고치기" }).click(); await settle(page, 2000);
      check("D2", "[REAL] '보고서 다시 고치기' 실제 401 → 화면 유지, 경고 없음, 서버 COMPLETE 유지, 완료 화면 그대로", reqCount(page, `401 POST /api/exams/${id}/report/reopen`) === 1 && stayed(page, id, nav0) && page.__dialogs.length === 0 && (await serverDoc(id)).state === "COMPLETE" && (await page.getByRole("button", { name: /Word/ }).count()) === 1, { reqs: page.__reqs, last: await lastToast(page) });
      await uiLogin(p2);
      page.__reqs = [];
      const wordBtn = page.getByRole("button", { name: /Word/ });
      const btnState = { text: await wordBtn.textContent(), disabled: await wordBtn.isDisabled() };
      let dl = null;
      try {
        [dl] = await Promise.all([page.waitForEvent("download", { timeout: 10000 }), wordBtn.click()]);
      } catch (e) { /* 아래 check 에서 실패로 기록 */ }
      let head = null;
      if (dl) { const file = path.join(DL, dl.suggestedFilename()); await dl.saveAs(file); head = fs.readFileSync(file).subarray(0, 2).toString(); }
      check("D3", "[REAL] 다른 탭 재로그인 후 같은 화면에서 Word 다시 받기 → .docx(PK)", head === "PK", { name: dl?.suggestedFilename(), btnState, reqs: page.__reqs, toasts: await toasts(page) });
      await page.getByRole("button", { name: "보고서 다시 고치기" }).click(); await settle(page);
      check("D4", "[REAL] 재로그인 후 다시 고치기 → 서버 REPORT, 편집 화면", (await serverDoc(id)).state === "REPORT" && (await ta(page).count()) === 1);
      await ctx.close();
    }


    // ═════ E. 실제 세션 만료(유휴 75초, 서버 세션 1분) → 저장 401 → 화면·내용 유지 → 재로그인 후 저장 [REAL] ═════
    {
      const id = await newExam("SYN-45-E");
      const ctx = await newCtx(); const page = await newPage(ctx);
      await uiLogin(page); await openReport(page, id);
      await ta(page).fill("만료 직전까지 쓴 소견");
      console.log("… 세션 만료 대기 75초");
      await page.waitForTimeout(75_000);
      const nav0 = page.__navs.length; page.__dialogs = []; page.__reqs = [];
      await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page, 2500);
      check("E1", "[REAL] 유휴 만료 후 저장 → 실제 401, 자동 이동 없음, 경고 창 없음, 내용 유지, 사유 안내", reqCount(page, `401 PUT /api/exams/${id}/report`) === 1 && stayed(page, id, nav0) && page.__dialogs.length === 0 && (await ta(page).inputValue()) === "만료 직전까지 쓴 소견" && (await toasts(page)).includes(`${SAVE_BASE} ${LOGIN_REASON}`), { reqs: page.__reqs, navs: page.__navs.slice(nav0), last: await lastToast(page) });
      const p2 = await newPage(ctx); await uiLogin(p2);
      await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
      check("E2", "[REAL] 다른 탭 재로그인 후 같은 화면 저장 → 서버 반영", (await serverDoc(id)).report.text === "만료 직전까지 쓴 소견" && (await statusPill(page)) === "✓ 저장 완료");
      await ctx.close();
    }


    // ═════ F. 다른 화면의 기존 로그인 이동 정책 [REAL] ═════
    {
      // F1 내담자 리스트(/) : 세션 무효 후 검색 → 401 → /login 이동
      const ctx = await newCtx(); const page = await newPage(ctx);
      await uiLogin(page); await page.goto(`${APP}/`); await page.waitForSelector('input[placeholder="내담자 코드 또는 이름"]');
      await logoutOtherTab(ctx);
      page.__reqs = [];
      await page.locator('input[placeholder="내담자 코드 또는 이름"]').fill("SYN");
      await page.getByRole("button", { name: "검색" }).click();
      await page.waitForURL(/\/login$/, { timeout: 8000 }).catch(() => {});
      check("F1", "[REAL] 내담자 리스트(/)에서 401 → /login 으로 이동(기존 정책 유지)", path_(page) === "/login" && page.__reqs.some((r) => r.startsWith("401 GET /api/exams")), { url: page.url(), reqs: page.__reqs });
      await ctx.close();
    }
    {
      // F2 검사 기록 화면: 세션 무효 후 입력 → 자동 저장 401 → 화면 유지 + '로그인이 풀려' 안내 띠(기존 예외 유지)
      await ensureChecker();
      const exam = await checker.ok("POST", "/api/exams", { clientCode: "SYN-45-F2", examDate: "2026-12-18" });
      const ctx = await newCtx(); const page = await newPage(ctx);
      await uiLogin(page); await page.goto(`${APP}/exams/${exam.id}/record`);
      const box = page.locator('textarea[placeholder="내담자가 말한 그대로 적습니다"]').first();
      await box.waitFor({ timeout: 15000 });
      await logoutOtherTab(ctx);
      const nav0 = page.__navs.length; page.__reqs = [];
      await box.fill("합성 반응 입력");
      await page.waitForSelector('text=로그인이 풀려 저장하지 못하고 있습니다', { timeout: 15000 }).catch(() => {});
      check("F2", "[REAL] 검사 기록 화면 401 → 이동 없음, '로그인이 풀려…' 안내 띠 + '새 탭에서 로그인' 링크, 입력 유지", path_(page) === `/exams/${exam.id}/record` && page.__navs.length === nav0 && (await page.getByText("로그인이 풀려 저장하지 못하고 있습니다").count()) === 1 && (await page.getByRole("link", { name: "새 탭에서 로그인" }).count()) === 1 && (await box.inputValue()) === "합성 반응 입력", { url: page.url(), reqs: page.__reqs.filter((r) => r.startsWith("401")) });
      await ctx.close();
    }
    {
      // F3 세션 만료 상태에서 분석 화면을 새로 열기(새로고침/직접 접근) → AuthGate 가 /login 으로 보냄(PR #45 와 무관한 기존 정책)
      const id = await newExam("SYN-45-F3");
      const ctx = await newCtx(); const page = await newPage(ctx);
      await uiLogin(page); await openReport(page, id);
      await logoutOtherTab(ctx);
      // 같은 주소(#report 포함)로 goto 하면 해시 이동만 일어나 페이지가 다시 열리지 않으므로 reload 로 새로 연다
      await page.reload();
      await page.waitForURL(/\/login$/, { timeout: 10000 }).catch(() => {});
      check("F3", "[REAL] 로그아웃 상태에서 분석 화면 새로 열기 → /login (AuthGate, 보고서 구역 렌더 안 됨)", path_(page) === "/login" && (await page.locator("#report").count()) === 0, { url: page.url() });
      await ctx.close();
    }

  } catch (e) {
    fatal = e;
    console.error("[예외]", e?.stack || e);
  } finally {
    // 예외가 나도 브라우저는 항상 닫는다
    if (browser) {
      await browser.close().then(
        () => console.log(`[정리] 브라우저 닫음 (connected=${browser.isConnected()})`),
        (e) => console.error("[브라우저 종료 실패]", e.message),
      );
    }
  }

  // ── 3. 결과 저장과 판정: save() 반환값 + 기록 수·ID·결과 파일을 함께 본다 ──
  const saveReturn = save();
  const v = verdict({ saveReturn, results, expectedIds: EXPECTED_IDS, fatal, blocked, resultFile: RESULT_FILE });
  if (!v.ok) console.error("[판정 실패]\n - " + v.problems.join("\n - "));
  console.log(`[판정] ${v.ok ? "OK" : "FAIL"} → 종료 코드 ${v.ok ? 0 : 1}, 결과: ${RESULT_FILE}`);
  return v.ok ? 0 : 1;
}

const isMain = !!process.argv[1] && norm(path.resolve(process.argv[1])) === norm(fileURLToPath(import.meta.url));
if (isMain) {
  main().then(
    (code) => process.exit(code),
    (e) => {
      if (e instanceof SafetyError) {
        console.error(`[안전 점검 거부] ${e.message}`);
        process.exit(2);
      }
      console.error("[중단]", e?.stack || e);
      process.exit(1);
    },
  );
}
