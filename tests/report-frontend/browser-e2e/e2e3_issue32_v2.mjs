// #32 추가 실브라우저 E2E (실제 로컬 Spring 18080 + next start 13000, Chrome headless)
// 기존 e2e.mjs / e2e2.mjs 가 다루지 않은 항목: 링크 취소, 새 탭, 리스너 수, 저장·확정 실패/불일치, 연타, 처리 중 이동, 뒤로/앞으로·프로그램 이동 한계, 보이지 않는 문자
import { chromium } from "playwright";
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

const FE = process.env.E2E_FE_URL ?? "http://localhost:13000", API = process.env.E2E_API_URL ?? "http://localhost:18080";
const results = [];
const check = (name, ok, detail = "") => { results.push({ name, ok: !!ok, detail }); console.log(`${ok ? "PASS" : "FAIL"} ${name}${detail ? " — " + detail : ""}`); };
const info = (name, detail) => { results.push({ name, info: true, detail }); console.log(`INFO ${name} — ${detail}`); };
const seed = () => JSON.parse(execFileSync("node", [path.join(import.meta.dirname, "seed.mjs")]).toString()).id;
const getDoc = async (id) => { const r = await fetch(`${API}/api/analysis?examId=${id}`); return r.ok ? r.json() : { status: r.status }; };
const call = async (m, p, body) => { const r = await fetch(API + p, { method: m, headers: body ? { "Content-Type": "application/json" } : {}, body: body !== undefined ? JSON.stringify(body) : undefined }); return { status: r.status, body: await r.text() }; };

const browser = await chromium.launch({ channel: "chrome", headless: true });

// 리스너 수 계측 스크립트(페이지 로드 전에 주입)
const COUNTER = () => {
  window.__ls = { click: 0, unload: 0 };
  const da = Document.prototype.addEventListener, dr = Document.prototype.removeEventListener;
  const wa = window.addEventListener.bind(window), wr = window.removeEventListener.bind(window);
  const cap = (o) => o === true || (o && o.capture === true);
  Document.prototype.addEventListener = function (t, f, o) { if (t === "click" && cap(o)) window.__ls.click++; return da.call(this, t, f, o); };
  Document.prototype.removeEventListener = function (t, f, o) { if (t === "click" && cap(o)) window.__ls.click--; return dr.call(this, t, f, o); };
  window.addEventListener = function (t, f, o) { if (t === "beforeunload") window.__ls.unload++; return wa(t, f, o); };
  window.removeEventListener = function (t, f, o) { if (t === "beforeunload") window.__ls.unload--; return wr(t, f, o); };
};

async function open(id, { counter = false, dialog = "accept" } = {}) {
  const ctx = await browser.newContext({ acceptDownloads: true });
  if (counter) await ctx.addInitScript(COUNTER);
  const page = await ctx.newPage();
  const reqs = [];
  page.on("request", (r) => { if (r.url().includes(`/api/exams/${id}/report`) && !["GET", "OPTIONS"].includes(r.method())) reqs.push(`${r.method()} ${r.url().replace(`${API}/api/exams/${id}`, "")}`); });
  const dialogs = [];
  const t = { ctx, page, reqs, dialogs, dialogMode: dialog };
  page.on("dialog", async (d) => { dialogs.push(d.type() + ":" + d.message().slice(0, 20)); if (t.dialogMode === "dismiss") await d.dismiss(); else await d.accept(); });
  await page.goto(`${FE}/exams/${id}/analysis#report`);
  await page.locator("#report textarea").waitFor();
  Object.assign(t, {
    area: page.locator("#report textarea"),
    statusText: async () => (await page.locator("#report [role=status]").textContent())?.trim(),
    saveBtn: page.getByRole("button", { name: /^(보고서 저장|저장 중\.\.\.)$/ }),
    confirmBtn: page.getByRole("button", { name: /^(보고서 확정|확정 중\.\.\.)$/ }),
    toast: async () => (await page.locator("body").innerText()),
  });
  return t;
}
const waitStatus = (t, s) => t.page.waitForFunction((s) => document.querySelector("#report [role=status]")?.textContent.includes(s), s, { timeout: 10000 });

