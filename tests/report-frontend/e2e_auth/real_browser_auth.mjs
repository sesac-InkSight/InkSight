// [실제 Chrome + 실제 Spring(격리 H2, AI dummy) + next start] PR #40 리뷰 1 수정 + PR #39 인증 통합 화면 검증.
// 표기: [REAL] 실제 서버 응답만 사용 / [ROUTE] 브라우저에서 특정 요청만 Playwright 로 가로챈 부분 모의(나머지는 실서버)
// 실행: node real_browser_auth.mjs   (세션 만료 검증 75초 대기 포함, 서버 세션 timeout=1m 전제)
import fs from "node:fs";
import path from "node:path";
import { pathToFileURL } from "node:url";
import {
  Client,
  signupOrLogin,
  login as apiLogin,
  seedReport,
  dataHashes,
  sameHashes,
  recorder,
  here,
  API,
  PW_DIR
} from "./lib.mjs";

const { chromium } = await import(pathToFileURL(path.join(PW_DIR, "index.mjs")).href);
const APP = process.env.E2E_FE_URL ?? "http://localhost:13000";
const OUT = here(new URL("./", import.meta.url));
const DL = path.join(OUT, "dl"); fs.mkdirSync(DL, { recursive: true });
const { check, info, save } = recorder(path.join(OUT, "real_browser_result.json"));

const EMAIL = "pr40-browser@example.test", PW = "Synth1234pw";
const SAVE_BASE = "보고서를 저장하지 못했습니다. 작성 내용은 유지됩니다. 다시 저장해 주세요.";
const LOGIN_REASON = "사유: 로그인이 필요합니다.";

// 서버 상태 확인용 별도 세션(브라우저와 쿠키 공유 안 함)
const checker = new Client("checker");
await signupOrLogin(checker, EMAIL, PW);
// 확인용 세션도 서버 세션 1분 제한을 받으므로 401 이면 다시 로그인 후 조회
const serverDoc = async (id) => {
  const r = await checker.raw("GET", `/api/analysis?examId=${id}`);
  if (r.status === 401) { await apiLogin(checker, EMAIL, PW); return checker.ok("GET", `/api/analysis?examId=${id}`); }
  if (r.status !== 200) throw new Error("serverDoc " + r.status);
  return r.json;
};
const newExam = async (code) => (await seedReport(checker, code)).id;

const browser = await chromium.launch({ channel: "chrome", headless: true });

async function newCtx() {
  const ctx = await browser.newContext({ acceptDownloads: true, locale: "ko-KR" });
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
  page.__dialogs = []; page.__policy = "dismiss"; page.__reqs = [];
  page.on("dialog", async (d) => { page.__dialogs.push({ type: d.type(), msg: d.message() }); page.__policy === "accept" ? await d.accept() : await d.dismiss(); });

  page.on("request", (r) => {
    const url = new URL(r.url());

    if (
      url.origin === new URL(API).origin &&
      url.pathname.startsWith("/api/")
    ) {
      page.__reqs.push(`${r.method()} ${url.pathname}`);
    }
  });

  return page;
}

const toasts = (page) => page.evaluate(() => window.__toasts.slice());
const lastToast = async (page) => (await toasts(page)).at(-1) ?? null;
const statusPill = (page) => page.locator('#report span[role="status"]').textContent().catch(() => null);
const ta = (page) => page.locator("#report textarea");
const reqCount = (page, key) => page.__reqs.filter((r) => r === key).length;
async function uiLogin(page, email = EMAIL, pw = PW) {
  await page.goto(`${APP}/login`);
  await page.getByPlaceholder("name@hospital.com").fill(email);
  await page.locator('input[type="password"]').fill(pw);
  await page.getByRole("button", { name: "로그인" }).click();
  await page.waitForURL((u) => !u.pathname.startsWith("/login"), { timeout: 10000 });
}
async function openReport(page, id) {
  await page.goto(`${APP}/exams/${id}/analysis#report`);
  await page.waitForSelector("#report textarea, #report button:has-text('Word')", { timeout: 15000 });
}
const settle = (page, ms = 1200) => page.waitForTimeout(ms);
async function uiLogoutInOtherTab(ctx) {
  const p2 = await newPage(ctx);
  await p2.goto(`${APP}/`);
  await p2.getByRole("button", { name: "로그아웃" }).click();
  await p2.waitForTimeout(800);
  return p2;
}


