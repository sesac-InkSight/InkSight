// #32 2차 수정 실브라우저 E2E (격리 Spring 18080 + next start 13000, Chrome headless)
// 저장 결과 불확실성 / 확정 결과 복구 / 채움 문자 / target=_top·_parent 이동 보호.
// 장애는 Playwright 네트워크 가로채기로 만든다: 서버에 실제로 보낸 뒤 응답만 끊기(route.fetch → abort),
// 응답 위조(route.fetch → fulfill 수정본), 서버에 보내지 않고 실패(fulfill 500).
import { chromium } from "playwright";
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

const FE = process.env.E2E_FE_URL ?? "http://localhost:13000", API = process.env.E2E_API_URL ?? "http://localhost:18080";
const SEED = path.join(import.meta.dirname, "seed.mjs");
const results = [];
const check = (name, ok, detail = "") => { results.push({ name, ok: !!ok, detail }); console.log(`${ok ? "PASS" : "FAIL"} ${name}${detail ? " — " + detail : ""}`); };
const info = (name, detail) => { results.push({ name, info: true, detail }); console.log(`INFO ${name} — ${detail}`); };
const seed = () => JSON.parse(execFileSync("node", [SEED]).toString()).id;
const getDoc = async (id) => { const r = await fetch(`${API}/api/analysis?examId=${id}`); return r.ok ? r.json() : { status: r.status }; };
const sleep = (ms) => new Promise((s) => setTimeout(s, ms));

const browser = await chromium.launch({ channel: "chrome", headless: true });

async function open(id) {
  const ctx = await browser.newContext();
  const page = await ctx.newPage();
  const reqs = [];
  page.on("request", (r) => {
    const u = r.url();
    if (u.includes(`/api/exams/${id}/report`) && !["GET", "OPTIONS"].includes(r.method())) reqs.push(`${r.method()} ${u.replace(`${API}/api/exams/${id}`, "")}`);
    if (u.includes(`/api/analysis?examId=${id}`) && r.method() === "GET") reqs.push("GET analysis");
  });
  const dialogs = [];
  const t = { ctx, page, reqs, dialogs, dialogMode: "accept" };
  page.on("dialog", async (d) => { dialogs.push(d.type() + ":" + d.message()); if (t.dialogMode === "dismiss") await d.dismiss(); else await d.accept(); });
  await page.goto(`${FE}/exams/${id}/analysis#report`);
  await page.locator("#report textarea").waitFor();
  Object.assign(t, {
    area: page.locator("#report textarea"),
    statusText: async () => (await page.locator("#report [role=status]").count()) ? (await page.locator("#report [role=status]").textContent()).trim() : null,
    saveBtn: page.getByRole("button", { name: /^(보고서 저장|저장 중\.\.\.)$/ }),
    confirmBtn: page.getByRole("button", { name: /^(보고서 확정|확정 중\.\.\.|확정 상태 확인|확인 중\.\.\.)$/ }),
    restoreBtn: page.getByRole("button", { name: "AI 초안으로 되돌리기" }),
    body: async () => page.locator("body").innerText(),
    posts: () => reqs.filter((r) => r === "POST /report/confirm").length,
    puts: () => reqs.filter((r) => r === "PUT /report").length,
    gets: () => reqs.filter((r) => r === "GET analysis").length,
  });
  return t;
}
const waitStatus = (t, s) => t.page.waitForFunction((s) => document.querySelector("#report [role=status]")?.textContent.includes(s), s, { timeout: 10000 });
const waitDone = (t) => t.page.getByRole("button", { name: "보고서 다시 고치기" }).waitFor({ timeout: 10000 });
const close = (t) => t.ctx.close();
const R_PUT = (id) => `${API}/api/exams/${id}/report`;
const R_CONFIRM = (id) => `${API}/api/exams/${id}/report/confirm`;
const R_GET = (id) => `${API}/api/analysis?examId=${id}`;
// 서버에는 보내고 응답만 잃어버림
const commitThenDrop = (method) => async (r) => { if (r.request().method() !== method) return r.continue(); await r.fetch(); await r.abort("failed"); };
// 서버에 보내고 응답 본문만 위조
const commitThenForge = (method, fn) => async (r) => { if (r.request().method() !== method) return r.continue(); const res = await r.fetch(); const j = await res.json(); await r.fulfill({ response: res, json: fn(j) }); };
const tryReload = async (t) => { t.dialogMode = "dismiss"; const n = t.dialogs.length; await t.page.reload({ timeout: 3000 }).catch(() => {}); await sleep(300); t.dialogMode = "accept"; return t.dialogs.slice(n); };

