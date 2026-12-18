import { chromium } from "playwright";
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

const FE = process.env.E2E_FE_URL ?? "http://localhost:13000", API = process.env.E2E_API_URL ?? "http://localhost:18080";
const results = [];
const check = (name, ok, detail = "") => { results.push({ name, ok }); console.log(`${ok ? "PASS" : "FAIL"} ${name}${detail ? " — " + detail : ""}`); };
const info = (name, detail) => console.log(`INFO ${name} — ${detail}`);
const seed = () => JSON.parse(execFileSync("node", [path.join(import.meta.dirname, "seed.mjs")]).toString()).id;
const getDoc = async (id) => { const r = await fetch(`${API}/api/analysis?examId=${id}`); return r.ok ? r.json() : { status: r.status }; };
const call = async (m, p, body) => { const r = await fetch(API + p, { method: m, headers: body ? { "Content-Type": "application/json" } : {}, body: body ? JSON.stringify(body) : undefined }); return r.status; };

const browser = await chromium.launch({ channel: "chrome", headless: true });
const DL = path.join(import.meta.dirname, "dl"); fs.mkdirSync(DL, { recursive: true });

async function open(id, hash = "report") {
  const ctx = await browser.newContext({ acceptDownloads: true });
  const page = await ctx.newPage();
  const reqs = [];
  page.on("request", (r) => { if (r.url().includes(`/api/exams/${id}/`) && !["GET", "OPTIONS"].includes(r.method())) reqs.push(`${r.method()} ${r.url().replace(`${API}/api/exams/${id}`, "")}`); });
  const dialogs = [];
  page.on("dialog", async (d) => { dialogs.push(d.type() + ":" + d.message().slice(0, 30)); await d.accept(); });
  await page.goto(`${FE}/exams/${id}/analysis#${hash}`);
  await page.locator("#report textarea").waitFor();
  return { ctx, page, reqs, dialogs, area: page.locator("#report textarea"),
    status: page.locator("[role=status]").filter({ hasText: /저장 완료|미저장|저장 중|저장 실패|확정 처리 중/ }).first(),
    saveBtn: page.getByRole("button", { name: /^(보고서 저장|저장 중\.\.\.)$/ }),
    confirmBtn: page.getByRole("button", { name: /^(보고서 확정|확정 중\.\.\.)$/ }) };
}

// ---------- 6. 확정 후 Word 다운로드 ----------
{
  const id = seed();
  const t = await open(id);
  await t.area.fill("다운로드 확정 본문 E2E");
  await t.confirmBtn.click();
  await t.page.getByRole("button", { name: /Word/ }) /* [격리 수정] PR #36: Word 링크→버튼 */.waitFor();
  const [dl] = await Promise.all([t.page.waitForEvent("download"), t.page.getByRole("button", { name: /Word/ }) /* [격리 수정] PR #36: Word 링크→버튼 */.click()]);
  const file = path.join(DL, `exam${id}.docx`);
  await dl.saveAs(file);
  const buf = fs.readFileSync(file);
  check("6. 확정 후 Word 다운로드 이벤트 발생", true, dl.suggestedFilename());
  check("6. 파일명에 단계 접미사 없음(작성 완료)", !/_보고서|_작성/.test(dl.suggestedFilename()) && dl.suggestedFilename().endsWith(".docx"), dl.suggestedFilename());
  check("6. 유효한 docx(zip) 형식", buf.length > 1000 && buf[0] === 0x50 && buf[1] === 0x4b, `${buf.length} bytes`);
  const xml = execFileSync("unzip", ["-p", file, "word/document.xml"]).toString();
  check("6. 문서에 확정한 보고서 글 포함", xml.includes("다운로드 확정 본문 E2E"));
  check("6. '(확정 전)' 표시 없음", !xml.includes("확정 전"));
  check("6. 다운로드 후 페이지 그대로(이동 없음)", t.page.url().includes("/analysis"));
  await t.ctx.close();
}

