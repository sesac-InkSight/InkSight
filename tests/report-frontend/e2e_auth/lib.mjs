// 실제 Spring(격리 H2) 호출 도우미. 쿠키는 직접 관리한다(세션별 Client).
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { fileURLToPath } from "node:url";
export const here = (u) => fileURLToPath(u);

export const API = process.env.E2E_API_URL ?? "http://localhost:18080";

const configuredDataDir = process.env.E2E_DATA_DIR?.trim();

if (!configuredDataDir) {
  throw new Error("E2E_DATA_DIR에 격리 테스트 데이터 경로를 지정해 주세요.");
}

export const DATA_DIR = fs.realpathSync(path.resolve(configuredDataDir));

const backendDataDir = fileURLToPath(
  new URL("../../../backend/data", import.meta.url)
);

const protectedDir = fs.existsSync(backendDataDir)
  ? fs.realpathSync(backendDataDir)
  : path.resolve(backendDataDir);

const relativeDataDir = path.relative(protectedDir, DATA_DIR);

if (
  relativeDataDir === "" ||
  (!relativeDataDir.startsWith(".." + path.sep) &&
    relativeDataDir !== ".." &&
    !path.isAbsolute(relativeDataDir))
) {
  throw new Error("프로젝트의 실제 검사 데이터 폴더는 사용할 수 없습니다.");
}

export const PW_DIR = process.env.PLAYWRIGHT_DIR?.trim()
  ? path.resolve(process.env.PLAYWRIGHT_DIR.trim())
  : fileURLToPath(
      new URL("../browser-e2e/node_modules/playwright/", import.meta.url)
    );

export class Client {
  constructor(name) { this.name = name; this.cookies = {}; this.csrf = null; }
  cookieHeader() { return Object.entries(this.cookies).map(([k, v]) => `${k}=${v}`).join("; "); }
  absorb(res) {
    for (const sc of res.headers.getSetCookie?.() ?? []) {
      const [kv, ...attrs] = sc.split(";");
      const i = kv.indexOf("=");
      const k = kv.slice(0, i).trim(), v = kv.slice(i + 1).trim();
      const expired = attrs.some((a) => /max-age=0/i.test(a)) || v === "";
      if (expired) delete this.cookies[k]; else this.cookies[k] = v;
    }
  }
  async raw(method, p, { body, headers = {}, rawBody } = {}) {
    const h = { ...headers };
    if (Object.keys(this.cookies).length) h.Cookie = this.cookieHeader();
    if (body !== undefined && !h["Content-Type"]) h["Content-Type"] = "application/json";
    const res = await fetch(API + p, { method, headers: h, body: rawBody ?? (body === undefined ? undefined : JSON.stringify(body)), redirect: "manual" });
    this.absorb(res);
    const buf = Buffer.from(await res.arrayBuffer());
    const type = res.headers.get("content-type") || "";
    let json = null;
    if (type.includes("json") && buf.length) { try { json = JSON.parse(buf.toString("utf8")); } catch {} }
    return { status: res.status, json, buf, type, headers: res.headers };
  }
  async csrfHeaders() {
    if (!this.csrf) { const r = await this.raw("GET", "/api/auth/csrf"); this.csrf = r.json; }
    return { [this.csrf.headerName]: this.csrf.token };
  }
  async authPost(p, body) {
    const r = await this.raw("POST", p, { body, headers: await this.csrfHeaders() });
    this.csrf = null; // 로그인·로그아웃 후 세션이 바뀌므로 새 토큰
    return r;
  }
  async ok(method, p, body) {
    const r = await this.raw(method, p, { body });
    if (r.status < 200 || r.status >= 300) throw new Error(`[${this.name}] ${method} ${p} → ${r.status} ${r.buf.toString("utf8").slice(0, 300)}`);
    return r.json;
  }
}

export async function signupOrLogin(c, email, password) {
  let r = await c.authPost("/api/account/signup", { email, password, work: "합성 테스트 병원" });
  if (r.status === 409) r = await c.authPost("/api/account/login", { email, password });
  if (r.status !== 200 || !r.json?.loggedIn) throw new Error(`login fail ${r.status} ${r.buf.toString("utf8").slice(0, 200)}`);
  return r.json;
}
export const login = async (c, email, password) => {
  const r = await c.authPost("/api/account/login", { email, password });
  if (r.status !== 200) throw new Error(`login ${r.status}`);
  return r.json;
};
export const logout = (c) => c.authPost("/api/account/logout");

// 합성 검사를 REPORT 단계까지(AI 는 dummy)
export async function seedReport(c, code = "SYN-PR40") {
  const cards = ["I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"];
  const exam = await c.ok("POST", "/api/exams", { clientCode: code, examDate: "2026-12-17" });
  const id = exam.id;
  const responses = [];
  for (let i = 0; i < 20; i++) responses.push({ no: i + 1, card: cards[i % 10], response: "합성 반응", inquiry: "전체", wholeW: true, marks: [] });
  const rec = await c.ok("GET", `/api/record?examId=${id}`);
  await c.ok("POST", "/api/record/submit", { examId: Number(id), responses, baseVersion: rec.version ?? rec.baseVersion ?? null });
  await c.ok("POST", `/api/exams/${id}/analysis`); // 202 {status:"RUNNING"}(비동기 분석)
  for (let t = 0; ; t++) {
    const st = await c.ok("GET", `/api/exams/${id}/analysis/status`);
    if (st.status === "DONE") break;
    if (st.status === "FAILED" || t > 240) throw new Error("analysis " + JSON.stringify(st));
    await new Promise((r) => setTimeout(r, 250));
  }
  let doc = await c.ok("GET", `/api/analysis?examId=${id}`);
  for (const resp of doc.responses) doc = await c.ok("POST", `/api/exams/${id}/responses/${resp.id}/accept`);
  doc = await c.ok("POST", `/api/exams/${id}/coding/confirm`);
  doc = await c.ok("POST", `/api/exams/${id}/summary/confirm`);
  if (doc.state !== "REPORT") throw new Error("seed state " + doc.state);
  return doc;
}

// 격리 저장 폴더의 검사 파일(exams/) 해시(검사 JSON 은 enc:v1: 암호문). audit/ 는 실패 요청도 기록하므로 제외
export function dataHashes() {
  const out = {};
  const walk = (d) => {
    for (const f of fs.readdirSync(d, { withFileTypes: true })) {
      const p = path.join(d, f.name);
      if (f.isDirectory()) walk(p);
      else out[path.relative(DATA_DIR, p)] = crypto.createHash("sha256").update(fs.readFileSync(p)).digest("hex");
    }
  };
  walk(path.join(DATA_DIR, "exams"));
  return out;
}
export const sameHashes = (a, b) => JSON.stringify(a) === JSON.stringify(b);

export function recorder(file) {
  const results = [];
  const check = (id, name, pass, detail = {}) => {
    results.push({ id, name, pass: !!pass, ...detail });
    console.log(`${pass ? "PASS" : "FAIL"} ${id} ${name}${pass ? "" : "  " + JSON.stringify(detail)}`);
  };
  const info = (id, name, detail = {}) => { results.push({ id, name, info: true, ...detail }); console.log(`INFO ${id} ${name} ${JSON.stringify(detail)}`); };
  const save = () => {
    fs.writeFileSync(file, JSON.stringify(results, null, 2));
    const n = results.filter((r) => !r.info);
    console.log(`\n합계: ${n.filter((r) => r.pass).length}/${n.length} PASS, INFO ${results.length - n.length}`);
    return n.every((r) => r.pass);
  };
  return { check, info, save, results };
}