// ═════ R1~R2 AuthGate·TopBar(비로그인) [REAL] ═════
{
  const id = await newExam("SYN-BR-A");
  const ctx = await newCtx(); const page = await newPage(ctx);
  await page.goto(`${APP}/exams/${id}/analysis#report`);
  await page.waitForURL(/\/login/, { timeout: 10000 }).catch(() => {});
  const shown = await page.locator("#report").count();
  check("R1", "[REAL] 비로그인으로 분석 화면 직접 접근 → /login 으로 이동, 보고서 구역 렌더 안 됨", new URL(page.url()).pathname === "/login" && shown === 0, { url: page.url() });
  await page.goto(`${APP}/`);
  await page.waitForURL(/\/notices/, { timeout: 10000 }).catch(() => {});
  const adminLink = await page.getByRole("link", { name: "관리자", exact: true }).count();
  const listLink = await page.getByRole("link", { name: "내담자 리스트" }).count();
  check("R2", "[REAL] 비로그인 첫 화면 → /notices, TopBar 에 '관리자' 링크 있음·'내담자 리스트' 없음", new URL(page.url()).pathname === "/notices" && adminLink === 1 && listLink === 0, { url: page.url(), adminLink, listLink });
  await ctx.close();
}


// ═════ R3~R4 로그인 정상 흐름(저장·확정·조회·다운로드·다시 고치기) [REAL] ═════
{
  const id = await newExam("SYN-BR-B");
  const ctx = await newCtx(); const page = await newPage(ctx);
  await uiLogin(page);
  await openReport(page, id);
  const email = await page.getByText(EMAIL).count();
  const pwLink = await page.getByRole("link", { name: "비밀번호 변경" }).count();
  const adminLink = await page.getByRole("link", { name: "관리자", exact: true }).count();
  const listLink = await page.getByRole("link", { name: "내담자 리스트" }).count();
  check("R3", "[REAL] 로그인 후 TopBar: 이메일·비밀번호 변경·로그아웃·내담자 리스트 표시, '관리자' 링크 숨김", email === 1 && pwLink === 1 && adminLink === 0 && listLink === 1 && (await page.getByRole("button", { name: "로그아웃" }).count()) === 1, { email, pwLink, adminLink, listLink });
  await ta(page).fill("브라우저 로그인 저장 본문");
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
  let sd = await serverDoc(id);
  check("R4-1", "[REAL] 수동 저장 → 서버 반영, '✓ 저장 완료', 성공 알림", sd.report.text === "브라우저 로그인 저장 본문" && (await statusPill(page)) === "✓ 저장 완료" && (await toasts(page)).includes("보고서를 저장했습니다."), { pill: await statusPill(page) });
  await page.getByRole("button", { name: "보고서 확정" }).click(); await settle(page);
  sd = await serverDoc(id);
  check("R4-2", "[REAL] 확정 → 서버 COMPLETE, 완료 화면(Word 버튼)", sd.state === "COMPLETE" && (await page.getByRole("button", { name: /Word/ }).count()) === 1);
  const [dl] = await Promise.all([page.waitForEvent("download", { timeout: 10000 }), page.getByRole("button", { name: /Word/ }).click()]);
  const file = path.join(DL, dl.suggestedFilename());
  await dl.saveAs(file);
  const head = fs.readFileSync(file).subarray(0, 2).toString();
  check("R4-3", "[REAL] 실제 Spring Word 다운로드 → .docx(PK), 서버 파일명", head === "PK" && /^결과지_SYN-BR-B_.*\.docx$/.test(dl.suggestedFilename()), { name: dl.suggestedFilename(), size: fs.statSync(file).size });
  await page.reload(); await page.waitForSelector("#report button:has-text('Word')");
  check("R4-4", "[REAL] 새로고침(조회) 후에도 완료 상태", (await page.locator("#report textarea").count()) === 0);
  await page.getByRole("button", { name: "보고서 다시 고치기" }).click(); await settle(page);
  check("R4-5", "[REAL] 다시 고치기 → 서버 REPORT, 편집 화면", (await serverDoc(id)).state === "REPORT" && (await ta(page).count()) === 1);
  await ctx.close();
}