// ── A. 링크 이동 취소/승인 (실제 Next Link) ──
const LINKS = [
  ["내담자 리스트", (p) => p.getByRole("link", { name: "내담자 리스트" }), "/"],
  ["로고", (p) => p.getByRole("link", { name: "InkSight 처음 화면" }), "/"],
  ["공지사항", (p) => p.getByRole("link", { name: "공지사항" }), "/notices"],
  ["비밀번호 변경", (p) => p.getByRole("link", { name: "비밀번호 변경" }), "/account/password"], // [격리 수정] PR #39: 로그인 시 '관리자' 링크 숨김 → 새 TopBar 링크로 대체
  ["검사 기록 단계", (p) => p.getByRole("navigation", { name: "검사 진행 단계" }).getByRole("link", { name: /검사 기록/ }), null],
];
for (const [label, get, dest] of LINKS) {
  const id = seed();
  const t = await open(id, { dialog: "dismiss" });
  await t.area.fill(`취소 테스트 ${label}`);
  await get(t.page).click();
  await t.page.waitForTimeout(1200);
  const url = new URL(t.page.url());
  check(`A. ${label}: 취소 → 이동 안 함`, url.pathname === `/exams/${id}/analysis`, url.pathname);
  check(`A. ${label}: 취소 → 확인창 1회`, t.dialogs.length === 1 && t.dialogs[0].startsWith("confirm"), t.dialogs.join("/"));
  check(`A. ${label}: 취소 → 편집 내용·미저장 표시 유지`, (await t.area.inputValue()) === `취소 테스트 ${label}` && (await t.statusText()) === "미저장 변경 사항");
  t.dialogMode = "accept";
  await get(t.page).click();
  const want = dest ?? `/exams/${id}/record`;
  await t.page.waitForURL((u) => u.pathname === want, { timeout: 8000 }).catch(() => {});
  check(`A. ${label}: 승인 → ${want} 이동`, new URL(t.page.url()).pathname === want, new URL(t.page.url()).pathname);
  check(`A. ${label}: 저장 요청 0회`, t.reqs.length === 0, t.reqs.join(","));
  await t.ctx.close();
}

// ── B. 새 탭 열기(Ctrl+클릭) / 저장 후 이동 ──
{
  const id = seed();
  const t = await open(id);
  await t.area.fill("새 탭 테스트");
  const [popup] = await Promise.all([t.ctx.waitForEvent("page", { timeout: 8000 }).catch(() => null), t.page.getByRole("link", { name: "공지사항" }).click({ modifiers: ["Control"] })]);
  await t.page.waitForTimeout(800);
  check("B. Ctrl+클릭 → 새 탭 열림", !!popup, popup ? new URL(popup.url()).pathname : "없음");
  check("B. Ctrl+클릭 → 확인창 없음", t.dialogs.length === 0, t.dialogs.join("/"));
  check("B. Ctrl+클릭 → 원래 탭 그대로·내용 유지", new URL(t.page.url()).pathname === `/exams/${id}/analysis` && (await t.area.inputValue()) === "새 탭 테스트");
  await t.saveBtn.click(); await waitStatus(t, "✓ 저장 완료");
  await t.page.getByRole("link", { name: "공지사항" }).click();
  await t.page.waitForURL(/\/notices/, { timeout: 8000 }).catch(() => {});
  check("B. 저장 완료 후 링크 이동: 확인창 없이 이동", t.dialogs.length === 0 && t.page.url().includes("/notices"), t.dialogs.join("/"));
  await t.ctx.close();
}

