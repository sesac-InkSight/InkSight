// PR #36 401 브라우저 확인용 가짜 백엔드(무료, 로컬). 실제 Spring 은 /api/exams/** 에 401 을 내지 않으므로 401 은 여기서만 흉내 낸다.
import http from "node:http";
const PORT = Number(process.argv[2] || 18181), ORIGIN = "http://localhost:13000";
const base = (state) => ({ id: 1, clientCode: "SYN-1", examDate: "2026-12-01", state, responses: [],
  summary: { confirmed: true, values: { 상단부: {} }, overrides: {}, notes: [] },
  report: { aiDraft: "AI 초안 1", text: "AI 초안 1", basis: { R: "20" }, aiModel: "dummy-model", confirmed: state === "COMPLETE" } });
let doc = base("REPORT"), mode = {}, log = [];
const send = (res, status, body, headers = {}) => { res.writeHead(status, { "Content-Type": "application/json", ...headers }); res.end(body === undefined ? "" : JSON.stringify(body)); };
http.createServer(async (req, res) => {
  res.setHeader("Access-Control-Allow-Origin", ORIGIN);
  res.setHeader("Access-Control-Allow-Credentials", "true");
  res.setHeader("Access-Control-Allow-Methods", "GET,POST,PUT,PATCH,DELETE,OPTIONS");
  res.setHeader("Access-Control-Allow-Headers", "Content-Type");
  res.setHeader("Access-Control-Expose-Headers", "Content-Disposition");
  if (req.method === "OPTIONS") return send(res, 204);
  let raw = ""; for await (const c of req) raw += c;
  const u = new URL(req.url, "http://x"), key = `${req.method} ${u.pathname}`;
  if (key === "POST /__reset") { doc = base(JSON.parse(raw).state); mode = {}; log = []; return send(res, 200, { ok: true }); }
  if (key === "POST /__mode") { mode = JSON.parse(raw); return send(res, 200, mode); }
  if (key === "GET /__log") return send(res, 200, { log, doc });
  log.push(key);
  const m = mode[key];
  if (m === 401) return send(res, 401, { status: 401, message: "로그인이 필요합니다." });
  if (m && m.status) return send(res, m.status, m.body);
  if (key === "GET /api/analysis") return send(res, 200, doc);
  if (key === "PUT /api/exams/1/report") { doc.report.text = JSON.parse(raw).text; return send(res, 200, doc); }
  if (key === "POST /api/exams/1/report/confirm") { doc.state = "COMPLETE"; doc.report.confirmed = true; return send(res, 200, doc); }
  if (key === "POST /api/exams/1/report/reopen") { doc.state = "REPORT"; doc.report.confirmed = false; return send(res, 200, doc); }
  if (key === "GET /api/exams/1/report.docx") {
    res.writeHead(200, { "Content-Type": "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
      "Content-Disposition": "attachment; filename*=UTF-8''%EA%B2%B0%EA%B3%BC%EC%A7%80_SYN-1.docx" });
    return res.end(Buffer.from("PK stub docx"));
  }
  if (key === "GET /api/account/me" || key === "GET /api/auth/me") return send(res, 200, { loggedIn: true });
  return send(res, 404, { message: "stub: not found " + key });
}).listen(PORT, () => console.log("stub ready " + PORT));