// ═════ R5~R7 세션 무효화(다른 탭 로그아웃) → 저장 401 → 경고 머무르기 → 다른 탭 재로그인 → 재저장 [REAL] ═════
{
  const id = await newExam("SYN-BR-C");
  const ctx = await newCtx(); const page = await newPage(ctx);
  await uiLogin(page); await openReport(page, id);
  await ta(page).fill("세션 끊긴 뒤 미저장 소견");
  const p2 = await uiLogoutInOtherTab(ctx);
  const before = dataHashes();
  page.__dialogs = [];
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page, 2000);
  const tl = await toasts(page);
  // [PR #45 정책 변경] 이전: 401 → 로그인 이동 시도 → beforeunload 경고 → 이후: 분석 화면은 이동 시도 자체가 없어 경고 창도 없음
  check("R5-1", "[REAL] 세션 무효 후 저장 → 실제 401 → 분석 화면 유지(로그인 이동 없음), 경고 창 없음", page.__dialogs.length === 0 && page.url().includes(`/exams/${id}/analysis`), { dialogs: page.__dialogs, url: page.url() });
  check("R5-2", "[REAL] 401 후 분석 화면 유지, 작성 내용 유지, '저장 실패'", page.url().includes(`/exams/${id}/analysis`) && (await ta(page).inputValue()) === "세션 끊긴 뒤 미저장 소견" && (await statusPill(page)) === "저장 실패", { url: page.url(), pill: await statusPill(page) });
  check("R5-3", "[REAL] 오류 알림에 서버 사유 '로그인이 필요합니다.' 표시", tl.includes(`${SAVE_BASE} ${LOGIN_REASON}`), { toasts: tl });
  check("R5-4", "[REAL] 401 저장 시도로 서버 파일·본문 불변", sameHashes(before, dataHashes()) && (await serverDoc(id)).report.text !== "세션 끊긴 뒤 미저장 소견");
  // 4xx 거절 → 기존 저장 내용으로 되돌리면 경고 해제(실서버 401)
  const orig = (await serverDoc(id)).report.text;
  await ta(page).fill(orig); await settle(page, 300);
  page.__dialogs = [];
  check("R5-5", "[REAL] 401 거절 후 서버와 같은 내용으로 되돌림 → '✓ 저장 완료', 저장 버튼 비활성", (await statusPill(page)) === "✓ 저장 완료" && (await page.getByRole("button", { name: "보고서 저장" }).isDisabled()), { pill: await statusPill(page) });
  await ta(page).fill("세션 끊긴 뒤 미저장 소견");
  // 다른 탭에서 재로그인 → 같은 화면에서 다시 저장
  await uiLogin(p2);
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
  check("R6", "[REAL] 다른 탭 재로그인 후 같은 화면에서 저장 재시도 → 서버 반영, '✓ 저장 완료'", (await serverDoc(id)).report.text === "세션 끊긴 뒤 미저장 소견" && (await statusPill(page)) === "✓ 저장 완료", { pill: await statusPill(page) });
  // 미저장 상태에서 확정 → 저장 PUT 401 → 확정 POST 없음
  await ta(page).fill("확정하려던 소견");
  await p2.goto(`${APP}/`); await p2.getByRole("button", { name: "로그아웃" }).click(); await p2.waitForTimeout(800);
  page.__reqs = []; page.__dialogs = [];
  await page.getByRole("button", { name: "보고서 확정" }).click(); await settle(page, 2000);
  check("R7", "[REAL] 세션 무효 + 미저장 확정 → PUT 401, 확정 POST 0회, 화면·내용 유지, 서버 REPORT", reqCount(page, `PUT /api/exams/${id}/report`) === 1 && reqCount(page, `POST /api/exams/${id}/report/confirm`) === 0 && (await ta(page).inputValue()) === "확정하려던 소견" && (await serverDoc(id)).state === "REPORT" && (await toasts(page)).includes("보고서를 저장하지 못해 확정하지 않았습니다. 다시 시도해 주세요. " + LOGIN_REASON), { reqs: page.__reqs, last: await lastToast(page) });
  // [PR #45 정책 변경] 이전: 저장 401 → 자동 로그인 이동 → 경고에서 '나가기' → 이후: 자동 이동이 없으므로
  //   사용자가 직접 로그인 화면으로 떠나는 경우로 바꿔, 미저장 경고가 뜨고 '나가기'를 고르면 내용이 사라지는지 본다
  page.__dialogs = [];
  page.__policy = "accept";
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page, 1500);
  const stayedAfter401 = page.url().includes(`/exams/${id}/analysis`);
  await page.goto(`${APP}/login`).catch(() => {});
  await page.waitForURL(/\/login/, { timeout: 8000 }).catch(() => {});
  const wentLogin = new URL(page.url()).pathname === "/login" && stayedAfter401 && page.__dialogs.some((d) => d.type === "beforeunload");
  page.__policy = "dismiss";
  await uiLogin(page); await openReport(page, id);
  const textAfter = await ta(page).inputValue();
  info("R7b", "[REAL] 401 뒤 사용자가 직접 떠나며 경고에서 '나가기' → /login, 재로그인 후 다시 열면 미저장 내용('확정하려던 소견') 없음, 서버 마지막 저장본 표시(알려진 한계)", { wentLogin, textAfter, lost: textAfter !== "확정하려던 소견" });
  check("R7c", "[REAL] 저장 401 뒤 화면 유지 → 사용자가 직접 떠나면 beforeunload 경고 → '나가기' 선택 시 /login 이동", wentLogin, { dialogs: page.__dialogs });
  await ctx.close();
}


