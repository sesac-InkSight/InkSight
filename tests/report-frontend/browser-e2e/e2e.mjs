import { chromium } from "playwright";

const ID = process.argv[2];
const URL = `${process.env.E2E_FE_URL ?? "http://localhost:13000"}/exams/${ID}/analysis#report`;
const API = process.env.E2E_API_URL ?? "http://localhost:18080";
const results = [];
const check = (name, ok, detail = "") => {
  results.push({ name, ok, detail });
  console.log(`${ok ? "PASS" : "FAIL"} ${name}${detail ? " — " + detail : ""}`);
};
const getServerText = async () => (await (await fetch(`${API}/api/analysis?examId=${ID}`)).json()).report.text;

const browser = await chromium.launch({ channel: "chrome", headless: true });
const ctx = await browser.newContext();
const page = await ctx.newPage();

const reqs = [];
page.on("request", (r) => {
  if (r.url().includes(`/api/exams/${ID}/report`) && r.method() !== "GET" && r.method() !== "OPTIONS") {
    reqs.push({ method: r.method(), url: r.url().replace(API, ""), body: r.postData(), t: Date.now() });
  }
});
const puts = () => reqs.filter((r) => r.method === "PUT");

const status = page.locator("[role=status]").filter({ hasText: /저장 완료|미저장|저장 중|저장 실패|확정 처리 중/ }).first();
const area = page.locator("textarea");
const saveBtn = page.getByRole("button", { name: /^(보고서 저장|저장 중\.\.\.)$/ });
const confirmBtn = page.getByRole("button", { name: /^(보고서 확정|확정 중\.\.\.)$/ });

await page.goto(URL);
await area.waitFor();
const original = await area.inputValue();

// 1. 최초 로딩
check("최초 로딩: 저장 완료 표시", (await status.textContent()).includes("✓ 저장 완료"));
check("최초 로딩: 저장 버튼 비활성", await saveBtn.isDisabled());
check("최초 로딩: 저장 요청 0회", puts().length === 0);

// 2. 실제 키 입력 → 미저장
await area.click();
await page.keyboard.press("End");
await page.keyboard.type(" 추가입력", { delay: 60 });
check("수정: 미저장 변경 사항 표시", (await status.textContent()).includes("미저장 변경 사항"));
check("수정: 저장 버튼 활성", await saveBtn.isEnabled());

// 3. 시간 경과에도 자동 저장 없음
await page.waitForTimeout(800);
check("800ms 후 저장 요청 0회", puts().length === 0);
await page.waitForTimeout(3200);
check("4초 후 저장 요청 0회", puts().length === 0);
await page.waitForTimeout(7000);
check("11초 후 저장 요청 0회", puts().length === 0, `PUT=${puts().length}`);

// 연속 입력 (사람 속도, 799ms 간격 포함)
for (let i = 0; i < 6; i++) {
  await page.keyboard.type("가", { delay: 30 });
  await page.waitForTimeout(799);
}
await area.blur();
await page.waitForTimeout(2000);
check("연속 입력·blur 후 저장 요청 0회", puts().length === 0);

// 4. 원래대로 되돌리기
await area.fill(original);
check("원문으로 되돌리면 저장 완료", (await status.textContent()).includes("✓ 저장 완료"));
check("원문으로 되돌리면 저장 버튼 비활성", await saveBtn.isDisabled());

// 5. 저장 버튼: 최신 내용 1회 전송 (더블클릭 포함)
await area.fill("E2E 수정본 1");
await area.fill("E2E 수정본 최신");
await saveBtn.dblclick();
await page.waitForFunction(() => document.querySelector("[role=status]")?.textContent.includes("✓ 저장 완료"));
await page.waitForTimeout(500);
check("저장: PUT 정확히 1회", puts().length === 1, `PUT=${puts().length}`);
check("저장: 최신 내용 전송", puts()[0] && JSON.parse(puts()[0].body).text === "E2E 수정본 최신", puts()[0]?.body);
check("저장 후 저장 완료 표시", (await status.textContent()).includes("✓ 저장 완료"));
check("저장 후 저장 버튼 비활성", await saveBtn.isDisabled());
check("저장 후 서버에 실제 반영", (await getServerText()) === "E2E 수정본 최신");
await page.waitForTimeout(5000);
check("저장 후 5초간 추가 요청 없음", puts().length === 1);

// 6. 새로 고침해도 저장본 유지
await page.reload();
await area.waitFor();
check("새로 고침 후 저장본 표시", (await area.inputValue()) === "E2E 수정본 최신");
check("새로 고침 후 저장 완료 표시", (await status.textContent()).includes("✓ 저장 완료"));

