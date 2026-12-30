// [실제 Spring] PR #39 인증 정책 + 보고서 API + 4xx 저장 전 거절 가정 검증. 유료 AI 호출 없음(AI dummy).
// 실행: node api_auth_check.mjs   (세션 만료 검증 때문에 약 75초 대기 포함, 서버 세션 timeout=1m 전제)
import fs from "node:fs";
import { Client, signupOrLogin, login, logout, seedReport, dataHashes, sameHashes, recorder, here, DATA_DIR } from "./lib.mjs";

const { check, info, save } = recorder(here(new URL("./api_auth_result.json", import.meta.url)));
const EMAIL = "pr40-tester@example.test", PW = "Synth1234pw";
const EMAIL2 = `pr40-t2-${Date.now()}@example.test`; // 비밀번호 변경 시험용(실행마다 새 계정)

const user = new Client("user");
await signupOrLogin(user, EMAIL, PW);
const doc = await seedReport(user);
const id = doc.id;
info("SEED", "합성 검사 REPORT 단계 생성", { id, state: doc.state });

const anon = new Client("anon");
const msgOk = (r) => r.json?.message === "로그인이 필요합니다.";

// ── 1. 비로그인 요청 401 + 서버 데이터 불변 ───────────────────────────
{
  const before = dataHashes();
  const snap = await user.ok("GET", `/api/analysis?examId=${id}`);
  const r1 = await anon.raw("PUT", `/api/exams/${id}/report`, { body: { text: "비로그인 저장 시도" } });
  check("A1", "비로그인 보고서 저장 PUT → 401", r1.status === 401 && msgOk(r1), { status: r1.status, body: r1.json });
  const r2 = await anon.raw("POST", `/api/exams/${id}/report/confirm`);
  check("A2", "비로그인 보고서 확정 POST → 401", r2.status === 401 && msgOk(r2), { status: r2.status });
  const r3 = await anon.raw("GET", `/api/analysis?examId=${id}`);
  check("A3", "비로그인 보고서 조회 GET /api/analysis → 401", r3.status === 401 && msgOk(r3), { status: r3.status });
  const r4 = await anon.raw("POST", `/api/exams/${id}/report/reopen`);
  check("A4", "비로그인 다시 고치기 POST (REPORT 상태) → 401", r4.status === 401 && msgOk(r4), { status: r4.status });
  const r5 = await anon.raw("GET", `/api/exams/${id}/report.docx`);
  check("A5", "비로그인 Word 다운로드 → 401 JSON(파일 아님)", r5.status === 401 && msgOk(r5) && !r5.buf.subarray(0, 2).equals(Buffer.from("PK")), { status: r5.status, type: r5.type });
  const r6 = await anon.raw("POST", `/api/exams/${id}/summary/reopen`);
  check("A6", "비로그인 요약표로 돌아가기 → 401", r6.status === 401, { status: r6.status });
  const after = dataHashes();
  const snap2 = await user.ok("GET", `/api/analysis?examId=${id}`);
  check("A7", "비로그인 요청 뒤 저장 파일 해시·내용·상태 불변", sameHashes(before, after) && snap2.report.text === snap.report.text && snap2.state === "REPORT" && snap2.updatedAt === snap.updatedAt, { files: Object.keys(after).length });
}

// ── 2. 로그인 정상 흐름 ───────────────────────────────────────────────
{
  const s = await user.raw("PUT", `/api/exams/${id}/report`, { body: { text: "로그인 저장 본문 1" } });
  check("B1", "로그인 저장 PUT → 200, 응답 본문 일치", s.status === 200 && s.json.report.text === "로그인 저장 본문 1" && s.json.state === "REPORT", { status: s.status });
  const g = await user.raw("GET", `/api/analysis?examId=${id}`);
  check("B2", "로그인 조회 → 저장 내용 반영", g.status === 200 && g.json.report.text === "로그인 저장 본문 1");
  const c = await user.raw("POST", `/api/exams/${id}/report/confirm`);
  check("B3", "로그인 확정 → 200 COMPLETE", c.status === 200 && c.json.state === "COMPLETE" && c.json.report.confirmed === true, { status: c.status });
  const d = await user.raw("GET", `/api/exams/${id}/report.docx`);
  const cd = d.headers.get("content-disposition") || "";
  check("B4", "로그인 Word 다운로드 → 200 docx(PK), UTF-8 파일명", d.status === 200 && d.buf.subarray(0, 2).toString() === "PK" && /filename\*=UTF-8''/i.test(cd) && d.buf.length > 1000, { status: d.status, size: d.buf.length, cd });
  // 확정 상태에서 비로그인 다시 고치기·다운로드 → 401, 상태 불변
  const before = dataHashes();
  const a1 = await anon.raw("POST", `/api/exams/${id}/report/reopen`);
  const a2 = await anon.raw("GET", `/api/exams/${id}/report.docx`);
  const g2 = await user.ok("GET", `/api/analysis?examId=${id}`);
  check("B5", "COMPLETE 상태 비로그인 다시 고치기·다운로드 → 401, 상태 COMPLETE 유지, 파일 불변", a1.status === 401 && a2.status === 401 && g2.state === "COMPLETE" && sameHashes(before, dataHashes()), { a1: a1.status, a2: a2.status });
  const ro = await user.raw("POST", `/api/exams/${id}/report/reopen`);
  check("B6", "로그인 다시 고치기 → 200 REPORT", ro.status === 200 && ro.json.state === "REPORT");
}