// ═════ R8 실제 409(다른 탭에서 확정) 저장 거절 → 사유 + 되돌리면 경고 해제 [REAL] ═════
{
  const id = await newExam("SYN-BR-D");
  const ctx = await newCtx(); const page = await newPage(ctx);
  await uiLogin(page); await openReport(page, id);
  const orig = await ta(page).inputValue();
  await checker.ok("POST", `/api/exams/${id}/report/confirm`); // 다른 곳에서 확정
  await ta(page).fill("확정 뒤 고친 글");
  const before = dataHashes();
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
  check("R8-1", "[REAL] 실제 409 저장 거절 → 사유 '보고서 작성 단계가 아닙니다.' 표시, 내용 유지, 서버 불변", (await toasts(page)).includes(`${SAVE_BASE} 사유: 보고서 작성 단계가 아닙니다.`) && (await ta(page).inputValue()) === "확정 뒤 고친 글" && sameHashes(before, dataHashes()), { last: await lastToast(page) });
  await ta(page).fill(orig); await settle(page, 300);
  page.__dialogs = [];
  await page.getByRole("link", { name: "내담자 리스트" }).click(); await page.waitForTimeout(1000);
  check("R8-2", "[REAL] 409 후 되돌리면 이동 경고 없음(내담자 리스트 바로 이동)", page.__dialogs.length === 0 && new URL(page.url()).pathname === "/", { dialogs: page.__dialogs, url: page.url() });
  await ctx.close();
}


