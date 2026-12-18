const B = process.env.E2E_API_URL ?? "http://localhost:18080";
async function r(method, path, body) {
  const res = await fetch(B + path, { method, headers: body ? { "Content-Type": "application/json" } : {}, body: body ? JSON.stringify(body) : undefined });
  const t = await res.text();
  if (!res.ok) throw new Error(`${method} ${path} ${res.status} ${t.slice(0, 400)}`);
  return t ? JSON.parse(t) : null;
}
const cards = ["I","II","III","IV","V","VI","VII","VIII","IX","X"];
const exam = await r("POST", "/api/exams", { clientCode: "E2E-TEST", examDate: "2026-12-16" });
const id = exam.id;
const responses = [];
for (let i = 0; i < 20; i++) responses.push({ no: i + 1, card: cards[i % 10], response: "박쥐 같아요", inquiry: "전체가 날개", wholeW: true, marks: [] });
const rec = await r("GET", `/api/record?examId=${id}`);
await r("POST", "/api/record/submit", { examId: Number(id), responses, baseVersion: rec.version ?? rec.baseVersion ?? null });
// [격리 수정] 3ced525(결과지 분석 비동기화) 이후 POST /analysis 는 202 {status:"RUNNING"} 만 준다 → 상태 확인 후 문서 조회
await r("POST", `/api/exams/${id}/analysis`);
for (let t = 0; ; t++) { const st = await r("GET", `/api/exams/${id}/analysis/status`); if (st.status === "DONE") break; if (st.status === "FAILED" || t > 240) throw new Error("analysis " + JSON.stringify(st)); await new Promise((res) => setTimeout(res, 250)); }
let doc = await r("GET", `/api/analysis?examId=${id}`);
for (const resp of doc.responses) doc = await r("POST", `/api/exams/${id}/responses/${resp.id}/accept`);
doc = await r("POST", `/api/exams/${id}/coding/confirm`);
doc = await r("POST", `/api/exams/${id}/summary/confirm`);
console.log(JSON.stringify({ id, state: doc.state, text: doc.report?.text?.slice(0, 60), draftEq: doc.report?.text === doc.report?.aiDraft }));
