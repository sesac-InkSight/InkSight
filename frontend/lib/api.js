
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
    if (!res.ok) throw await failure(res); // 실패한 응답은 토큰으로 저장하지 않는다
    csrf = await res.json();
  }
  return csrf;
}

async function send(method, path, body) {
  const headers = {};
  // 파일을 올릴 때(FormData)는 브라우저가 경계 문자열이 든 Content-Type을 직접 붙이므로 우리가 정하지 않는다
  const upload = body instanceof FormData;
  if (body !== undefined && !upload) headers["Content-Type"] = "application/json";
  if (needsCsrf(method, path)) {
    const { headerName, token } = await csrfToken();
    headers[headerName] = token; // 쿠키는 다른 도메인이면 읽을 수 없어서 응답 본문의 토큰을 쓴다
  }
  return fetch(API_BASE + path, {
    method,
    credentials: "include",
    headers,
    body: body === undefined || upload ? body : JSON.stringify(body),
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
// 검사 기록·분석·공지 관리 화면은 입력 중인 내용을 지키려고 옮기지 않는다. 화면이 안내를 띄우고, 다른 탭에서 로그인하면 저장이 이어진다
const AUTH_PAGES = /^\/((admin\/)?(login|signup|forgot-password|reset-password)|exams\/\d+\/(record|analysis)|admin\/notices)(\/|$)/;

// 로그인이 풀린 채 다른 요청이 401을 받으면 해당 로그인 화면으로 보낸다. 이미 로그인 관련 화면이면 그대로 둔다
function redirectToLogin(path) {
  if (typeof window === "undefined" || AUTH_FLOW.test(path) || AUTH_PAGES.test(window.location.pathname)) return;
  window.location.assign(path.startsWith("/api/admin") ? "/admin/login" : "/login");
}

async function request(method, path, body, fallback) {
  let res;
  try {
    res = await send(method, path, body);
    // 세션이 바뀌어 토큰이 낡았으면 한 번만 새 토큰으로 다시 보낸다
    if (res.status === 403 && needsCsrf(method, path)) {
      csrf = null;
      res = await send(method, path, body);
    }
  } catch (e) {
    if (e instanceof ApiError) throw e; // 토큰을 받다가 서버가 알려 준 실패
    throw new ApiError(0, "서버에 연결하지 못했습니다. 백엔드가 실행 중인지 확인해 주세요.");
  }
  if (!res.ok) {
    if (res.status === 401) redirectToLogin(path);
    throw await failure(res, fallback);
  }
  const type = res.headers.get("Content-Type") || "";
  return type.includes("json") ? res.json() : null;
}

// 로그인·가입하면 서버가 CSRF 토큰을 바꾸므로, 저장해 둔 토큰을 버려 다음 요청에서 새로 받게 한다
async function requestLogin(path, body) {
  const r = await request("POST", path, body);
  csrf = null;
  return r;
}

const qs = (obj) => {
  const p = new URLSearchParams();
  Object.entries(obj).forEach(([k, v]) => {
    if (v !== undefined && v !== null && v !== "") p.set(k, String(v));
  });
  return p.toString();
};

// 파일을 받아 바로 저장한다(화면을 옮기기 전에 끝까지 받아야 할 때). 이름은 응답 헤더에서 읽고, 없으면 fallbackName
async function saveFile(path, fallbackName, failMessage) {
  let res;
  try {
    res = await fetch(`${API_BASE}${path}`, { credentials: "include" });
  } catch {
    throw new ApiError(0, "서버에 연결하지 못했습니다. 백엔드가 실행 중인지 확인해 주세요.");
  }
  if (!res.ok) {
    if (res.status === 401) redirectToLogin(path);
    throw await failure(res, failMessage);
  }
  const blob = await res.blob();
  const cd = res.headers.get("Content-Disposition") || "";
  const star = /filename\*=UTF-8''([^;]+)/i.exec(cd);
  const plain = /filename="([^"]+)"/i.exec(cd);
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = star ? decodeURIComponent(star[1]) : plain ? plain[1] : fallbackName;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

// 결과지 파일(Word 또는 한글)
const downloadReport = (id, ext) =>
  saveFile(`/api/exams/${id}/report.${ext}`, `결과지_${id}.${ext}`, `${ext === "hwpx" ? "한글" : "Word"} 파일을 만들지 못했습니다.`);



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
  updateExam: (id, body) => request("PATCH", `/api/exams/${id}`, body),
  deleteExam: (id) => request("DELETE", `/api/exams/${id}`),
  // 휴지통: 지운 검사 목록, 되살리기, 완전히 지우기
  listTrash: () => request("GET", "/api/trash"),
  restoreExam: (id) => request("POST", `/api/trash/${id}/restore`),
  purgeExam: (id) => request("DELETE", `/api/trash/${id}`),

  // 분석은 뒤에서 돈다. analyze가 시작을 알리면 analysisStatus로 끝났는지 확인한다
  analyze: (id, force = false) => request("POST", `/api/exams/${id}/analysis${force ? "?force=true" : ""}`),
  analysisStatus: (id) => request("GET", `/api/exams/${id}/analysis/status`),
  updateCode: (id, rid, code, reviewedWarnings) =>
    request("PUT", `/api/exams/${id}/responses/${rid}/code`, { code, reviewedWarnings }),
  unconfirmCode: (id, rid) => request("POST", `/api/exams/${id}/responses/${rid}/unconfirm`),
  confirmCoding: (id) => request("POST", `/api/exams/${id}/coding/confirm`),
  reopenCoding: (id) => request("POST", `/api/exams/${id}/coding/reopen`),

  // recordVersion은 화면이 본 점수의 번호다. 그사이 바뀌었으면 서버가 409로 거절한다
  saveSummary: (id, overrides, recordVersion) =>
    request("PUT", `/api/exams/${id}/summary?${qs({ recordVersion })}`, overrides),
  resetSummary: (id, recordVersion) => request("POST", `/api/exams/${id}/summary/reset?${qs({ recordVersion })}`),
  confirmSummary: (id, recordVersion) => request("POST", `/api/exams/${id}/summary/confirm?${qs({ recordVersion })}`),
  reopenSummary: (id) => request("POST", `/api/exams/${id}/summary/reopen`),
  saveReport: (id, text, baseText) => request("PUT", `/api/exams/${id}/report`, { text, baseText }),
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
  // batch: [이미지 분석]을 한 번 누를 때 함께 올리는 사진들의 번호. 서버가 이 번호 하나를 1회로 센다
  uploadOcr: (examId, file, batch) => {
    const form = new FormData();
    form.append("examId", examId);
    form.append("batch", batch);
    form.append("file", file);
    return request("POST", "/api/ocr", form, "사진을 올리지 못했습니다.");
  },
  // 불러오기: 문서(docx·hwpx·pdf·txt)를 올린다. 작업 확인·삭제·기록에 추가는 사진 읽기와 같은 주소를 쓴다
  uploadDocument: (examId, file, batch) => {
    const form = new FormData();
    form.append("examId", examId);
    form.append("batch", batch);
    form.append("file", file);
    return request("POST", "/api/ocr/import", form, "파일을 올리지 못했습니다.");
  },
  // 이 서버에서 실제 AI로 사진을 읽을 수 있는지(키·연결 설정)
  getOcrStatus: () => request("GET", "/api/ocr/status"),
  // 사진 읽기 개인정보 수집 동의를 계정에 저장한다. 다음부터는 동의 창을 띄우지 않는다
  agreeOcr: () => request("POST", "/api/ocr/consent", undefined, "동의를 저장하지 못했습니다."),
  // 화면에 들어올 때 이전에 남은(기록에 추가하지 않은) 작업과 사진을 지운다
  discardOpenOcr: (examId) => request("DELETE", `/api/ocr?examId=${Number(examId)}`),
  // 화면에서 사진을 지울 때 서버의 작업과 사진 파일도 지운다(10장 제한에서도 빠진다)
  deleteOcr: (jobId) => request("DELETE", `/api/ocr/${jobId}`),
  getOcr: (jobId) => request("GET", `/api/ocr/${jobId}`),
  confirmOcr: (jobIds, cards) => request("POST", "/api/ocr/confirm", { jobIds, cards }),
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
  // 이미지가 있으면 내용(JSON)과 함께 multipart로 보낸다
  createInquiry: (body, images = []) => {
    if (images.length === 0) return request("POST", "/api/inquiries", body);
    const form = new FormData();
    form.append("inquiry", new Blob([JSON.stringify(body)], { type: "application/json" }));
    images.forEach((image) => form.append("images", image));
    return request("POST", "/api/inquiries", form, "문의를 보내지 못했습니다.");
  },
  inquiryImageUrl: (imageId) => `${API_BASE}/api/admin/inquiries/images/${imageId}`,

  // 임상심리사 계정(이메일이 곧 아이디)
  accountMe: () => request("GET", "/api/account/me"),
  accountSignup: (body) => requestLogin("/api/account/signup", body),
  accountLogin: (body) => requestLogin("/api/account/login", body),
  accountLogout: () => request("POST", "/api/account/logout"),
  accountWithdraw: (body) => request("DELETE", "/api/account/withdraw", body),
  resetPassword: (email) => request("POST", "/api/account/password/reset", { email }),
  confirmReset: (token, newPassword) => request("POST", "/api/account/password/reset/confirm", { token, newPassword }),
  changePassword: (body) => request("POST", "/api/account/password", body),
  updateWork: (work) => request("PUT", "/api/account/work", { work }),

  // 관리자 로그인
  me: () => request("GET", "/api/auth/me"),
  signupOpen: () => request("GET", "/api/auth/signup-open"),
  signup: (body) => requestLogin("/api/auth/signup", body),
  login: (body) => requestLogin("/api/auth/login", body),
  logout: () => request("POST", "/api/auth/logout"),

  // 관리자 전용
  adminInquiries: ({ state, category, page = 0, size = 10 } = {}) =>
    request("GET", `/api/admin/inquiries?${qs({ state, category, page, size })}`),
  inquiryCounts: () => request("GET", "/api/admin/inquiries/counts"),
  changeInquiryState: (id, state) => request("PATCH", "/api/admin/inquiries", { id, state }),
  deleteInquiry: (id) => request("DELETE", `/api/admin/inquiries/${id}`),
  createNotice: (body) => request("POST", "/api/admin/notices", body),
  updateNotice: (id, body) => request("PUT", `/api/admin/notices/${id}`, body),
  deleteNotice: (id) => request("DELETE", `/api/admin/notices/${id}`),
  changeAdminPassword: (body) => request("POST", "/api/admin/users/password", body),
  // 비공개 참고 자료 파일을 다시 읽는다. 파일별로 준비되었는지({이름: true/false})를 돌려준다
  // 감사 기록(누가 어떤 검사를 열람·수정·삭제했는지)
  adminAudit: ({ from, to, actor, examId, action, page = 0 } = {}) =>
    request("GET", `/api/admin/audit?${qs({ from, to, actor, examId, action, page })}`),
  aiUsage: () => request("GET", "/api/admin/usage"),
  aiUsageRequests: ({ status, page = 0 } = {}) => request("GET", `/api/admin/usage/requests?${qs({ status, page })}`),
  aiUsageStream: () => new EventSource(`${API_BASE}/api/admin/usage/stream`, { withCredentials: true }),
  changeAiBudget: (body) => request("PUT", "/api/admin/usage/budget", body),
  reloadReference: () => request("POST", "/api/admin/reference/reload"),
  adminUsers: (role) => request("GET", `/api/admin/users?${qs({ role })}`),
  addAdmin: (body) => request("POST", "/api/admin/users", body),
  forceLogout: (loginId) => request("POST", "/api/admin/users/logout/" + encodeURIComponent(loginId) + "/force"),
  forceLogoutAll: () => request("POST", "/api/admin/users/logout/force/all"),
  deleteAdmin: (id) => request("DELETE", `/api/admin/users/${id}`),
  // AI 정확도: 수락률·항목별/카드별 수정률·확신도별·버전별
  aiAccuracy: ({ from, to, model, promptVersion } = {}) =>
    request("GET", `/api/admin/ai/accuracy?${qs({ from, to, model, promptVersion })}`),
  aiChanges: ({ from, to, model, promptVersion, field, page = 0 } = {}) =>
    request("GET", `/api/admin/ai/changes?${qs({ from, to, model, promptVersion, field, page })}`),
  // 사용 기록(JSON Lines) 내려받기. ai-server/eval/feedback_report.py로 분석한다
  downloadAiFeedback: ({ from, to, model, promptVersion } = {}) =>
    saveFile(`/api/admin/ai/feedback/export?${qs({ from, to, model, promptVersion })}`, "ai-feedback.jsonl", "기록을 내려받지 못했습니다."),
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

// 임상심리사·관리자 비밀번호 규칙(서버와 같다): 영문과 숫자를 모두 넣어 8~72자
export const PASSWORD_RULE = /^(?=.*[A-Za-z])(?=.*\d).{8,72}$/;
export const PASSWORD_HINT = "영문과 숫자를 모두 넣어 8~72자";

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