// ═════ R9 실제 확정 409 + GET COMPLETE → 확정 성공 처리 [REAL] ═════
{
  const id = await newExam("SYN-BR-E");
  const ctx = await newCtx(); const page = await newPage(ctx);
  await uiLogin(page); await openReport(page, id);
  await checker.ok("POST", `/api/exams/${id}/report/confirm`); // 같은 글로 다른 탭이 먼저 확정
  page.__reqs = [];
  await page.getByRole("button", { name: "보고서 확정" }).click(); await settle(page);
  const tl = await toasts(page);
  check("R9", "[REAL] 확정 POST 실제 409 → GET 재조회 COMPLETE → 성공 처리(오류 알림 없음, 완료 화면)", reqCount(page, `POST /api/exams/${id}/report/confirm`) === 1 && reqCount(page, "GET /api/analysis") >= 1 && tl.includes("보고서가 확정된 것을 확인했습니다.") && (await page.getByRole("button", { name: /Word/ }).count()) === 1, { reqs: page.__reqs, toasts: tl });
  await ctx.close();
}


// ═════ R10 5xx(브라우저 가로채기) → 되돌려도 불확실 유지, 이후 401(실서버) 에도 유지, 정상 저장 시 해제 [ROUTE+REAL] ═════
{
  const id = await newExam("SYN-BR-F");
  const ctx = await newCtx(); const page = await newPage(ctx);
  await uiLogin(page); await openReport(page, id);
  const orig = await ta(page).inputValue();
  const putUrl = `**/api/exams/${id}/report`;
  await page.route(putUrl, (r) => r.request().method() === "PUT" ? r.fulfill({ status: 500, contentType: "application/json", body: JSON.stringify({ status: 500, message: "요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요." }) }) : r.continue());
  await ta(page).fill("5xx 뒤 고친 글");
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
  await page.unroute(putUrl);
  await ta(page).fill(orig); await settle(page, 300);
  page.__dialogs = [];
  await page.getByRole("link", { name: "내담자 리스트" }).click(); await page.waitForTimeout(800);
  check("R10-1", "[ROUTE] PUT 500 → 되돌려도 '저장 결과 확인 필요 · 다시 저장', 내부 링크 확인창(취소 시 머무름)", (await statusPill(page)) === "저장 결과 확인 필요 · 다시 저장" && page.__dialogs.some((d) => d.type === "confirm") && page.url().includes(`/exams/${id}/analysis`), { pill: await statusPill(page), dialogs: page.__dialogs });
  // 세션 무효 → 재저장 401(실서버) → 불확실 유지
  const p2 = await uiLogoutInOtherTab(ctx);
  page.__dialogs = [];
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page, 2000);
  await ta(page).fill(orig + " "); await ta(page).fill(orig); await settle(page, 300);
  check("R10-2", "[REAL] 500 뒤 재저장 실제 401 → 불확실 해제 안 됨(되돌려도 '저장 결과 확인 필요')", (await statusPill(page)) === "저장 결과 확인 필요 · 다시 저장" && (await toasts(page)).includes(`${SAVE_BASE} ${LOGIN_REASON}`), { pill: await statusPill(page) });
  await uiLogin(p2);
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
  check("R10-3", "[REAL] 재로그인 후 정상 저장 → 불확실 해제 '✓ 저장 완료', 서버 일치", (await statusPill(page)) === "✓ 저장 완료" && (await serverDoc(id)).report.text === orig, { pill: await statusPill(page) });
  await ctx.close();
}