// ---------- 5. 서버측 빈 보고서 확정 차단 ----------
{
  const id = seed();
  check("5. 서버: 공백만 저장 후 확정 → 400", (await call("PUT", `/api/exams/${id}/report`, { text: "  \n\t" })) === 200 && (await call("POST", `/api/exams/${id}/report/confirm`)) === 400);
  check("5. 서버: 빈 문자열 저장 후 확정 → 400", (await call("PUT", `/api/exams/${id}/report`, { text: "" })) === 200 && (await call("POST", `/api/exams/${id}/report/confirm`)) === 400);
  await call("PUT", `/api/exams/${id}/report`, { text: "\u200b" });
  info("5. 서버: U+200B(폭 없는 공백)만 있는 보고서 확정", `status=${await call("POST", `/api/exams/${id}/report/confirm`)}`);
}

// ---------- 4. 확정 버튼 연타(실제 브라우저) ----------
{
  const id = seed();
  const t = await open(id);
  await t.area.fill("연타 확정 글");
  await t.confirmBtn.click({ clickCount: 3 }).catch(() => {});
  await t.confirmBtn.click({ force: true, timeout: 500 }).catch(() => {});
  await t.page.waitForTimeout(1500);
  check("4. 확정 연타 → PUT 1, confirm 1", JSON.stringify(t.reqs) === JSON.stringify(["PUT /report", "POST /report/confirm"]), t.reqs.join(", "));
  await t.ctx.close();
}

// ---------- 11. 이동 시 미저장 글 ----------
async function navCase(name, act) {
  const id = seed();
  const t = await open(id);
  const before = (await getDoc(id)).report.text;
  await t.area.fill(`이동 전 미저장 ${name}`);
  await act(t, id);
  await t.page.waitForTimeout(1500);
  const after = await getDoc(id);
  const lost = after.report.text === before && !t.page.url().includes("/analysis");
  info(`11. ${name}`, `URL=${new URL(t.page.url()).pathname}${new URL(t.page.url()).hash}, 경고창=${t.dialogs.length ? t.dialogs.join("/") : "없음"}, 저장요청=${t.reqs.length}, 서버에 미저장 글 ${lost ? "없음(유실)" : "있음"}`);
  return { t, id, lost };
}
{
  // 뒤로 가기: 기록 화면 → (클라이언트 이동) 분석 화면 → 뒤로
  const id = seed();
  const ctx = await browser.newContext(); const page = await ctx.newPage();
  const dialogs = []; page.on("dialog", async (d) => { dialogs.push(d.type()); await d.accept(); });
  await page.goto(`${FE}/exams/${id}/record`);
  await page.getByRole("navigation", { name: "검사 진행 단계" }).getByRole("link", { name: /보고서 작성/ }).click(); await page.waitForURL(/analysis/);
  await page.locator("#report textarea").waitFor();
  await page.locator("#report textarea").fill("뒤로 가기 전 미저장 글");
  await page.goBack();
  await page.waitForTimeout(1500);
  const lost = (await getDoc(id)).report.text !== "뒤로 가기 전 미저장 글";
  check("11. 브라우저 뒤로 가기 시 경고 또는 보존", dialogs.length > 0 || !lost, `URL=${new URL(page.url()).pathname}, 경고창=${dialogs.join("/") || "없음"}, 유실=${lost}`);
  await page.goForward(); await page.locator("#report textarea").waitFor();
  info("11. 앞으로 가기로 돌아온 화면", `textarea="${(await page.locator("#report textarea").inputValue()).slice(0, 20)}"`);
  await ctx.close();
}
{
  // 새로 들어온 탭에서 바로 뒤로(문서 간 이동) → beforeunload 경로
  const id = seed();
  const ctx = await browser.newContext(); const page = await ctx.newPage();
  const dialogs = []; page.on("dialog", async (d) => { dialogs.push(d.type()); await d.dismiss(); });
  await page.goto(`${FE}/`);
  await page.goto(`${FE}/exams/${id}/analysis#report`);
  await page.locator("#report textarea").waitFor();
  await page.locator("#report textarea").click(); await page.keyboard.type("x");
  await page.goBack().catch(() => {});
  await page.waitForTimeout(1000);
  info("11. 전체 새로고침으로 들어온 뒤 뒤로 가기(문서 간)", `경고창=${dialogs.join("/") || "없음"}, URL=${new URL(page.url()).pathname}`);
  await ctx.close();
}
for (const [name, fn] of [
  ["TopBar 내담자 리스트", (t) => t.page.getByRole("link", { name: "내담자 리스트" }).first().click()],
  ["TopBar 공지사항", (t) => t.page.getByRole("link", { name: "공지사항" }).first().click()],
  ["단계 막대 ① 검사 기록", (t) => t.page.getByRole("navigation", { name: "검사 진행 단계" }).getByRole("link", { name: /검사 기록/ }).click()],
  ["단계 막대 ‹ 이전 단계(같은 화면 구역 이동)", (t) => t.page.getByRole("link", { name: "‹ 이전 단계" }).click()],
  ["단계 막대 부호 검토(같은 화면)", (t) => t.page.getByRole("navigation", { name: "검사 진행 단계" }).getByRole("link", { name: /부호 검토/ }).click()],
]) {
  const r = await navCase(name, fn);
  const samePage = r.t.page.url().includes("/analysis");
  if (samePage) check(`11. ${name}: 같은 화면이면 입력 글 유지`, (await r.t.area.inputValue()).startsWith("이동 전 미저장"));
  else check(`11. ${name}: 다른 화면 이동 시 경고 또는 보존`, r.t.dialogs.length > 0 || !r.lost);
  await r.t.ctx.close();
}

