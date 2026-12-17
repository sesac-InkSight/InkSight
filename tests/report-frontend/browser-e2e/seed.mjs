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
let doc = await r("POST", `/api/exams/${id}/analysis`);
for (const resp of doc.responses) doc = await r("POST", `/api/exams/${id}/responses/${resp.id}/accept`);
doc = await r("POST", `/api/exams/${id}/coding/confirm`);
doc = await r("POST", `/api/exams/${id}/summary/confirm`);
console.log(JSON.stringify({ id, state: doc.state, text: doc.report?.text?.slice(0, 60), draftEq: doc.report?.text === doc.report?.aiDraft }));