// 7. 저장 실패 (네트워크 차단)
await page.route(`**/api/exams/${ID}/report`, (route) => (route.request().method() === "PUT" ? route.abort() : route.continue()));
await area.fill("실패 테스트 글");
const before = puts().length;
await saveBtn.click();
await page.waitForFunction(() => document.querySelector("[role=status]")?.textContent.includes("저장 실패"));
check("저장 실패 표시", true);
check("실패 후 입력 내용 유지", (await area.inputValue()) === "실패 테스트 글");
check("실패 후 저장 버튼 다시 활성", await saveBtn.isEnabled());
check("실패 알림 표시", (await page.getByText("보고서를 저장하지 못했습니다").count()) > 0);
await page.waitForTimeout(6000);
check("실패 후 6초간 자동 재시도 없음", puts().length === before + 1, `PUT +${puts().length - before}`);
check("실패 시 서버 내용 그대로", (await getServerText()) === "E2E 수정본 최신");
await page.unroute(`**/api/exams/${ID}/report`);
await saveBtn.click();
await page.waitForFunction(() => document.querySelector("[role=status]")?.textContent.includes("✓ 저장 완료"));
check("재시도 저장 성공 + 서버 반영", (await getServerText()) === "실패 테스트 글");

// 8. beforeunload 경고
await area.fill("미저장 상태로 닫기");
let dialogType = null;
const p2 = await ctx.newPage();
await p2.goto(URL);
await p2.locator("textarea").waitFor();
await p2.locator("textarea").fill("미저장 탭 닫기");
p2.on("dialog", async (d) => {
  dialogType = d.type();
  await d.dismiss();
});
await p2.close({ runBeforeUnload: true });
await page.waitForTimeout(1000);
check("미저장 상태로 탭 닫기 → beforeunload 경고", dialogType === "beforeunload", `dialog=${dialogType}`);
await area.fill("실패 테스트 글");
let noDialog = null;
const p3 = await ctx.newPage();
await p3.goto(URL);
await p3.locator("textarea").waitFor();
p3.on("dialog", async (d) => { noDialog = d.type(); await d.dismiss(); });
await p3.close({ runBeforeUnload: true });
await page.waitForTimeout(1000);
check("저장 완료 상태로 탭 닫기 → 경고 없음", noDialog === null, `dialog=${noDialog}`);

// 9. 앱 내부 링크 이동(클라이언트 이동) 시 미저장 글
await area.fill("앱 내부 이동 전 미저장 글");
let navDialog = null;
page.once("dialog", async (d) => { navDialog = d.type(); await d.dismiss(); });
const putBeforeNav = puts().length;
await page.getByRole("link", { name: "내담자 리스트" }).first().click();
await page.waitForURL((u) => !u.pathname.includes("/analysis"), { timeout: 5000 }).catch(() => {});
await page.waitForTimeout(1500);
const navigated = !page.url().includes("/analysis");
check("[정보] 앱 내부 링크로 이동 시 경고 여부", true, `이동됨=${navigated}, 경고=${navDialog}, 저장요청=${puts().length - putBeforeNav}, 서버본="${await getServerText()}"`);

// 10. 미저장 상태로 확정 → 저장 1회 후 확정
await page.goto(URL);
await area.waitFor();
await area.fill("확정 직전 수정본");
const mark = reqs.length;
await confirmBtn.click();
await page.getByRole("button", { name: "보고서 다시 고치기" }).waitFor();
const seq = reqs.slice(mark).map((r) => `${r.method} ${r.url.replace(`/api/exams/${ID}`, "")}`);
check("확정: PUT 1회 → confirm 1회 순서", JSON.stringify(seq) === JSON.stringify(["PUT /report", "POST /report/confirm"]), seq.join(", "));
check("확정 후 서버 글 = 확정 직전 수정본", (await getServerText()) === "확정 직전 수정본");
check("확정 후 읽기 화면에 글 표시", (await page.getByText("확정 직전 수정본").count()) > 0);
check("확정 후 상태 배지 없음", (await page.locator("[role=status]").filter({ hasText: /저장 완료|미저장/ }).count()) === 0);

// 11. 다시 고치기 → 편집 화면 저장 완료, 저장 요청 없음
const mark2 = reqs.length;
await page.getByRole("button", { name: "보고서 다시 고치기" }).click();
await area.waitFor();
check("다시 고치기 후 확정본으로 편집 시작", (await area.inputValue()) === "확정 직전 수정본");
check("다시 고치기 후 저장 완료 표시", (await status.textContent()).includes("✓ 저장 완료"));
await page.waitForTimeout(2000);
check("다시 고치기 후 PUT 없음", reqs.slice(mark2).filter((r) => r.method === "PUT").length === 0);

// 12. 저장 완료 상태로 확정 → PUT 없이 confirm 만
const mark3 = reqs.length;
await confirmBtn.click();
await page.getByRole("button", { name: "보고서 다시 고치기" }).waitFor();
const seq3 = reqs.slice(mark3).map((r) => `${r.method} ${r.url.replace(`/api/exams/${ID}`, "")}`);
check("저장 완료 상태로 확정: confirm 1회만", JSON.stringify(seq3) === JSON.stringify(["POST /report/confirm"]), seq3.join(", "));

await page.screenshot({ path: "final.png", fullPage: true });
await browser.close();
const failed = results.filter((r) => !r.ok);
console.log(`\n총 ${results.length}개, 통과 ${results.length - failed.length}, 실패 ${failed.length}`);
process.exit(failed.length ? 1 : 0);
