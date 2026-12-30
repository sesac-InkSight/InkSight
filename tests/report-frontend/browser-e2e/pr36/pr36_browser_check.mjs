// PR #36 통합 후 실브라우저 집중 확인(기존 E2E 전체 재실행 아님): 401 이동 경고·Word 다운로드
// Next(13000, NEXT_PUBLIC_API_BASE_URL=http://localhost:18181) + 가짜 백엔드(18181). 유료 API 없음.
import { chromium } from "playwright";
import fs from "node:fs";

const APP = "http://localhost:13000", API = "http://localhost:18181";
const results = [];
const check = (name, ok, detail = "") => { results.push({ name, ok: !!ok, detail }); console.log(`${ok ? "PASS" : "FAIL"} ${name} ${detail}`); };
const ctl = (p, body) => fetch(API + p, { method: "POST", body: JSON.stringify(body) }).then((r) => r.json());
const stubLog = () => fetch(API + "/__log").then((r) => r.json());

const browser = await chromium.launch({ channel: "chrome", headless: true });

async function open(state) {
  await ctl("/__reset", { state });
  const ctx = await browser.newContext({ acceptDownloads: true });
  const page = await ctx.newPage();
  const dialogs = [];
  page.__dialogPolicy = "dismiss";
  page.on("dialog", async (d) => { dialogs.push(d.type()); page.__dialogPolicy === "accept" ? await d.accept() : await d.dismiss(); });
  await page.goto(`${APP}/exams/1/analysis#report`);
  await page.waitForSelector("#report");
  return { ctx, page, dialogs };
}
const toastText = (page) => page.locator("div[role=status]").filter({ hasNotText: /저장|확정|미저장/ }).last().textContent({ timeout: 3000 }).catch(() => null);

// B1 수동 저장 401 → [PR #45] 분석 화면은 로그인 이동·경고 창 없이 유지 → 내용 유지 → 재로그인 가정 후 다시 저장
{
  const { ctx, page, dialogs } = await open("REPORT");
  await page.locator("textarea").fill("브라우저 미저장 소견");
  await ctl("/__mode", { "PUT /api/exams/1/report": 401 });
  await page.getByRole("button", { name: "보고서 저장" }).click();
  await page.waitForTimeout(1500);
  // [PR #45 정책 변경] 이전: 401 → 로그인 이동 시도 → beforeunload 경고 → 이후: 이동 시도가 없어 경고 창도 없음
  check("B1-1 저장 401 시 로그인 이동·경고 창 없음", dialogs.length === 0, JSON.stringify(dialogs));
  check("B1-2 401 후 분석 화면 유지", page.url().includes("/exams/1/analysis"), page.url());
  check("B1-3 입력 내용 유지", (await page.locator("textarea").inputValue()) === "브라우저 미저장 소견");
  await ctl("/__mode", {});
  await page.getByRole("button", { name: "보고서 저장" }).click();
  await page.waitForTimeout(800);
  const s = await stubLog();
  check("B1-4 재시도 저장 성공(서버 반영)", s.doc.report.text === "브라우저 미저장 소견");
  await ctx.close();
}

// B2 저장 401 → 화면 유지 → [PR #45] 사용자가 직접 로그인 화면으로 떠남 → 경고에서 '나가기' → 다시 열면 미저장 내용 없음
{
  const { ctx, page, dialogs } = await open("REPORT");
  page.__dialogPolicy = "accept";
  await page.locator("textarea").fill("나가면 사라지는 소견");
  await ctl("/__mode", { "PUT /api/exams/1/report": 401 });
  await page.getByRole("button", { name: "보고서 저장" }).click();
  await page.waitForTimeout(1500);
  const stayed = page.url().includes("/exams/1/analysis") && dialogs.length === 0;
  // [PR #45 정책 변경] 이전: 401 이 자동으로 /login 이동을 시도 → 이후: 자동 이동이 없으므로 사용자가 직접 떠나는 경우로 확인
  await page.goto(`${APP}/login`).catch(() => {});
  await page.waitForURL(/\/login/, { timeout: 5000 }).catch(() => {});
  check("B2-1 401 후 화면 유지 → 직접 떠나면 beforeunload 경고 → 나가기 선택 시 /login 으로 이동", stayed && dialogs.includes("beforeunload") && /\/login$/.test(new URL(page.url()).pathname), page.url() + " " + JSON.stringify(dialogs));
  await ctl("/__mode", {});
  await page.goto(`${APP}/exams/1/analysis#report`);
  await page.waitForSelector("textarea");
  check("B2-2 다시 열면 미저장 내용 사라짐(서버값 표시)", (await page.locator("textarea").inputValue()) === "AI 초안 1");
  await ctx.close();
}

// B3 미저장 상태 확정 → 저장 401 → 확정 POST 없음
{
  const { ctx, page, dialogs } = await open("REPORT");
  await page.locator("textarea").fill("확정하려던 소견");
  await ctl("/__mode", { "PUT /api/exams/1/report": 401 });
  await page.getByRole("button", { name: "보고서 확정" }).click();
  await page.waitForTimeout(1500);
  const s = await stubLog();
  check("B3-1 확정 POST 미전송", !s.log.includes("POST /api/exams/1/report/confirm"), JSON.stringify(s.log));
  // [PR #45 정책 변경] 이전: 401 이동 시도 때 경고 표시 → 이후: 이동·경고 창 없이 화면·내용 유지
  check("B3-2 이동·경고 창 없음 + 화면·내용 유지", dialogs.length === 0 && page.url().includes("/exams/1/analysis") && (await page.locator("textarea").inputValue()) === "확정하려던 소견");
  await ctx.close();
}

// B4 Word 다운로드 성공 / 서버 사유 오류 / 401
{
  const { ctx, page } = await open("COMPLETE");
  const btn = page.getByRole("button", { name: /Word/ });
  check("B4-1 Word 는 버튼(링크 아님)", (await btn.count()) === 1 && (await page.getByRole("link", { name: /Word/ }).count()) === 0);
  const [dl] = await Promise.all([page.waitForEvent("download", { timeout: 5000 }).catch(() => null), btn.click()]);
  check("B4-2 다운로드 발생 + 서버 파일명", dl && dl.suggestedFilename() === "결과지_SYN-1.docx", dl ? dl.suggestedFilename() : "no download");
  if (dl) { const p = await dl.path(); check("B4-3 파일 내용 = 서버 응답", fs.readFileSync(p, "utf-8") === "PK stub docx"); }
  await ctl("/__mode", { "GET /api/exams/1/report.docx": { status: 500, body: { status: 500, message: "Word 파일 생성 중 오류가 발생했습니다." } } });
  await btn.click();
  await page.waitForTimeout(500);
  check("B4-4 실패 시 서버 사유 알림", (await page.getByText("Word 파일 생성 중 오류가 발생했습니다.").count()) === 1);
  await ctl("/__mode", { "GET /api/exams/1/report.docx": 401 });
  await btn.click();
  await page.waitForTimeout(800);
  check("B4-5 다운로드 401: 이동 없이 사유 알림", page.url().includes("/exams/1/analysis") && (await page.getByText("로그인이 필요합니다.").count()) === 1, page.url());
  await ctx.close();
}

await browser.close();
fs.writeFileSync(new URL("./result.json", import.meta.url), JSON.stringify(results, null, 2));
const fail = results.filter((r) => !r.ok).length;
console.log(`\nTOTAL ${results.length} PASS ${results.length - fail} FAIL ${fail}`);
process.exit(fail ? 1 : 0);