// ── C. 새로고침 경고 취소 → 내용 유지 / 저장 후 새로고침 경고 없음 ──
{
  const id = seed();
  const t = await open(id, { dialog: "dismiss" });
  await t.area.fill("새로고침 취소 테스트");
  await t.page.reload({ timeout: 3000 }).catch(() => {});
  await t.page.waitForTimeout(800);
  check("C. 미저장 새로고침 → beforeunload 경고", t.dialogs.some((d) => d.startsWith("beforeunload")), t.dialogs.join("/"));
  check("C. 경고 취소 → 내용 유지", (await t.area.inputValue()) === "새로고침 취소 테스트");
  t.dialogs.length = 0;
  await t.saveBtn.click(); await waitStatus(t, "✓ 저장 완료");
  await t.page.reload(); await t.area.waitFor();
  check("C. 저장 후 새로고침 → 경고 없음, 저장본 표시", t.dialogs.length === 0 && (await t.area.inputValue()) === "새로고침 취소 테스트", t.dialogs.join("/"));
  await t.ctx.close();
}

// ── D. 리스너 수(실브라우저) ──
{
  const id = seed();
  const t = await open(id, { counter: true });
  const ls = () => t.page.evaluate(() => ({ ...window.__ls }));
  const base = await ls();
  for (let i = 0; i < 15; i++) await t.area.type("가", { delay: 5 });
  const typing = await ls();
  check("D. 입력 15회 후 가드 리스너 click +1, beforeunload +1 (중복 없음)", typing.click - base.click === 1 && typing.unload - base.unload === 1, JSON.stringify({ base, typing }));
  await t.saveBtn.click(); await waitStatus(t, "✓ 저장 완료");
  const saved = await ls();
  check("D. 저장 완료 후 가드 리스너 해제", saved.click === base.click && saved.unload === base.unload, JSON.stringify(saved));
  await t.area.type("나");
  await t.page.getByRole("link", { name: "공지사항" }).click();
  await t.page.waitForURL(/\/notices/, { timeout: 8000 }).catch(() => {});
  const after = await ls();
  check("D. 승인 후 다른 화면 이동 → 가드 리스너 남지 않음", after.click <= base.click && after.unload <= base.unload, JSON.stringify(after));
  await t.ctx.close();
}

// ── E. 저장 실패/불일치/재시도 (네트워크 가로채기, 서버 상태 확인) ──
{
  const id = seed();
  const t = await open(id);
  const before = (await getDoc(id)).report.text;
  await t.page.route(`**/api/exams/${id}/report`, (r) => r.request().method() === "PUT" ? r.abort("failed") : r.continue());
  await t.area.fill("네트워크 끊김 글");
  await t.saveBtn.click(); await waitStatus(t, "저장 실패");
  check("E. 네트워크 실패 → 저장 실패 표시·내용 유지·서버 그대로", (await t.area.inputValue()) === "네트워크 끊김 글" && (await getDoc(id)).report.text === before);
  await t.page.unroute(`**/api/exams/${id}/report`);
  // 서버는 저장하지만 응답 본문을 바꿔 보냄(불일치)
  await t.page.route(`**/api/exams/${id}/report`, async (r) => {
    if (r.request().method() !== "PUT") return r.continue();
    const resp = await r.fetch(); const j = await resp.json(); j.report.text = "서버가 바꾼 글";
    await r.fulfill({ response: resp, json: j });
  });
  await t.saveBtn.click(); await waitStatus(t, "저장 실패");
  const srv = (await getDoc(id)).report.text;
  check("E. 저장 응답 내용 불일치 → 저장 실패 표시", (await t.statusText()) === "저장 실패", `서버 실제=${srv}`);
  await t.page.unroute(`**/api/exams/${id}/report`);
  await t.saveBtn.click(); await waitStatus(t, "✓ 저장 완료");
  check("E. 재시도 저장 성공 → 서버 반영", (await getDoc(id)).report.text === "네트워크 끊김 글");
  await t.ctx.close();
}

