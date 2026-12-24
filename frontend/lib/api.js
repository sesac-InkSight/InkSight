
// 백엔드(Spring Boot) API 호출. 주소는 .env.local의 NEXT_PUBLIC_API_BASE_URL에서 읽는다.
export const API_BASE = process.env.NEXT_PUBLIC_API_BASE_URL || "http://localhost:8080";

export class ApiError extends Error {
  constructor(status, message, code = null) {
    super(message);
    this.status = status;
    this.code = code; // 서버가 원인을 가려 알려 줄 때의 영문 코드. 예: RECORD_CONFLICT
  }
}

// 백엔드는 GET이 아닌 모든 /api 요청에 로그인 세션 쿠키와 CSRF 토큰을 요구한다(검사 기록 저장, 사진 올리기 포함).
let csrf = null;
const needsCsrf = (method, path) => !["GET", "HEAD", "OPTIONS"].includes(method) && path.startsWith("/api/");

async function csrfToken() {
  if (!csrf) {
    const res = await fetch(API_BASE + "/api/account/csrf", { credentials: "include" });
    csrf = await res.json();
  }
  const row = document.cookie.split("; ").find(c => c.startsWith("XSRF-TOKEN="));
  csrf.cookie = row ? row.split("XSRF-TOKEN=")[1] : null;
}

export const resetCsrf = () => {
  csrf = null;
};