// ═════ R11 확정 실패(가로채기) + GET 실서버 REPORT → 사유 + 재시도 / GET 도 실패 → 불확실 + GET 만 [ROUTE+REAL] ═════
{
  const id = await newExam("SYN-BR-G");
  const ctx = await newCtx(); const page = await newPage(ctx);
  await uiLogin(page); await openReport(page, id);
  const confirmUrl = `**/api/exams/${id}/report/confirm`;
  await page.route(confirmUrl, (r) => r.fulfill({ status: 503, contentType: "application/json", body: JSON.stringify({ status: 503, message: "분석하지 못했습니다. 잠시 후 다시 시도해 주세요." }) }));
  await page.getByRole("button", { name: "보고서 확정" }).click(); await settle(page);
  check("R11-1", "[ROUTE POST 503 + REAL GET REPORT] '저장되었지만 확정하지 못했습니다 … 사유: …', '저장 완료 · 확정 실패'", (await toasts(page)).includes("보고서 내용은 저장되었지만 확정하지 못했습니다. 다시 시도해 주세요. 사유: 분석하지 못했습니다. 잠시 후 다시 시도해 주세요.") && (await statusPill(page)) === "저장 완료 · 확정 실패", { last: await lastToast(page), pill: await statusPill(page) });
  await page.route("**/api/analysis?*", (r) => r.abort("failed"));
  page.__reqs = [];
  await page.getByRole("button", { name: "보고서 확정" }).click(); await settle(page);
  check("R11-2", "[ROUTE POST 503 + GET 실패] '확정 결과를 확인하지 못했습니다 … 사유: (POST 사유)', '확정 결과 확인 필요', 편집 잠금", (await toasts(page)).includes("보고서 확정 결과를 확인하지 못했습니다. 확정 상태를 다시 확인하거나 화면을 새로고침해 주세요. 사유: 분석하지 못했습니다. 잠시 후 다시 시도해 주세요.") && (await statusPill(page)) === "확정 결과 확인 필요" && (await ta(page).isDisabled()), { last: await lastToast(page) });
  page.__dialogs = [];
  await page.getByRole("link", { name: "내담자 리스트" }).click(); await page.waitForTimeout(600);
  check("R11-3", "[브라우저] 확정 불확실 상태에서 내부 링크 → '확정 결과가 확인되지 않았습니다' 확인창", page.__dialogs.some((d) => d.msg.includes("확정 결과가 확인되지 않았습니다")), { dialogs: page.__dialogs });
  const postsBefore = reqCount(page, `POST /api/exams/${id}/report/confirm`);
  await page.getByRole("button", { name: "확정 상태 확인" }).click(); await settle(page);
  await page.getByRole("button", { name: "확정 상태 확인" }).click(); await settle(page);
  check("R11-4", "[브라우저] '확정 상태 확인' 2회 → POST 추가 0, GET 만 시도", reqCount(page, `POST /api/exams/${id}/report/confirm`) === postsBefore && page.__reqs.filter((r) => r.startsWith("GET /api/analysis")).length >= 3, { reqs: page.__reqs });
  await page.unroute("**/api/analysis?*"); await page.unroute(confirmUrl);
  await page.getByRole("button", { name: "확정 상태 확인" }).click(); await settle(page);
  check("R11-5", "[REAL GET] 조회 성공(서버 REPORT) → POST 없이 '아직 확정되지 않았습니다', 다시 확정 가능 → 실서버 확정 성공", (await toasts(page)).includes("보고서가 아직 확정되지 않았습니다. 다시 확정해 주세요.") && reqCount(page, `POST /api/exams/${id}/report/confirm`) === postsBefore, { last: await lastToast(page) });
  await page.getByRole("button", { name: "보고서 확정" }).click(); await settle(page);
  check("R11-6", "[REAL] 재확정 → 서버 COMPLETE", (await serverDoc(id)).state === "COMPLETE");
  await ctx.close();
}


// ═════ R12 Word 다운로드 401 [REAL] ═════
{
  const id = await newExam("SYN-BR-H");
  await checker.ok("POST", `/api/exams/${id}/report/confirm`);
  const ctx = await newCtx(); const page = await newPage(ctx);
  await uiLogin(page); await openReport(page, id);
  await uiLogoutInOtherTab(ctx);
  let downloaded = false; page.on("download", () => { downloaded = true; });
  page.__dialogs = [];
  await page.getByRole("button", { name: /Word/ }).click(); await settle(page, 1500);
  check("R12", "[REAL] 세션 무효 후 Word 다운로드 → 실제 401, '로그인이 필요합니다.' 오류 알림, 파일 없음, 화면 이동 없음", (await toasts(page)).includes("로그인이 필요합니다.") && !downloaded && page.url().includes(`/exams/${id}/analysis`) && page.__dialogs.length === 0, { last: await lastToast(page), url: page.url() });
  await ctx.close();
}


