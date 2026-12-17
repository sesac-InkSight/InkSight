// 모의 백엔드: 요청이 "처리"되는 시점(응답 시점)에 서버 상태를 바꾼다. ReportService 규칙을 흉내 낸다.
export function createServer() {
  const s = {
    docs: {},
    log: [],            // {name, id, arg, t: 'send'|'done'|'fail'}
    pending: [],        // 수동 응답 대기 요청
    mode: {},           // name -> 'auto' | 'manual' | {delay} | {fail:'msg'}
    inFlight: 0, maxInFlightSave: 0, saveInFlight: 0,
  };
  const clone = (d) => JSON.parse(JSON.stringify(d));
  const conflict = (m) => Object.assign(new Error(m), { status: 409 });
  const handlers = {
    getAnalysis: (id) => clone(s.docs[id]),
    saveReport: (id, text) => {
      const d = s.docs[id];
      if (d.state !== "REPORT" || !d.report) throw conflict("보고서 작성 단계가 아닙니다.");
      d.report.text = text ?? ""; return clone(d);
    },
    confirmReport: (id) => {
      const d = s.docs[id];
      if (d.state !== "REPORT" || !d.report) throw conflict("보고서 작성 단계가 아닙니다.");
      if (!d.report.text?.trim()) throw Object.assign(new Error("보고서 내용이 비어 있습니다."), { status: 400 });
      d.report.confirmed = true; d.state = "COMPLETE"; return clone(d);
    },
    reopenReport: (id) => {
      const d = s.docs[id];
      if (d.state !== "COMPLETE") throw conflict("작성 완료된 보고서가 없습니다.");
      d.report.confirmed = false; d.state = "REPORT"; return clone(d);
    },
    reopenSummary: (id) => {
      const d = s.docs[id];
      d.summary.confirmed = false; d.report = null; d.state = "SUMMARY"; return clone(d);
    },
    saveSummary: (id) => clone(s.docs[id]),
    confirmSummary: (id) => {
      const d = s.docs[id];
      if (d.state !== "SUMMARY") throw conflict("구조적 요약 단계가 아닙니다.");
      s.gen = (s.gen || 0) + 1;
      const t = `새 AI 초안 #${s.gen}`;
      d.summary.confirmed = true;
      d.report = { aiDraft: t, text: t, basis: { R: "20" }, aiModel: "dummy" };
      d.state = "REPORT"; return clone(d);
    },
  };
  const call = (name, ...args) => {
    const entry = { name, id: args[0], arg: args[1] };
    s.log.push({ ...entry, t: "send" });
    if (name === "saveReport") { s.saveInFlight++; s.maxInFlightSave = Math.max(s.maxInFlightSave, s.saveInFlight); }
    const finish = (fn) => { if (name === "saveReport") s.saveInFlight--; return fn(); };
    const m = s.mode[name] || "auto";
    return new Promise((resolve, reject) => {
      const doIt = (forceFail) => finish(() => {
        try {
          if (forceFail) throw Object.assign(new Error(forceFail), { status: 500 });
          const r = handlers[name](...args);
          s.log.push({ ...entry, t: "done" }); resolve(r);
        } catch (e) { s.log.push({ ...entry, t: "fail", msg: e.message }); reject(e); }
      });
      if (m === "manual") s.pending.push({ ...entry, ok: () => doIt(), fail: (msg = "저장 서버 오류") => doIt(msg) });
      else if (m.fail) Promise.resolve().then(() => doIt(m.fail));
      else if (m.delay) setTimeout(() => doIt(), m.delay);
      else Promise.resolve().then(() => doIt());
    });
  };
  s.api = Object.fromEntries(Object.keys(handlers).map((k) => [k, (...a) => call(k, ...a)]));
  s.api.docxUrl = (id) => `http://localhost:8080/api/exams/${id}/report.docx`;
  s.api.reopenCoding = (id) => call("reopenSummary", id);
  s.sent = (name) => s.log.filter((l) => l.t === "send" && (!name || l.name === name));
  s.take = (name) => { const i = s.pending.findIndex((p) => !name || p.name === name); if (i < 0) throw new Error("no pending " + name); return s.pending.splice(i, 1)[0]; };
  return s;
}

export function makeDoc(id, overrides = {}) {
  return {
    id, clientCode: "C-" + id, examDate: "2026-12-01", state: "REPORT", responses: [],
    summary: { confirmed: true, values: { 상단부: {} }, overrides: {}, notes: [] },
    report: { aiDraft: `AI 초안 ${id}`, text: `AI 초안 ${id}`, basis: { R: "20" }, aiModel: "dummy" },
    ...overrides,
  };
}