// ───────── A. 저장 결과 불확실성 ─────────
{
  const id = seed(); const t = await open(id);
  const original = await t.area.inputValue();
  await t.page.route(R_PUT(id), commitThenDrop("PUT"));
  await t.area.fill("응답 유실된 저장본");
  await t.saveBtn.click(); await waitStatus(t, "저장 실패");
  check("A1. 서버 저장 후 응답 유실 → '저장 실패', 작성 내용 유지", (await t.area.inputValue()) === "응답 유실된 저장본");
  check("A1. 실제 서버에는 저장됨(불확실 상황 재현)", (await getDoc(id)).report.text === "응답 유실된 저장본");
  await t.area.fill(original);
  const st = await t.statusText();
  check("A2. 기존 내용으로 되돌려도 '저장 완료'로 표시 안 함", st === "저장 결과 확인 필요 · 다시 저장", st);
  check("A2. 되돌린 뒤 저장 버튼 활성(수동 저장 가능)", await t.saveBtn.isEnabled());
  const d = await tryReload(t);
  check("A3. 불확실 상태에서 새로고침 → beforeunload 경고", d.some((x) => x.startsWith("beforeunload")), d.join("/"));
  t.dialogMode = "dismiss";
  await t.page.getByRole("link", { name: "공지사항" }).click(); await sleep(400);
  check("A3. 불확실 상태에서 내부 링크 → 확인창, 취소 시 이동 안 함", t.dialogs.some((x) => x.startsWith("confirm:저장하지 않은")) && new URL(t.page.url()).pathname === `/exams/${id}/analysis`);
  t.dialogMode = "accept";
  await t.page.unroute(R_PUT(id));
  await t.saveBtn.click(); await waitStatus(t, "✓ 저장 완료");
  const srv = (await getDoc(id)).report.text;
  check("A4. 재저장 성공 → 서버·화면 일치", srv === original && (await t.area.inputValue()) === srv);
  check("A4. 재저장 후 저장 버튼 비활성", await t.saveBtn.isDisabled());
  const d2 = await tryReload(t);
  check("A4. 재저장 후 새로고침 경고 없음", !d2.some((x) => x.startsWith("beforeunload")), d2.join("/") || "없음");
  await close(t);
}
{
  const id = seed(); const t = await open(id);
  await t.page.route(R_PUT(id), commitThenForge("PUT", (j) => ({ ...j, report: { ...j.report, text: j.report.text + " (변조)" } })));
  await t.area.fill("응답 내용 불일치 글");
  await t.saveBtn.click(); await waitStatus(t, "저장 실패");
  check("A5. 저장 응답 내용 불일치 → 저장 실패 처리, 완료 화면 아님", (await t.statusText()) === "저장 실패" && (await t.area.inputValue()) === "응답 내용 불일치 글");
  await t.page.unroute(R_PUT(id));
  await t.page.route(R_PUT(id), (r) => r.request().method() === "PUT" ? r.fulfill({ status: 500, json: { message: "저장 오류" } }) : r.continue());
  const before = t.reqs.length;
  await t.confirmBtn.click(); await sleep(800);
  const seq = t.reqs.slice(before).filter((r) => r !== "GET analysis");
  check("A6. 저장 실패 상태에서 확정 → 저장(PUT) 먼저, 실패하면 확정 POST 없음", JSON.stringify(seq) === JSON.stringify(["PUT /report"]), seq.join(","));
  await t.page.unroute(R_PUT(id));
  const b2 = t.reqs.length;
  await t.confirmBtn.click(); await waitDone(t);
  const seq2 = t.reqs.slice(b2).filter((r) => r !== "GET analysis");
  check("A6. 재시도 → PUT 후 POST confirm 순서, COMPLETE", JSON.stringify(seq2) === JSON.stringify(["PUT /report", "POST /report/confirm"]) && (await getDoc(id)).state === "COMPLETE", seq2.join(","));
  check("A6. 확정본 = 화면에 쓴 글", (await getDoc(id)).report.text === "응답 내용 불일치 글");
  await close(t);
}

