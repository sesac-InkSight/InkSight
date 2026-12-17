// 관찰용: 백엔드(Spring) 확정 API가 채움 문자만 있는 보고서를 막는지(프런트 우회 시). 운영 코드 수정 없음.
import { execFileSync } from "node:child_process";
import path from "node:path";
const API = process.env.E2E_API_URL ?? "http://localhost:18080";
const seed = () => JSON.parse(execFileSync("node", [path.join(import.meta.dirname, "..", "browser-e2e", "seed.mjs")]).toString()).id;
for (const [k, v] of [["U+3164", "\u3164"], ["U+115F", "\u115F"], ["U+1160", "\u1160"], ["U+2800", "\u2800"], ["U+FFA0", "\uFFA0"]]) {
  const id = seed();
  const put = await fetch(`${API}/api/exams/${id}/report`, { method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ text: v }) });
  const c = await fetch(`${API}/api/exams/${id}/report/confirm`, { method: "POST" });
  console.log(`INFO 백엔드 직접: ${k}만 저장(${put.status}) 후 확정 — HTTP ${c.status}`);
}