// ── 3. 세션 무효화(로그아웃) 후 401 ─────────────────────────────────
{
  const s2 = new Client("user-s2");
  await login(s2, EMAIL, PW);
  const oldCookie = { ...s2.cookies };
  await logout(s2);
  const stale = new Client("stale"); stale.cookies = oldCookie; // 로그아웃 전 세션 쿠키를 그대로 재사용
  const before = dataHashes();
  const r = await stale.raw("PUT", `/api/exams/${id}/report`, { body: { text: "무효 세션 저장 시도" } });
  const rc = await stale.raw("POST", `/api/exams/${id}/report/confirm`);
  const rg = await stale.raw("GET", `/api/analysis?examId=${id}`);
  const rd = await stale.raw("GET", `/api/exams/${id}/report.docx`);
  check("C1", "로그아웃(세션 invalidate) 뒤 이전 쿠키로 저장·확정·조회·다운로드 → 모두 401", [r, rc, rg, rd].every((x) => x.status === 401), { s: [r, rc, rg, rd].map((x) => x.status) });
  check("C2", "무효 세션 요청으로 파일 불변", sameHashes(before, dataHashes()));
}

// ── 4. 다른 기기 세션 강제 종료(비밀번호 변경 → revokeAll) ──────────────
{
  const u2 = new Client("u2-a"); await signupOrLogin(u2, EMAIL2, PW);
  const u2b = new Client("u2-b"); await login(u2b, EMAIL2, PW);
  const ch = await u2b.authPost("/api/account/password", { currentPassword: PW, newPassword: PW + "X" });
  if (ch.status === 200) {
    const r = await u2.raw("GET", `/api/analysis?examId=${id}`);
    check("C3", "다른 기기에서 비밀번호 변경 → 기존 세션 요청 401(RevokedSessionFilter)", r.status === 401, { status: r.status });
    const r2 = await u2b.raw("GET", `/api/analysis?examId=${id}`);
    check("C4", "비밀번호를 바꾼 현재 세션은 유지(200)", r2.status === 200, { status: r2.status });
  } else info("C3", "비밀번호 변경 요청 실패 → 검증 생략", { status: ch.status, body: ch.json });
}

