// 백엔드(Spring Boot) API 호출. 주소는 .env.local의 NEXT_PUBLIC_API_BASE_URL에서 읽는다.
export const API_BASE = process.env.NEXT_PUBLIC_API_BASE_URL || "http://localhost:8080";

export class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

// 관리자 API(/api/auth, /api/admin)는 로그인 세션 쿠키와 CSRF 토큰이 필요하다.
let csrf = null;
const needsCsrf = (method, path) => method !== "GET" && /^\/api\/(auth|admin)\//.test(path);

async function csrfToken() {
  if (!csrf) {
    const res = await fetch(API_BASE + "/api/auth/csrf", { credentials: "include" });
    csrf = await res.json();
  }
  return csrf;
}

export const resetCsrf = () => {
  csrf = null;
};

async function send(method, path, body) {
  const headers = {};
  if (body !== undefined) headers["Content-Type"] = "application/json";
  if (needsCsrf(method, path)) {
    const t = await csrfToken();
    headers[t.headerName] = t.token;
  }
  return fetch(API_BASE + path, {
    method,
    credentials: "include",
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}

async function request(method, path, body) {
  let res;
  try {
    res = await send(method, path, body);
    // 세션이 바뀌어 토큰이 낡았으면 한 번만 새 토큰으로 다시 보낸다
    if (res.status === 403 && needsCsrf(method, path)) {
      resetCsrf();
      res = await send(method, path, body);
    }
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

const qs = (obj) => {
  const p = new URLSearchParams();
  Object.entries(obj).forEach(([k, v]) => {
    if (v !== undefined && v !== null && v !== "") p.set(k, String(v));
  });
  return p.toString();
};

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
  reopenRecord: (id) => request("POST", `/api/exams/${id}/record/reopen`),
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

  // 공지·문의(누구나)
  listNotices: (page = 0, size = 10) => request("GET", `/api/notices?${qs({ page, size })}`),
  inquiryOptions: () => request("GET", "/api/inquiries/options"),
  searchHospitals: (q, limit = 20) => request("GET", `/api/hospitals?${qs({ q, limit })}`),
  createInquiry: (body) => request("POST", "/api/inquiries", body),

  // 관리자 로그인
  me: () => request("GET", "/api/auth/me"),
  signupOpen: () => request("GET", "/api/auth/signup-open"),
  signup: async (body) => {
    const r = await request("POST", "/api/auth/signup", body);
    resetCsrf();
    return r;
  },
  login: async (body) => {
    const r = await request("POST", "/api/auth/login", body);
    resetCsrf();
    return r;
  },
  logout: async () => {
    await request("POST", "/api/auth/logout");
    resetCsrf();
  },

  // 관리자 전용
  adminInquiries: ({ state, category, page = 0, size = 10 } = {}) =>
    request("GET", `/api/admin/inquiries?${qs({ state, category, page, size })}`),
  inquiryCounts: () => request("GET", "/api/admin/inquiries/counts"),
  changeInquiryState: (id, state) => request("PATCH", `/api/admin/inquiries/${id}`, { state }),
  createNotice: (body) => request("POST", "/api/admin/notices", body),
  updateNotice: (id, body) => request("PUT", `/api/admin/notices/${id}`, body),
  deleteNotice: (id) => request("DELETE", `/api/admin/notices/${id}`),
  adminUsers: () => request("GET", "/api/admin/users"),
  addAdmin: (body) => request("POST", "/api/admin/users", body),
};

export const PRIORITIES = [
  { value: 1, label: "긴급", pill: "p-red" },
  { value: 2, label: "중요", pill: "p-warn" },
  { value: 3, label: "일반", pill: "p-blue" },
  { value: 4, label: "참고", pill: "p-gray" },
];
export const priorityOf = (v) => PRIORITIES.find((p) => p.value === v) || PRIORITIES[1];

export const INQUIRY_STATES = [
  { key: "WAITING", label: "대기", pill: "p-warn" },
  { key: "IN_PROGRESS", label: "처리 중", pill: "p-prog" },
  { key: "RESOLVED", label: "해결", pill: "p-ok" },
];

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