// ═════ R13 실제 세션 만료(유휴 75초) → 저장 401 → 머무르기 → 내용 유지 → 재로그인 후 저장 [REAL] ═════
{
  const id = await newExam("SYN-BR-I");
  const ctx = await newCtx(); const page = await newPage(ctx);
  await uiLogin(page); await openReport(page, id);
  await ta(page).fill("만료 직전까지 쓴 소견");
  page.__reqs = [];
  console.log("… 세션 만료 대기 75초");
  await page.waitForTimeout(75_000);
  const idleReqs = page.__reqs.slice();
  page.__dialogs = [];
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page, 2000);
  // [PR #45 정책 변경] 이전: 401 → 이동 시도 → beforeunload 경고 → 이후: 이동 시도·경고 창 없이 화면 유지
  check("R13-1", "[REAL] 유휴 75초(서버 세션 1분) 후 저장 → 401, 분석 화면 유지(경고 창 없음), 내용 유지, 사유 표시", page.__dialogs.length === 0 && page.url().includes(`/exams/${id}/analysis`) && (await ta(page).inputValue()) === "만료 직전까지 쓴 소견" && (await toasts(page)).includes(`${SAVE_BASE} ${LOGIN_REASON}`), { idleReqs, dialogs: page.__dialogs, last: await lastToast(page) });
  const p2 = await newPage(ctx); await uiLogin(p2);
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
  check("R13-2", "[REAL] 다른 탭 재로그인 후 저장 → 서버 반영", (await serverDoc(id)).report.text === "만료 직전까지 쓴 소견" && (await statusPill(page)) === "✓ 저장 완료");
  await ctx.close();
}


// ═════ R14 관리자 로그인 TopBar·보고서 사용 [REAL] ═════
{
  const id = await newExam("SYN-BR-J");
  const ctx = await newCtx(); const page = await newPage(ctx);
  await page.goto(`${APP}/admin/login`);
  await page.locator('input[autocomplete="username"]').fill("pr40admin");
  await page.locator('input[type="password"]').fill("Admin1234pw");
  await page.getByRole("button", { name: "로그인" }).click();
  await page.waitForURL((u) => !u.pathname.startsWith("/admin/login"), { timeout: 10000 }).catch(() => {});
  await openReport(page, id);
  const adminText = await page.getByText("pr40admin").count();
  const adminLink = await page.getByRole("link", { name: "관리자", exact: true }).count();
  const listLink = await page.getByRole("link", { name: "내담자 리스트" }).count();
  check("R14-1", "[REAL] 관리자 로그인 → 분석 화면 접근, TopBar '관리자 아이디'·관리자 링크·내담자 리스트", adminText >= 1 && adminLink === 1 && listLink === 1, { adminText, adminLink, listLink });
  await ta(page).fill("관리자 저장 본문");
  await page.getByRole("button", { name: "보고서 저장" }).click(); await settle(page);
  check("R14-2", "[REAL] 관리자 세션 보고서 저장 → 서버 반영", (await serverDoc(id)).report.text === "관리자 저장 본문");
  await ctx.close();
}


// ═════ R15 TopBar 로그아웃 버튼(미저장 상태) 관찰 [REAL] ═════
{
  const id = await newExam("SYN-BR-K");
  const ctx = await newCtx(); const page = await newPage(ctx);
  await uiLogin(page); await openReport(page, id);
  await ta(page).fill("로그아웃 전 미저장");
  page.__dialogs = [];
  await page.getByRole("button", { name: "로그아웃" }).click(); await settle(page);
  info("R15", "[REAL] 미저장 상태에서 같은 화면 TopBar '로그아웃' 버튼 → 확인창 없이 로그아웃, 화면·내용은 그대로(이후 저장 시 401 경로)", { dialogs: page.__dialogs, url: page.url(), text: await ta(page).inputValue().catch(() => null), last: await lastToast(page) });
  await ctx.close();
}


await browser.close();
process.exitCode = save() ? 0 : 1;