// ── F. 확정: 저장 실패 시 confirm 0회 / 확정 실패 표시 / 재시도 / 응답 불일치 ──
{
  const id = seed();
  const t = await open(id);
  await t.page.route(`**/api/exams/${id}/report`, (r) => r.request().method() === "PUT" ? r.fulfill({ status: 500, json: { message: "저장 오류" } }) : r.continue());
  await t.area.fill("확정 전 저장 실패");
  await t.confirmBtn.click(); await waitStatus(t, "저장 실패");
  check("F. 저장 실패 → confirm 요청 0회", !t.reqs.some((r) => r.startsWith("POST /report/confirm")), t.reqs.join(","));
  await t.page.unroute(`**/api/exams/${id}/report`);
  await t.page.route(`**/api/exams/${id}/report/confirm`, (r) => r.fulfill({ status: 503, json: { message: "확정 오류" } }));
  t.reqs.length = 0;
  await t.confirmBtn.click(); await waitStatus(t, "확정 실패");
  check("F. 확정 실패 → '저장 완료 · 확정 실패' 표시(저장 실패와 구분)", (await t.statusText()) === "저장 완료 · 확정 실패", await t.statusText());
  check("F. 확정 실패 시 PUT 1 → confirm 1", t.reqs.join(",") === "PUT /report,POST /report/confirm", t.reqs.join(","));
  check("F. 확정 실패 시 서버는 저장됨·REPORT 유지", (await getDoc(id)).report.text === "확정 전 저장 실패" && (await getDoc(id)).state === "REPORT");
  await t.page.unroute(`**/api/exams/${id}/report/confirm`);
  t.reqs.length = 0;
  await t.confirmBtn.click();
  await t.page.getByRole("button", { name: "보고서 다시 고치기" }).waitFor({ timeout: 8000 }).catch(() => {});
  check("F. 확정 재시도 → 재저장 없이 confirm 1회, COMPLETE", t.reqs.join(",") === "POST /report/confirm" && (await getDoc(id)).state === "COMPLETE", t.reqs.join(","));
  await t.ctx.close();
}
{
  const id = seed();
  const t = await open(id);
  await t.page.route(`**/api/exams/${id}/report/confirm`, async (r) => {
    const resp = await r.fetch(); const j = await resp.json(); j.state = "REPORT";
    await r.fulfill({ response: resp, json: j });
  });
  await t.area.fill("확정 응답 불일치");
  // [v2 정책 변경] 이전 기대: 응답 불일치 → '저장 완료 · 확정 실패'(실제 서버는 COMPLETE 인데 편집 화면에 갇힘, INFO 로 기록했던 관찰).
  // 변경 근거: ReportSection.js 333-343행 — 확정 응답이 이상하면 getAnalysis 로 실제 상태를 조회해 COMPLETE 면 완료 화면을 보여 준다.
  await t.confirmBtn.click(); await t.page.getByRole("button", { name: "보고서 다시 고치기" }).waitFor({ timeout: 10000 });
  check("F. [v2] 확정 응답 불일치 → 실제 서버 상태 조회 → COMPLETE 라 완료 화면", (await t.area.count()) === 0 && (await getDoc(id)).state === "COMPLETE");
  info("F. 확정 응답 불일치 시 실제 서버 상태", `${(await getDoc(id)).state} (화면도 완료 화면으로 일치)`);
  await t.ctx.close();
}