// ───────── B. 확정 결과 복구 ─────────
{
  const id = seed(); const t = await open(id);
  await t.area.fill("확정 응답 유실 글"); await t.saveBtn.click(); await waitStatus(t, "✓ 저장 완료");
  await t.page.route(R_CONFIRM(id), commitThenDrop("POST"));
  const g0 = t.gets();
  await t.confirmBtn.click(); await waitDone(t);
  check("B1. 확정 응답 오류 → getAnalysis 호출", t.gets() - g0 === 1, `GET ${t.gets() - g0}회`);
  check("B2. 서버 실제 COMPLETE → 정상 완료 화면 + Word 링크", (await getDoc(id)).state === "COMPLETE" && (await t.page.getByRole("button", { name: /Word/ }) /* [격리 수정] PR #36: Word 링크→버튼 */.count()) === 1);
  check("B2. '확정된 것을 확인했습니다' 알림", (await t.body()).includes("보고서가 확정된 것을 확인했습니다."));
  check("B2. 확정 POST 1회", t.posts() === 1);
  await close(t);
}
{
  const id = seed(); const t = await open(id);
  await t.area.fill("확정 서버 실패 글");
  await t.page.route(R_CONFIRM(id), (r) => r.fulfill({ status: 503, json: { message: "확정 오류" } }));
  await t.confirmBtn.click(); await waitStatus(t, "확정 실패");
  check("B3. 서버 실제 REPORT → '저장 완료 · 확정 실패' + 버튼 '보고서 확정'", (await t.statusText()) === "저장 완료 · 확정 실패" && (await t.confirmBtn.textContent()) === "보고서 확정");
  check("B3. 실패 안내 문구", (await t.body()).includes("보고서 내용은 저장되었지만 확정하지 못했습니다."));
  check("B3. 서버 상태 REPORT·내용 저장됨", (await getDoc(id)).state === "REPORT" && (await getDoc(id)).report.text === "확정 서버 실패 글");
  await t.page.unroute(R_CONFIRM(id));
  await t.confirmBtn.click(); await waitDone(t);
  check("B3. 재시도 → COMPLETE, PUT 1회·POST 2회", (await getDoc(id)).state === "COMPLETE" && t.puts() === 1 && t.posts() === 2, `PUT ${t.puts()} POST ${t.posts()}`);
  await close(t);
}
// B4~B8: 확정 응답 유실 + 상태 조회도 실패 → 불확실
for (const committed of [true, false]) {
  const tag = committed ? "서버 확정됨" : "서버 미확정";
  const id = seed(); const t = await open(id);
  await t.area.fill(`불확실 글 ${tag}`);
  await t.page.route(R_CONFIRM(id), committed ? commitThenDrop("POST") : (r) => r.abort("failed"));
  await t.page.route(R_GET(id), (r) => r.abort("failed"));
  await t.confirmBtn.click(); await waitStatus(t, "확정 결과 확인 필요");
  check(`B4[${tag}] 조회도 실패 → '확정 결과 확인 필요', 버튼 '확정 상태 확인'`, (await t.confirmBtn.textContent()) === "확정 상태 확인");
  check(`B4[${tag}] 편집·저장·초안 복원 차단`, (await t.area.isDisabled()) && (await t.saveBtn.isDisabled()) && (await t.restoreBtn.isDisabled()));
  await t.area.evaluate((el) => { el.focus(); }); await t.page.keyboard.type("XYZ");
  check(`B4[${tag}] 키보드 입력도 반영 안 됨`, (await t.area.inputValue()) === `불확실 글 ${tag}`);
  const d = await tryReload(t);
  check(`B5[${tag}] 불확실 상태 새로고침 경고`, d.some((x) => x.startsWith("beforeunload")), d.join("/"));
  t.dialogMode = "dismiss";
  const n = t.dialogs.length;
  await t.page.getByRole("link", { name: "내담자 리스트" }).click(); await sleep(400);
  check(`B5[${tag}] 내부 링크 → '확정 결과가 확인되지 않았습니다' 확인창, 취소 시 머묾`, t.dialogs.slice(n).some((x) => x.includes("확정 결과가 확인되지 않았습니다")) && new URL(t.page.url()).pathname === `/exams/${id}/analysis`);
  t.dialogMode = "accept";
  const p0 = t.posts(), u0 = t.puts();
  await t.confirmBtn.click(); await sleep(800);
  check(`B6[${tag}] '확정 상태 확인' 재실패 → 불확실 유지, POST·PUT 추가 0`, (await t.statusText()) === "확정 결과 확인 필요" && t.posts() === p0 && t.puts() === u0);
  // 조회 응답 위조(내용 불일치) → 불확실 유지
  await t.page.unroute(R_GET(id));
  await t.page.route(R_GET(id), async (r) => { const res = await r.fetch(); const j = await res.json(); await r.fulfill({ response: res, json: { ...j, report: { ...j.report, text: "다른 내용" } } }); });
  await t.confirmBtn.click(); await sleep(800);
  check(`B7[${tag}] 조회 응답 내용 불일치 → 불확실 유지, POST 0`, (await t.statusText()) === "확정 결과 확인 필요" && t.posts() === p0);
  await t.page.unroute(R_GET(id));
  await t.page.route(R_GET(id), async (r) => { const res = await r.fetch(); const j = await res.json(); await r.fulfill({ response: res, json: { ...j, id: 999999 } }); });
  await t.confirmBtn.click(); await sleep(800);
  check(`B7[${tag}] 조회 응답 ID 불일치 → 불확실 유지`, (await t.statusText()) === "확정 결과 확인 필요" && t.posts() === p0);
  await t.page.unroute(R_GET(id));
  // 처리 중 연타·이동
  await t.page.route(R_GET(id), async (r) => { await sleep(1500); await r.continue(); });
  const g0 = t.gets();
  await t.confirmBtn.click();
  await t.page.waitForFunction(() => [...document.querySelectorAll("button")].some((b) => b.textContent === "확인 중..."), null, { timeout: 3000 });
  for (let i = 0; i < 4; i++) await t.confirmBtn.click({ force: true }).catch(() => {});
  const n2 = t.dialogs.length;
  await t.page.getByRole("link", { name: "공지사항" }).click(); await sleep(200);
  check(`B8[${tag}] 확인 중 링크 이동 차단 + '처리 중' 알림, 확인창 없음`, new URL(t.page.url()).pathname === `/exams/${id}/analysis` && t.dialogs.length === n2 && (await t.body()).includes("보고서 처리 중입니다"));
  if (committed) {
    await waitDone(t);
    check(`B9[${tag}] 조회 재시도 성공 → 정상 완료 화면, 조회 1회, POST 추가 0`, t.gets() - g0 === 1 && t.posts() === p0 && (await getDoc(id)).state === "COMPLETE", `GET ${t.gets() - g0} POST ${t.posts()}`);
    check(`B9[${tag}] 완료 확인 알림`, (await t.body()).includes("보고서가 확정된 것을 확인했습니다."));
  } else {
    await waitStatus(t, "확정 실패");
    check(`B9[${tag}] 조회 재시도 → 서버 REPORT → 확정 실패 + 편집 재개, 조회 1회, POST 추가 0`, t.gets() - g0 === 1 && t.posts() === p0 && (await t.area.isEnabled()) && (await t.confirmBtn.textContent()) === "보고서 확정");
    check(`B9[${tag}] '아직 확정되지 않았습니다' 안내`, (await t.body()).includes("보고서가 아직 확정되지 않았습니다. 다시 확정해 주세요."));
    await t.page.unroute(R_GET(id));
    await t.page.unroute(R_CONFIRM(id));
    await t.confirmBtn.click(); await waitDone(t);
    check(`B9[${tag}] 다시 확정 → COMPLETE, 확정 본문 일치`, (await getDoc(id)).state === "COMPLETE" && (await getDoc(id)).report.text === `불확실 글 ${tag}`);
  }
  // 완료 후 다시 고치기 → 정상 편집
  await t.page.unroute(R_GET(id)).catch(() => {});
  await t.page.getByRole("button", { name: "보고서 다시 고치기" }).click();
  await waitStatus(t, "✓ 저장 완료");
  check(`B10[${tag}] 복구 후 다시 고치기 → 편집 가능, 불확실 상태 잔존 없음`, (await t.area.isEnabled()) && (await t.confirmBtn.textContent()) === "보고서 확정");
  await close(t);
}