// ── 5. 4xx 는 저장 전에 거절되는가(실서버) ─────────────────────────────
{
  const cases = [
    ["D1", "400 본문 JSON 깨짐", () => user.raw("PUT", `/api/exams/${id}/report`, { rawBody: "{bad json", headers: { "Content-Type": "application/json" } }), 400],
    ["D2", "400 id 형식 오류", () => user.raw("PUT", `/api/exams/abc/report`, { body: { text: "x" } }), 400],
    ["D3", "404 없는 검사", () => user.raw("PUT", `/api/exams/999999/report`, { body: { text: "x" } }), 404],
    ["D4", "405 허용 안 된 메서드(PATCH)", () => user.raw("PATCH", `/api/exams/${id}/report`, { body: { text: "x" } }), 405],
    ["D5", "415 Content-Type text/plain", () => user.raw("PUT", `/api/exams/${id}/report`, { rawBody: JSON.stringify({ text: "x" }), headers: { "Content-Type": "text/plain" } }), 415],
    ["D6", "401 비로그인", () => anon.raw("PUT", `/api/exams/${id}/report`, { body: { text: "x" } }), 401],
  ];
  for (const [cid, name, fn, want] of cases) {
    const before = dataHashes();
    const r = await fn();
    const after = dataHashes();
    const g = await user.ok("GET", `/api/analysis?examId=${id}`);
    check(cid, `저장 PUT ${name} → ${want}, 파일 불변`, r.status === want && sameHashes(before, after) && g.report.text === "로그인 저장 본문 1", { status: r.status, message: r.json?.message });
  }
  // 409: COMPLETE 상태에서 저장
  await user.ok("POST", `/api/exams/${id}/report/confirm`);
  let before = dataHashes();
  let r = await user.raw("PUT", `/api/exams/${id}/report`, { body: { text: "확정 후 저장 시도" } });
  check("D7", "저장 PUT 409(COMPLETE 상태) → 파일 불변", r.status === 409 && sameHashes(before, dataHashes()), { status: r.status, message: r.json?.message });
  // 확정 409: 이미 COMPLETE
  before = dataHashes();
  r = await user.raw("POST", `/api/exams/${id}/report/confirm`);
  check("D8", "확정 POST 409(이미 확정) → 파일 불변, '보고서 작성 단계가 아닙니다.'", r.status === 409 && sameHashes(before, dataHashes()) && r.json?.message === "보고서 작성 단계가 아닙니다.", { status: r.status });
  await user.ok("POST", `/api/exams/${id}/report/reopen`);
  // 확정 400: 공백 보고서
  await user.ok("PUT", `/api/exams/${id}/report`, { text: "   \n\t " });
  before = dataHashes();
  r = await user.raw("POST", `/api/exams/${id}/report/confirm`);
  const g = await user.ok("GET", `/api/analysis?examId=${id}`);
  check("D9", "확정 POST 400(공백 보고서) → 파일 불변, 상태 REPORT", r.status === 400 && sameHashes(before, dataHashes()) && g.state === "REPORT", { status: r.status, message: r.json?.message });
  await user.ok("PUT", `/api/exams/${id}/report`, { text: "로그인 저장 본문 1" });

  // 예외 후보: 응답 형식 협상 실패(406)는 핸들러 실행(저장) 뒤에 난다
  before = dataHashes();
  r = await user.raw("PUT", `/api/exams/${id}/report`, { body: { text: "Accept 협상 시험 본문" }, headers: { Accept: "application/xml" } });
  const changed = !sameHashes(before, dataHashes());
  const g2 = await user.ok("GET", `/api/analysis?examId=${id}`);
  info("D10", "예외 후보: Accept: application/xml 로 저장 PUT", { status: r.status, fileChanged: changed, serverText: g2.report.text });
  check("D10b", "406 은 4xx 이지만 서버에 이미 저장됨(가정의 예외, 화면 fetch 는 Accept 를 바꾸지 않음)", r.status === 406 ? changed && g2.report.text === "Accept 협상 시험 본문" : true, { status: r.status, changed });
  await user.ok("PUT", `/api/exams/${id}/report`, { text: "로그인 저장 본문 1" });
}

// ── 6. 관리자 계정도 보고서 API 사용 가능(ADMIN 역할) ───────────────────
{
  const admin = new Client("admin");
  let r = await admin.authPost("/api/auth/signup", { loginId: "pr40admin", password: "Admin1234pw" });
  if (r.status !== 200) r = await admin.authPost("/api/auth/login", { loginId: "pr40admin", password: "Admin1234pw" });
  if (r.status === 200) {
    const g = await admin.raw("GET", `/api/analysis?examId=${id}`);
    check("E1", "관리자 로그인 세션으로 보고서 조회 200", g.status === 200, { status: g.status });
  } else info("E1", "관리자 가입/로그인 불가(이미 관리자 존재 등) → 생략", { status: r.status, body: r.json });
}

// ── 7. 실제 세션 만료(서버 timeout=1m): 75초 유휴 후 401 → 재로그인 후 저장 가능 ──
{
  const idle = new Client("idle");
  await login(idle, EMAIL, PW);
  const pre = await idle.raw("GET", `/api/analysis?examId=${id}`);
  console.log("… 세션 만료 대기 75초");
  await new Promise((r) => setTimeout(r, 75_000));
  const before = dataHashes();
  const r = await idle.raw("PUT", `/api/exams/${id}/report`, { body: { text: "만료 세션 저장 시도" } });
  check("F1", "실제 세션 만료(유휴 75초) 후 저장 PUT → 401, 파일 불변", pre.status === 200 && r.status === 401 && sameHashes(before, dataHashes()), { pre: pre.status, status: r.status });
  await login(idle, EMAIL, PW);
  const r2 = await idle.raw("PUT", `/api/exams/${id}/report`, { body: { text: "재로그인 후 저장" } });
  check("F2", "재로그인 후 같은 내용 저장 재시도 → 200", r2.status === 200 && r2.json.report.text === "재로그인 후 저장");
}

// 감사 기록: 실패한 비로그인 접근도 남는지(참고)
{
  const day = new Date(Date.now() + 9 * 3600e3).toISOString().slice(0, 10);
  const f = `${DATA_DIR}/audit/audit-${day}.jsonl`;
  const lines = fs.existsSync(f) ? fs.readFileSync(f, "utf8").trim().split("\n").map((l) => { try { return JSON.parse(l); } catch { return null; } }).filter(Boolean) : [];
  const anon401 = lines.filter((l) => JSON.stringify(l).includes("anonymous") && JSON.stringify(l).includes("401") && JSON.stringify(l).includes(`/api/exams/${id}/report`));
  info("G1", "감사 기록에 비로그인 401 보고서 요청이 남는지(참고)", { auditLines: lines.length, anon401ReportLines: anon401.length });
}
process.exitCode = save() ? 0 : 1;