// ── G. 연타 / 저장 중 확정 / 확정 중 편집 (응답 지연) ──
{
  const id = seed();
  const t = await open(id);
  await t.page.route(`**/api/exams/${id}/report**`, async (r) => { await new Promise((s) => setTimeout(s, 1200)); await r.continue(); });
  await t.area.fill("연타 글");
  await t.saveBtn.dblclick(); await t.saveBtn.click({ force: true }).catch(() => {});
  const confirmDisabledWhileSaving = await t.confirmBtn.isDisabled();
  await t.confirmBtn.click({ force: true, timeout: 1000 }).catch(() => {});
  await waitStatus(t, "✓ 저장 완료");
  check("G. 저장 버튼 연타 → PUT 1회", t.reqs.filter((r) => r.startsWith("PUT")).length === 1, t.reqs.join(","));
  check("G. 저장 중 확정 버튼 비활성·confirm 0회", confirmDisabledWhileSaving && !t.reqs.some((r) => r.includes("confirm")), t.reqs.join(","));
  await t.area.fill("확정 연타 글");
  t.reqs.length = 0;
  await t.confirmBtn.dblclick();
  await t.page.waitForTimeout(200);
  const areaDisabled = await t.area.isDisabled();
  await t.area.fill("확정 중 편집", { force: true, timeout: 1000 }).catch(() => {});
  await t.page.getByRole("button", { name: "보고서 다시 고치기" }).waitFor({ timeout: 10000 }).catch(() => {});
  check("G. 확정 연타 → PUT 1, confirm 1", t.reqs.join(",") === "PUT /report,POST /report/confirm", t.reqs.join(","));
  check("G. 확정 중 입력창 비활성·편집 반영 안 됨", areaDisabled && (await getDoc(id)).report.text === "확정 연타 글", (await getDoc(id)).report.text);
  await t.ctx.close();
}

// ── H. 저장 응답 대기 중 화면 이동 ──
{
  const id = seed();
  const t = await open(id);
  let release; const gate = new Promise((r) => (release = r));
  await t.page.route(`**/api/exams/${id}/report`, async (r) => { if (r.request().method() === "PUT") await gate; await r.continue(); });
  await t.area.fill("처리 중 이동");
  await t.saveBtn.click();
  await t.page.waitForTimeout(300);
  await t.page.getByRole("link", { name: "공지사항" }).click();
  await t.page.waitForTimeout(800);
  const body = await t.toast();
  check("H. 저장 중 링크 클릭 → 이동 차단 + '보고서 처리 중' 알림, 확인창 없음", new URL(t.page.url()).pathname === `/exams/${id}/analysis` && body.includes("보고서 처리 중") && t.dialogs.length === 0, t.dialogs.join("/"));
  release();
  await waitStatus(t, "✓ 저장 완료");
  check("H. 대기 해제 후 저장 완료·서버 반영", (await getDoc(id)).report.text === "처리 중 이동");
  await t.ctx.close();
}
{
  // 확정 중(미저장 없음) 화면 이동: 가드가 없어 이동 가능 → 이동 후 늦은 응답이 에러를 내지 않는지
  const id = seed();
  const t = await open(id);
  const errors = []; t.page.on("pageerror", (e) => errors.push(e.message));
  await t.page.route(`**/api/exams/${id}/report/confirm`, async (r) => { await new Promise((s) => setTimeout(s, 1500)); await r.continue(); });
  await t.confirmBtn.click();
  await t.page.waitForTimeout(200);
  await t.page.getByRole("link", { name: "공지사항" }).click();
  await t.page.waitForURL(/\/notices/, { timeout: 8000 }).catch(() => {});
  await t.page.waitForTimeout(2500);
  check("H. 확정 중(저장본과 같음) 이동 → 확인창 없이 이동, 페이지 오류 없음", t.page.url().includes("/notices") && errors.length === 0 && t.dialogs.length === 0, errors.join("|"));
  info("H. 확정 중 이동 후 서버 상태", (await getDoc(id)).state);
  await t.ctx.close();
}

// ── I. 한계: SPA 뒤로/앞으로, 프로그램 방식 이동 ──
{
  const id = seed();
  const t = await open(id);
  await t.page.getByRole("link", { name: "공지사항" }).click(); await t.page.waitForURL(/\/notices/);
  await t.page.goBack(); await t.area.waitFor();
  await t.area.fill("SPA 앞으로 가기 전 미저장");
  await t.page.goForward(); await t.page.waitForTimeout(1500);
  info("I. (한계) SPA 기록 안에서 앞으로/뒤로 가기", `URL=${new URL(t.page.url()).pathname}, 경고창=${t.dialogs.join("/") || "없음"}, 서버본에 미저장 글 ${(await getDoc(id)).report.text === "SPA 앞으로 가기 전 미저장" ? "있음" : "없음(유실)"}`);
  await t.ctx.close();
}
{
  const id = seed();
  const t = await open(id);
  await t.area.fill("프로그램 이동 전 미저장");
  const hasRouter = await t.page.evaluate(() => typeof window.next?.router?.push === "function");
  if (hasRouter) await t.page.evaluate(() => window.next.router.push("/notices"));
  await t.page.waitForTimeout(1500);
  info("I. (한계) 프로그램 방식 이동 router.push", hasRouter ? `URL=${new URL(t.page.url()).pathname}, 경고창=${t.dialogs.join("/") || "없음"}` : "window.next.router 없음 — 실행 못 함");
  await t.ctx.close();
}