// ---------- 7·9. 구조적 요약 복귀/재확정 + 부호 복귀/재확정(UI 회귀) ----------
{
  const id = seed();
  const t = await open(id, "summary");
  const draft = (await getDoc(id)).report.aiDraft;
  await t.area.fill("요약 복귀 전 미저장 글");
  await t.page.getByRole("button", { name: "점수 다시 고치기" }).click();
  await t.page.getByRole("button", { name: "점수 확정" }).waitFor();
  const s1 = await getDoc(id);
  check("7. 점수 다시 고치기: 확인창 표시 후 SUMMARY", t.dialogs.some((d) => d.includes("점수를 다시")) && s1.state === "SUMMARY", t.dialogs.join("/"));
  check("7. 복귀 시 보고서 PUT 없음(미저장 글 폐기)", !t.reqs.includes("PUT /report"), t.reqs.join(", "));
  check("7. SUMMARY 에서 보고서 구역 잠금", (await t.page.locator("#report textarea").count()) === 0);
  await t.page.getByRole("button", { name: "점수 확정" }).click();
  await t.area.waitFor();
  const s2 = await getDoc(id);
  check("1/7. 같은 AI 초안으로 재생성 → 편집기 초기화(초안 표시)", s2.report.aiDraft === draft && (await t.area.inputValue()) === s2.report.text, `draft동일=${s2.report.aiDraft === draft}`);
  check("1/7. 재생성 후 저장 완료 표시·저장 버튼 비활성", (await t.status.textContent()).includes("✓ 저장 완료") && (await t.saveBtn.isDisabled()));
  // 동시: 저장 요청과 요약 복귀가 같은 화면에서 겹치지 않는지(버튼 잠금)
  await t.area.fill("겹침 테스트");
  await t.page.route(`**/api/exams/${id}/report`, async (route) => { await new Promise((r) => setTimeout(r, 1500)); await route.continue(); });
  await t.saveBtn.click();
  const reopenDisabled = await t.page.getByRole("button", { name: "점수 다시 고치기" }).isDisabled();
  check("7. 보고서 저장 중엔 '점수 다시 고치기' 비활성", reopenDisabled);
  await t.page.waitForTimeout(2500);
  await t.page.unroute(`**/api/exams/${id}/report`);
  // 9. 부호 다시 고치기 → 부호 확정 → 점수 확정 → 보고서
  await t.page.locator("#coding").getByRole("button").filter({ hasText: /펼치|보기/ }).first().click(); await t.page.getByRole("button", { name: "부호 다시 고치기" }).click();
  await t.page.getByRole("button", { name: "부호 확정" }).waitFor();
  check("9. 부호 다시 고치기 → ENCODING", (await getDoc(id)).state === "ENCODING");
  await t.page.getByRole("button", { name: "부호 확정" }).click();
  await t.page.getByRole("button", { name: "점수 확정" }).waitFor();
  const s3 = await getDoc(id);
  check("9. 부호 확정 → SUMMARY + 요약 계산됨", s3.state === "SUMMARY" && s3.summary && Object.keys(s3.summary.values || {}).length > 0, `values=${Object.keys(s3.summary?.values || {}).length}`);
  await t.page.getByRole("button", { name: "점수 확정" }).click();
  await t.area.waitFor();
  check("9. 점수 확정 → REPORT, 초안 표시", (await getDoc(id)).state === "REPORT" && (await t.area.inputValue()).length > 0);
  check("9. 흐름 중 오류 알림 없음", (await t.page.getByText(/못했습니다|오류/).count()) === 0);
  await t.ctx.close();
}

