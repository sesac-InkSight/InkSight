// #32 수동 저장 검증용 모의 백엔드. ReportService 규칙(Java)을 흉내 낸다.
// - 응답 시점에 서버 상태를 바꾼다.
// - mode[name]: "auto" | "manual"(take()로 직접 응답) | { fail: "msg" } | { status, fail }
// - override[name]: (realResult, args) => 바꿀 응답 (서버 상태는 이미 바뀐 뒤)
export function createServer() {
  const s = { docs: {}, log: [], pending: [], mode: {}, override: {}, gen: 0 };
  const clone = (d) => JSON.parse(JSON.stringify(d));
  const err = (status, m) => Object.assign(new Error(m), { status });
  // Java String.isBlank(): Character.isWhitespace 기준(U+200B, U+00A0 은 공백 아님)
  const javaBlank = (t) => [...t].every((c) => /[\t\n\u000B\f\r\u001C-\u001F ]/.test(c) || /[\u1680\u2000-\u2006\u2008-\u200A\u2028\u2029\u205F\u3000]/.test(c));
  const handlers = {
    getAnalysis: (id) => {
      if (!s.docs[id]) throw err(404, "검사를 찾을 수 없습니다.");
      return clone(s.docs[id]);
    },
    accountMe: () => ({ loggedIn: true, email: "tester@example.test" }), // PR #39: 분석 화면은 로그인 사용자만(AuthGate) → 로그인 상태가 실제 조건, '내담자 리스트' 링크도 로그인 때만 보임
    me: () => ({ loggedIn: false }), // PR #39: TopBar가 관리자 로그인 상태도 조회
    saveReport: (id, text) => {
      const d = s.docs[id];
      if (d.state !== "REPORT" || !d.report) throw err(409, "보고서 작성 단계가 아닙니다.");
      d.report.text = text ?? "";
      return clone(d);
    },
    confirmReport: (id) => {
      const d = s.docs[id];
      if (d.state !== "REPORT" || !d.report) throw err(409, "보고서 작성 단계가 아닙니다.");
      if (d.report.text == null || javaBlank(d.report.text)) throw err(400, "보고서 내용이 비어 있습니다.");
      d.report.confirmed = true;
      d.state = "COMPLETE";
      return clone(d);
    },
    reopenReport: (id) => {
      const d = s.docs[id];
      if (d.state !== "COMPLETE" || !d.report) throw err(409, "작성 완료된 보고서가 없습니다.");
      d.report.confirmed = false;
      d.state = "REPORT";
      return clone(d);
    },
    reopenSummary: (id) => {
      const d = s.docs[id];
      d.summary.confirmed = false;
      d.report = null;
      d.state = "SUMMARY";
      return clone(d);
    },
    saveSummary: (id) => clone(s.docs[id]),
    confirmSummary: (id) => {
      const d = s.docs[id];
      if (d.state !== "SUMMARY") throw err(409, "구조적 요약 단계가 아닙니다.");
      s.gen += 1;
      const t = `새 AI 초안 #${s.gen}`;
      d.summary.confirmed = true;
      d.report = { aiDraft: t, text: t, basis: { R: "20" }, aiModel: "dummy-model" };
      d.state = "REPORT";
      return clone(d);
    },
  };
  const call = (name, ...args) => {
    const entry = { name, id: args[0], arg: args[1] };
    s.log.push({ ...entry, t: "send" });
    const m = s.mode[name] || "auto";
    return new Promise((resolve, reject) => {
      const doIt = (forceFail, status = 500) => {
        try {
          if (forceFail) throw err(status, forceFail);
          let r = handlers[name](...args);
          if (s.override[name]) r = s.override[name](r, args);
          s.log.push({ ...entry, t: "done" });
          resolve(r);
        } catch (e) {
          s.log.push({ ...entry, t: "fail", msg: e.message });
          reject(e);
        }
      };
      if (m === "manual") s.pending.push({ ...entry, ok: () => doIt(), fail: (msg = "서버 오류", st) => doIt(msg, st) });
      else if (m.fail) Promise.resolve().then(() => doIt(m.fail, m.status));
      else Promise.resolve().then(() => doIt());
    });
  };
  s.api = Object.fromEntries(Object.keys(handlers).map((k) => [k, (...a) => call(k, ...a)]));
  // PR #36: docxUrl 삭제 → downloadDocx(fetch+blob) 로 변경. 호출 기록만 남기고 성공 처리
  s.api.downloadDocx = (id) => { s.log.push({ name: "downloadDocx", id, t: "send" }); return Promise.resolve(); };
  s.sent = (name) => s.log.filter((l) => l.t === "send" && (!name || l.name === name));
  s.take = (name) => {
    const i = s.pending.findIndex((p) => !name || p.name === name);
    if (i < 0) throw new Error("no pending " + name);
    return s.pending.splice(i, 1)[0];
  };
  return s;
}

export function makeDoc(id, overrides = {}) {
  return {
    id, clientCode: "C-" + id, examDate: "2026-12-01", state: "REPORT", responses: [],
    summary: { confirmed: true, values: { 상단부: {} }, overrides: {}, notes: [] },
    report: { aiDraft: `AI 초안 ${id}`, text: `AI 초안 ${id}`, basis: { R: "20", "Zf": "12" }, aiModel: "dummy-model" },
    ...overrides,
  };
}