async function send(method, path, body) {
  const headers = {};
  if (body !== undefined) headers["Content-Type"] = "application/json";
  if (!csrf) {
    await csrfToken();
  }
  if (needsCsrf(method, path)) {
    headers[csrf.headerName] = csrf.cookie;
  }
  return fetch(API_BASE + path, {
    method,
    credentials: "include",
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}

// 실패한 응답에서 서버가 준 사유(message, code)를 읽어 ApiError로 만든다. 본문이 JSON이 아니면 fallback 문구를 쓴다
async function failure(res, fallback = "요청을 처리하지 못했습니다.") {
  let message = fallback;
  let code = null;
  try {
    const data = await res.json();
    if (data.message) message = data.message;
    if (data.code) code = data.code;
  } catch {
    // 본문이 JSON이 아니면 기본 문구를 쓴다
  }
  return new ApiError(res.status, message, code);
}

// 로그인 상태를 묻거나 로그인·가입·재설정을 하는 요청은 401이 "틀린 입력"이나 "로그인 안 됨"이라는 정상 답이라 화면을 옮기지 않는다
const AUTH_FLOW = /^\/api\/(auth|account)\/(me|login|logout|signup|signup-open|password\/reset)/;
// 검사 기록 화면은 입력 중인 내용을 지키려고 옮기지 않는다. 화면이 안내를 띄우고, 다른 탭에서 로그인하면 저장이 이어진다
const AUTH_PAGES = /^\/((admin\/)?(login|signup|forgot-password|reset-password)|exams\/\d+\/(record|analysis))(\/|$)/;

// 로그인이 풀린 채 다른 요청이 401을 받으면 해당 로그인 화면으로 보낸다. 이미 로그인 관련 화면이면 그대로 둔다
function redirectToLogin(path) {
  if (typeof window === "undefined" || AUTH_FLOW.test(path) || AUTH_PAGES.test(window.location.pathname)) return;
  window.location.assign(path.startsWith("/api/admin") ? "/admin/login" : "/login");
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
    if (res.status === 401) redirectToLogin(path);
    throw await failure(res);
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

// 결과지 파일(Word 또는 한글)을 받아 바로 저장한다(화면을 옮기기 전에 끝까지 받아야 할 때)
async function downloadReport(id, ext) {
  const kind = ext === "hwpx" ? "한글" : "Word";
  let res;
  try {
    res = await fetch(`${API_BASE}/api/exams/${id}/report.${ext}`, { credentials: "include" });
  } catch {
    throw new ApiError(0, "서버에 연결하지 못했습니다. 백엔드가 실행 중인지 확인해 주세요.");
  }
  if (!res.ok) throw await failure(res, `${kind} 파일을 만들지 못했습니다.`);
  const blob = await res.blob();
  const cd = res.headers.get("Content-Disposition") || "";
  const m = /filename\*=UTF-8''([^;]+)/i.exec(cd);
  const name = m ? decodeURIComponent(m[1]) : `결과지_${id}.${ext}`;
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export const api = {
  listExams: ({ q = "", state = "", page = 0, size = 10 } = {}) => {
    const params = new URLSearchParams({ page: String(page), size: String(size) });
    if (q) params.set("q", q);
    if (state) params.set("state", state);
    return request("GET", `/api/exams?${params}`);
  },
  suggestExams: (q, limit = 10) => request("GET", `/api/exams/suggest?${qs({ q, limit })}`),
  createExam: (body) => request("POST", "/api/exams", body),
  // 검사 기록 화면, 결과지 분석 화면이 각각 쓰는 조회
  getRecord: (examId) => request("GET", `/api/record?${qs({ examId })}`),
  getAnalysis: (examId) => request("GET", `/api/analysis?${qs({ examId })}`),
  reopenRecord: (id) => request("POST", `/api/exams/${id}/record/reopen`),
  renameClient: (id, clientName) => request("PATCH", `/api/exams/${id}/client-name`, { clientName }),
  deleteExam: (id) => request("DELETE", `/api/exams/${id}`),

  // 분석은 뒤에서 돈다. analyze가 시작을 알리면 analysisStatus로 끝났는지 확인한다
  analyze: (id, force = false) => request("POST", `/api/exams/${id}/analysis${force ? "?force=true" : ""}`),
  analysisStatus: (id) => request("GET", `/api/exams/${id}/analysis/status`),
  updateCode: (id, rid, code, reviewedWarnings) =>
    request("PUT", `/api/exams/${id}/responses/${rid}/code`, { code, reviewedWarnings }),
  acceptCode: (id, rid, areaConfirmed, reviewedWarnings) =>
    request("POST", `/api/exams/${id}/responses/${rid}/accept`, { areaConfirmed, reviewedWarnings }),
  unconfirmCode: (id, rid) => request("POST", `/api/exams/${id}/responses/${rid}/unconfirm`),
  confirmCoding: (id) => request("POST", `/api/exams/${id}/coding/confirm`),
  reopenCoding: (id) => request("POST", `/api/exams/${id}/coding/reopen`),

  saveSummary: (id, overrides) => request("PUT", `/api/exams/${id}/summary`, overrides),
  confirmSummary: (id) => request("POST", `/api/exams/${id}/summary/confirm`),
  reopenSummary: (id) => request("POST", `/api/exams/${id}/summary/reopen`),
  saveReport: (id, text) => request("PUT", `/api/exams/${id}/report`, { text }),
  confirmReport: (id) => request("POST", `/api/exams/${id}/report/confirm`),
  reopenReport: (id) => request("POST", `/api/exams/${id}/report/reopen`),
  downloadDocx: (id) => downloadReport(id, "docx"),
  downloadHwpx: (id) => downloadReport(id, "hwpx"),

  // 검사 기록 자동 저장: 반응 전체를 보내 서버의 기록을 덮어쓴다
  // baseVersion: 마지막으로 받은 기록 번호. 그사이 다른 탭에서 기록이 바뀌었으면 서버가 409(RECORD_CONFLICT)로 거절한다
  submitRecord: (examId, responses, baseVersion) =>
    request("POST", "/api/record/submit", { examId: Number(examId), responses, baseVersion }),
  // 검사지 사진 읽기(OCR). 올리면 작업이 만들어지고, 결과는 getOcr로 상태를 확인해 가져온다
  // 사진은 고르는 즉시 화면에서 줄여 두므로(lib/shrinkImage) 여기서는 받은 파일을 그대로 올린다
  uploadOcr: async (examId, file) => {
    const form = new FormData();
    form.append("examId", examId);
    form.append("file", file);
    let res;
    try {
      if (!csrf) await csrfToken();
      res = await fetch(`${API_BASE}/api/ocr`, {
        method: "POST",
        credentials: "include",
        headers: { [csrf.headerName]: csrf.cookie },
        body: form,
      });
    } catch {
      throw new ApiError(0, "서버에 연결하지 못했습니다. 백엔드가 실행 중인지 확인해 주세요.");
    }
    if (!res.ok) {
      let message = "사진을 올리지 못했습니다.";
      try {
        message = (await res.json()).message || message;
      } catch {
        // 본문이 JSON이 아니면 기본 문구를 쓴다
      }
      throw new ApiError(res.status, message);
    }
    return res.json();
  },
  // 이 서버에서 실제 AI로 사진을 읽을 수 있는지(키·연결 설정)
  getOcrStatus: () => request("GET", "/api/ocr/status"),
  // 화면에 들어올 때 이전에 남은(기록에 추가하지 않은) 작업과 사진을 지운다
  discardOpenOcr: (examId) => request("DELETE", `/api/ocr?examId=${Number(examId)}`),
  // 화면에서 사진을 지울 때 서버의 작업과 사진 파일도 지운다(10장 제한에서도 빠진다)
  deleteOcr: (jobId) => request("DELETE", `/api/ocr/${jobId}`),
  getOcr: (jobId) => request("GET", `/api/ocr/${jobId}`),
  confirmOcr: (jobIds, cards) => request("POST", "/api/ocr/confirm", { jobIds, cards }),
  ocrImageUrl: (jobId) => `${API_BASE}/api/ocr/${jobId}/image`,
  autoSave: (examId, responses, baseVersion) =>
    request("POST", "/api/record", { examId: Number(examId), responses, baseVersion }),

  // 검사지에서 대체할 단어 목록: [{ from, to }]
  saveReplaceWords: (examId, words) => request("PATCH", "/api/record/words", { examId: Number(examId), words }),

  // 공지·문의(누구나)
  listNotices: (page = 0, size = 10) => request("GET", `/api/notices?${qs({ page, size })}`),
  // 가장 최근에 쓴 공지 1개. 공지가 없으면 null
  latestNotice: () => request("GET", "/api/notices/latest"),
  getNotice: (id) => request("GET", `/api/notices/${id}`),
  inquiryOptions: () => request("GET", "/api/inquiries/options"),
  searchHospitals: (q, limit = 20) => request("GET", `/api/hospitals?${qs({ q, limit })}`),
  createInquiry: (body) => request("POST", "/api/inquiries", body),

  // 임상심리사 계정(이메일이 곧 아이디)
  accountMe: () => request("GET", "/api/account/me"),
  accountSignup: async (body) => {
    const r = await request("POST", "/api/account/signup", body);
    resetCsrf();
    return r;
  },
  accountLogin: async (body) => {
    const r = await request("POST", "/api/account/login", body);
    resetCsrf();
    return r;
  },
  accountLogout: async () => {
    await request("POST", "/api/account/logout");
    resetCsrf();
  },
  resetPassword: (email) => request("POST", "/api/account/password/reset", { email }),
  confirmReset: (token, newPassword) => request("POST", "/api/account/password/reset/confirm", { token, newPassword }),
  changePassword: (body) => request("POST", "/api/account/password", body),
  updateWork: (work) => request("PUT", "/api/account/work", { work }),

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
  changeInquiryState: (id, state) => request("PATCH", "/api/admin/inquiries", { id, state }),
  createNotice: (body) => request("POST", "/api/admin/notices", body),
  updateNotice: (id, body) => request("PUT", `/api/admin/notices/${id}`, body),
  deleteNotice: (id) => request("DELETE", `/api/admin/notices/${id}`),
  changeAdminPassword: (body) => request("POST", "/api/admin/users/password", body),
  // 비공개 참고 자료 파일을 다시 읽는다. 파일별로 준비되었는지({이름: true/false})를 돌려준다
  reloadReference: () => request("POST", "/api/admin/reference/reload"),
  adminUsers: () => request("GET", "/api/admin/users"),
  addAdmin: (body) => request("POST", "/api/admin/users", body),
  // AI 정확도: 수락률·항목별/카드별 수정률·확신도별·버전별
  aiAccuracy: ({ from, to, model, promptVersion } = {}) =>
    request("GET", `/api/admin/ai/accuracy?${qs({ from, to, model, promptVersion })}`),
  // 사용 기록(JSON Lines) 내려받기. ai-server/eval/feedback_report.py로 분석한다
  downloadAiFeedback: async ({ from, to } = {}) => {
    let res;
    try {
      res = await fetch(`${API_BASE}/api/admin/ai/feedback/export?${qs({ from, to })}`, { credentials: "include" });
    } catch {
      throw new ApiError(0, "서버에 연결하지 못했습니다. 백엔드가 실행 중인지 확인해 주세요.");
    }
    if (!res.ok) throw await failure(res, "기록을 내려받지 못했습니다.");
    const blob = await res.blob();
    const m = /filename="([^"]+)"/i.exec(res.headers.get("Content-Disposition") || "");
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = m ? m[1] : "ai-feedback.jsonl";
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  },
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

// 임상심리사 비밀번호 규칙(서버와 같다): 영문과 숫자를 모두 넣어 8~72자
export const PASSWORD_RULE = /^(?=.*[A-Za-z])(?=.*\d).{8,72}$/;
export const PASSWORD_HINT = "영문과 숫자를 모두 넣어 8자 이상";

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