// ───────── C. 보이지 않는 문자 ─────────
{
  const id = seed(); const t = await open(id);
  for (const [k, v] of [["U+3164", "\u3164"], ["U+115F", "\u115F"], ["U+1160", "\u1160"], ["U+2800", "\u2800"], ["U+FFA0", "\uFFA0"], ["혼합(채움+공백+ZWSP+NBSP+제어)", " \u3164\n\u2800\u200B\u00A0\uFFA0\u0001"]]) {
    await t.area.fill(v);
    check(`C1. ${k}만 → 확정 버튼 비활성`, await t.confirmBtn.isDisabled());
  }
  for (const [k, v] of [["공백", "   "], ["U+200B", "\u200B"], ["줄바꿈", "\n\n"]]) {
    await t.area.fill(v);
    check(`C2. 기존 검증 유지: ${k}만 → 비활성`, await t.confirmBtn.isDisabled());
  }
  for (const [k, v] of [["호환 자모 ㄱ", "\u3131"], ["첫가끝 가", "\u1100\u1161"], ["채움+한글", "\u3164수검자"]]) {
    await t.area.fill(v);
    check(`C3. 보이는 글자(${k}) → 활성(과잉 차단 없음)`, await t.confirmBtn.isEnabled());
  }
  check("C. 비활성 상태들에서 확정 POST 0", t.posts() === 0);
  const body = "수검자는 전체 반응에서 형태 질이 양호하며,\n대인 관계 지표는 평균 범위입니다.";
  await t.area.fill(body);
  await t.confirmBtn.click(); await waitDone(t);
  const doc = await getDoc(id);
  check("C4. 정상 한글 보고서 확정 → COMPLETE, 원문 그대로", doc.state === "COMPLETE" && doc.report.text === body);
  const dl = await fetch(`${API}/api/exams/${id}/report.docx`);
  check("C4. 확정 후 Word 다운로드 200", dl.status === 200, `${dl.status} ${dl.headers.get("content-type")}`);
  await close(t);
}

