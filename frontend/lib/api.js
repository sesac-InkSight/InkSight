// 백엔드(Spring Boot) API 호출. 주소는 .env.local의 NEXT_PUBLIC_API_BASE_URL에서 읽는다.
export const API_BASE = process.env.NEXT_PUBLIC_API_BASE_URL || "http://localhost:8080";

export class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function request(method, path, body) {
  let res;
  try {
    res = await fetch(API_BASE + path, {
      method,
      headers: body === undefined ? undefined : { "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError(0, "서버에 연결하지 못했습니다. 백엔드가 실행 중인지 확인해 주세요.");
  }
  if (!res.ok) {
    let message = "요청을 처리하지 못했습니다.";
    try {
      const data = await res.json();
      if (data.message) message = data.message;
    } catch {
      // 본문이 JSON이 아니면 기본 문구를 쓴다
    }
    throw new ApiError(res.status, message);
  }
  const type = res.headers.get("Content-Type") || "";
  return type.includes("json") ? res.json() : null;
}

export const api = {
  listExams: ({ q = "", state = "", page = 0, size = 10 } = {}) => {
    const params = new URLSearchParams({ page: String(page), size: String(size) });
    if (q) params.set("q", q);
    if (state) params.set("state", state);
    return request("GET", `/api/exams?${params}`);
  },
  createExam: (body) => request("POST", "/api/exams", body),
  getExam: (id) => request("GET", `/api/exams/${id}`),
  saveResponses: (id, responses) => request("PUT", `/api/exams/${id}/responses`, { responses }),
  completeExam: (id) => request("POST", `/api/exams/${id}/complete`),
  deleteExam: (id) => request("DELETE", `/api/exams/${id}`),

  analyze: (id, force = false) => request("POST", `/api/exams/${id}/analysis${force ? "?force=true" : ""}`),
  updateCode: (id, rid, code) => request("PUT", `/api/exams/${id}/responses/${rid}/code`, { code }),
  acceptCode: (id, rid) => request("POST", `/api/exams/${id}/responses/${rid}/accept`),
  unconfirmCode: (id, rid) => request("POST", `/api/exams/${id}/responses/${rid}/unconfirm`),
  confirmCoding: (id) => request("POST", `/api/exams/${id}/coding/confirm`),
  reopenCoding: (id) => request("POST", `/api/exams/${id}/coding/reopen`),

  saveSummary: (id, overrides) => request("PUT", `/api/exams/${id}/summary`, overrides),
  confirmSummary: (id) => request("POST", `/api/exams/${id}/summary/confirm`),
  reopenSummary: (id) => request("POST", `/api/exams/${id}/summary/reopen`),
  saveReport: (id, text) => request("PUT", `/api/exams/${id}/report`, { text }),
  confirmReport: (id) => request("POST", `/api/exams/${id}/report/confirm`),
  reopenReport: (id) => request("POST", `/api/exams/${id}/report/reopen`),
  docxUrl: (id) => `${API_BASE}/api/exams/${id}/report.docx`,
};

export const CARDS = ["I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"];

export const STATES = [
  { key: "WRITING", label: "기록 중" },
  { key: "EXAMINATION", label: "검사 완료" },
  { key: "ENCODING", label: "부호 검토" },
  { key: "SUMMARY", label: "구조적 요약" },
  { key: "REPORT", label: "보고서 작성" },
  { key: "COMPLETE", label: "작성 완료" },
];

export const stateIndex = (key) => STATES.findIndex((s) => s.key === key);

export const cardImage = (card) => `/cards/card${CARDS.indexOf(card) + 1}.jpg`;