// ---------- 8. 다른 탭 ----------
{
  const id = seed();
  const a = await open(id), b = await open(id);
  await b.area.fill("B 탭 저장본"); await b.saveBtn.click(); await b.page.waitForTimeout(800);
  await a.area.fill("A 탭 늦은 저장"); await a.saveBtn.click(); await a.page.waitForTimeout(800);
  const d1 = await getDoc(id);
  check("8. 두 탭 저장: 나중 저장이 경고 없이 덮어씀(충돌 감지 없음)", d1.report.text === "A 탭 늦은 저장" && (await a.page.getByText(/충돌|다른 탭|다른 곳/).count()) === 0, `서버="${d1.report.text}"`);
  // B 가 요약 복귀+재확정(새 초안) 후 A 의 옛 화면에서 저장
  await call("POST", `/api/exams/${id}/summary/reopen`); await call("POST", `/api/exams/${id}/summary/confirm`);
  await a.area.fill("A 탭 옛 점수 기준 글"); await a.saveBtn.click(); await a.page.waitForTimeout(800);
  const d2 = await getDoc(id);
  info("8. 다른 탭에서 초안 재생성 후 옛 탭 저장", `PUT결과 서버="${d2.report.text}", A 표시="${await a.status.textContent()}"`);
  // B 가 확정한 뒤 A 에서 저장
  await call("POST", `/api/exams/${id}/report/confirm`);
  await a.area.fill("A 탭 확정 후 저장 시도"); await a.saveBtn.click(); await a.page.waitForTimeout(800);
  const d3 = await getDoc(id);
  check("8. 다른 탭 확정 후 저장 → 거절, 확정본 유지", d3.state === "COMPLETE" && d3.report.text !== "A 탭 확정 후 저장 시도", `A 표시="${await a.status.textContent()}", 알림=${await a.page.getByText("보고서를 저장하지 못했습니다").count()}`);
  await a.ctx.close(); await b.ctx.close();
}
{
  // 동시 저장(두 탭이 같은 순간 저장) — 파일 손상 여부
  const id = seed();
  let broken = -1;
  for (let i = 0; i < 100 && broken < 0; i++) {
    await Promise.all([call("PUT", `/api/exams/${id}/report`, { text: `A${i}` }), call("PUT", `/api/exams/${id}/report`, { text: `B${i}` })]);
    if ((await getDoc(id)).status) broken = i;
  }
  info("8. 같은 검사 동시 PUT 100회", broken < 0 ? "손상 없음" : `${broken + 1}회째에 검사 조회 ${(await getDoc(id)).status} (파일 손상)`);
  const id2 = seed(); let broken2 = -1;
  for (let i = 0; i < 50 && broken2 < 0; i++) {
    await Promise.all([call("PUT", `/api/exams/${id2}/report`, { text: `T${i}` }), call("POST", `/api/exams/${id2}/summary/reopen`)]);
    if ((await getDoc(id2)).status) { broken2 = i; break; }
    await call("POST", `/api/exams/${id2}/summary/confirm`);
  }
  info("7/8. 저장 PUT + 요약 복귀 동시 50회", broken2 < 0 ? "손상 없음" : `${broken2 + 1}회째 손상(조회 ${(await getDoc(id2)).status})`);
}

const failed = results.filter((r) => !r.ok);
console.log(`\n총 ${results.length}개, 통과 ${results.length - failed.length}, 실패 ${failed.length}`);
await browser.close();