// ── J. 보이지 않는 문자 / 정상 한글 확정 + Word ──
{
  const id = seed();
  const t = await open(id);
  const cases = { "빈 문자열": "", "공백": "    ", "U+200B": "\u200B", "U+200B+공백+U+FEFF": " \u200B \uFEFF ", "NBSP": "\u00A0\u00A0", "U+3164": "\u3164" };
  for (const [k, v] of Object.entries(cases)) {
    await t.area.fill(v);
    const dis = await t.confirmBtn.isDisabled();
    if (k === "U+3164") info("J. (관찰) U+3164 한글 채움 문자만 → 확정 버튼", dis ? "비활성" : "활성(확정 가능)");
    else check(`J. ${k}만 → 확정 버튼 비활성`, dis);
  }
  check("J. 확정 요청 0회", !t.reqs.some((r) => r.includes("confirm")), t.reqs.join(","));
  const body = "수검자의 반응 수는 평균 범위이며, 형태 질 지표는 양호합니다.\n정서 조절은 면담에서 추가 확인이 필요합니다.";
  await t.area.fill(body);
  await t.confirmBtn.click();
  const dl = t.page.getByRole("button", { name: /Word/ }) /* [격리 수정] PR #36: Word 링크→버튼 */;
  await dl.waitFor({ timeout: 10000 });
  const d = await getDoc(id);
  check("J. 정상 한글 보고서 확정 → COMPLETE, 원문 그대로", d.state === "COMPLETE" && d.report.text === body);
  const [download] = await Promise.all([t.page.waitForEvent("download"), dl.click()]);
  const file = path.join(import.meta.dirname, "dl", `issue32_${id}.docx`); fs.mkdirSync(path.dirname(file), { recursive: true });
  await download.saveAs(file);
  const xml = execFileSync("unzip", ["-p", file, "word/document.xml"]).toString();
  check("J. Word 파일에 확정 본문 포함", xml.includes("수검자의 반응 수는 평균 범위이며"));
  check("J. 근거 점수 표·AI 모델·검토 필요 안내 표시", (await t.page.locator("#report aside table tr").count()) > 0 && (await t.page.locator("#report").innerText()).includes("임상심리사 검토 필요") && (await t.page.locator("#report").innerText()).includes("초안 작성:"));
  await t.ctx.close();
}
// 백엔드 직접 호출(프런트 우회) — 공통 방어 확인
for (const [k, v] of Object.entries({ "U+200B": "\u200B", "NBSP": "\u00A0", "U+FEFF": "\uFEFF", "공백": "   " })) {
  const id = seed();
  await call("PUT", `/api/exams/${id}/report`, { text: v });
  const r = await call("POST", `/api/exams/${id}/report/confirm`);
  info(`K. 백엔드 직접: ${k}만 저장 후 확정`, `HTTP ${r.status}`);
}

const checks = results.filter((r) => !r.info);
const failed = checks.filter((r) => !r.ok);
fs.writeFileSync(path.join(import.meta.dirname, "e2e3_v2_result.json"), JSON.stringify(results, null, 2));
console.log(`\n총 ${checks.length}개, 통과 ${checks.length - failed.length}, 실패 ${failed.length}, 정보 ${results.length - checks.length}`);
await browser.close();