// ───────── D. 이동 보호(target) ─────────
const inject = (t, href, target) => t.page.evaluate(([h, tg]) => {
  document.getElementById("__t")?.remove();
  const a = document.createElement("a"); a.id = "__t"; a.href = h; if (tg) a.target = tg; a.textContent = "주입 링크";
  document.querySelector("#report").prepend(a);
}, [href, target]);
for (const target of ["_top", "_parent"]) {
  const id = seed(); const t = await open(id);
  await t.area.fill(`미저장 ${target}`);
  await inject(t, "/notices", target);
  t.dialogMode = "dismiss";
  let n = t.dialogs.length;
  await t.page.locator("#__t").click(); await sleep(500);
  check(`D1. target="${target}" 링크: 미저장이면 확인창, 취소 → 이동 안 함·내용 유지`, t.dialogs.slice(n).some((x) => x.startsWith("confirm:저장하지 않은")) && new URL(t.page.url()).pathname === `/exams/${id}/analysis` && (await t.area.inputValue()) === `미저장 ${target}`);
  t.dialogMode = "accept";
  n = t.dialogs.length;
  await Promise.all([t.page.waitForURL("**/notices", { timeout: 10000 }), t.page.locator("#__t").click()]);
  check(`D1. target="${target}" 링크: 승인 → /notices 이동`, new URL(t.page.url()).pathname === "/notices", t.dialogs.slice(n).join("/"));
  await close(t);
}
{
  const id = seed(); const t = await open(id);
  await t.area.fill("미저장 일반");
  // _blank: 새 탭, 확인창 없음
  await inject(t, "/notices", "_blank");
  let n = t.dialogs.length;
  const [popup] = await Promise.all([t.ctx.waitForEvent("page", { timeout: 5000 }), t.page.locator("#__t").click()]);
  await sleep(300);
  check("D2. target=_blank → 새 탭, 확인창 없음, 원래 탭 유지", t.dialogs.length === n && new URL(t.page.url()).pathname === `/exams/${id}/analysis`, popup.url());
  await popup.close();
  // 같은 페이지 해시(_top) → 확인창 없음
  await inject(t, `/exams/${id}/analysis#summary`, "_top");
  n = t.dialogs.length;
  await t.page.locator("#__t").click(); await sleep(400);
  check("D3. 같은 페이지 해시 링크(_top) → 확인창 없음, 내용 유지", t.dialogs.length === n && (await t.area.inputValue()) === "미저장 일반");
  // Ctrl+클릭 _top → 새 탭, 확인창 없음
  await inject(t, "/notices", "_top");
  n = t.dialogs.length;
  const [p2] = await Promise.all([t.ctx.waitForEvent("page", { timeout: 5000 }), t.page.locator("#__t").click({ modifiers: ["Control"] })]);
  await sleep(300);
  check("D4. _top 링크 Ctrl+클릭 → 새 탭, 확인창 없음", t.dialogs.length === n && new URL(t.page.url()).pathname === `/exams/${id}/analysis`);
  await p2.close();
  // 일반 내부 링크(Next Link) 회귀
  t.dialogMode = "dismiss"; n = t.dialogs.length;
  await t.page.getByRole("link", { name: "비밀번호 변경" }).click(); await sleep(400); // [격리 수정] PR #39: 로그인 시 '관리자' 링크 숨김
  check("D5. 기존 일반 링크(비밀번호 변경, 이전: 관리자) 확인창 유지, 취소 시 머묾", t.dialogs.length === n + 1 && new URL(t.page.url()).pathname === `/exams/${id}/analysis`);
  t.dialogMode = "accept";
  await t.saveBtn.click(); await waitStatus(t, "✓ 저장 완료");
  await inject(t, "/notices", "_top");
  n = t.dialogs.length;
  await Promise.all([t.page.waitForURL("**/notices", { timeout: 10000 }), t.page.locator("#__t").click()]);
  check("D6. 저장 완료 후 _top 링크 → 확인창 없이 이동", t.dialogs.length === n);
  await close(t);
}
{
  // 확정 결과 불확실 상태에서 _top/_parent
  const id = seed(); const t = await open(id);
  await t.page.route(R_CONFIRM(id), commitThenDrop("POST"));
  await t.page.route(R_GET(id), (r) => r.abort("failed"));
  await t.confirmBtn.click(); await waitStatus(t, "확정 결과 확인 필요");
  for (const target of ["_top", "_parent"]) {
    await inject(t, "/notices", target);
    t.dialogMode = "dismiss"; const n = t.dialogs.length;
    await t.page.locator("#__t").click(); await sleep(400);
    check(`D7. 확정 불확실 + target=${target} → 확정 불확실 문구 확인창, 취소 시 머묾`, t.dialogs.slice(n).some((x) => x.includes("확정 결과가 확인되지 않았습니다")) && new URL(t.page.url()).pathname === `/exams/${id}/analysis`);
  }
  t.dialogMode = "accept";
  check("D7. (수정 없이 바로 확정) PUT 0, POST 1", t.puts() === 0 && t.posts() === 1);
  await close(t);
}

await browser.close();
const pass = results.filter((r) => r.ok === true).length, fail = results.filter((r) => r.ok === false).length;
console.log(`\n합계: PASS ${pass} / FAIL ${fail} / INFO ${results.filter((r) => r.info).length}`);
fs.writeFileSync(path.join(import.meta.dirname, "e2e4_result.json"), JSON.stringify(results, null, 2));
process.exit(fail ? 1 : 0);
