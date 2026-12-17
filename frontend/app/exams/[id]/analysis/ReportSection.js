"use client";

import { useEffect, useRef, useState } from "react";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import styles from "./analysis.module.css";

// ③ 보고서 작성. AI 초안(가설 형태, 진단명 없음)을 임상심리사가 고쳐서 확정한다.
export default function ReportSection({ doc, setDoc, busy, run }) {
  const toast = useToast();
  const report = doc.report;
  const editing = doc.state === "REPORT";
  const [text, setText] = useState(report?.text || "");
  const [saved, setSaved] = useState(true);
  const timer = useRef(null);
  const textRef = useRef(text); // 가장 최근에 입력한 글(저장 요청이 나갈 때 쓴다)
  const dirty = useRef(false); // 서버에 아직 보내지 못한 글이 있는지
  const failed = useRef(false); // 저장이 연달아 실패하는 동안 알림을 한 번만 띄우려고
  const chain = useRef(Promise.resolve()); // 저장 요청을 한 줄로 세워 먼저 보낸 글이 나중에 도착하는 일을 막는다
  const reportId = useRef(doc.id);
  reportId.current = doc.id;

  useEffect(() => {
    setText(report?.text || "");
    textRef.current = report?.text || "";
    dirty.current = false;
    failed.current = false;
    clearTimeout(timer.current);
    setSaved(true);
  }, [report?.aiDraft, doc.state]); // eslint-disable-line react-hooks/exhaustive-deps

  // 저장한다. 실패하면 4초 뒤에 다시 시도한다(그동안 글은 화면에 남는다). 보냈으면 true
  const save = () => {
    clearTimeout(timer.current);
    chain.current = chain.current.then(async () => {
      if (!dirty.current) return true;
      const value = textRef.current;
      try {
        await api.saveReport(reportId.current, value);
        failed.current = false;
        if (textRef.current === value) {
          dirty.current = false;
          setSaved(true);
        }
        return true;
      } catch (e) {
        if (!failed.current) toast(`보고서를 저장하지 못했습니다. 다시 시도합니다. (${e.message})`, "error");
        failed.current = true;
        timer.current = setTimeout(save, 4000);
        return false;
      }
    });
    return chain.current;
  };

  // 화면을 떠날 때 아직 보내지 못한 글이 있으면 마지막으로 한 번 보낸다
  useEffect(
    () => () => {
      clearTimeout(timer.current);
      if (dirty.current) {
        const value = textRef.current;
        chain.current.then(() => api.saveReport(reportId.current, value)).catch(() => {});
      }
    },
    [],
  );

  // 새로 고침·탭 닫기 때 저장하지 못한 글이 있으면 알려 준다
  useEffect(() => {
    if (saved) return;
    const warn = (e) => {
      e.preventDefault();
      e.returnValue = "";
    };
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [saved]);

  const onChange = (value) => {
    setText(value);
    textRef.current = value;
    dirty.current = true;
    setSaved(false);
    clearTimeout(timer.current);
    timer.current = setTimeout(save, 800);
  };

  const confirm = () =>
    run(async () => {
      if (!(await save())) throw new Error("보고서를 저장하지 못해 확정하지 않았습니다. 잠시 뒤 다시 눌러 주세요.");
      setDoc(await api.confirmReport(doc.id));
      toast("보고서를 확정했습니다. 이제 내려받을 수 있습니다.");
    });

  const reopen = () => run(async () => setDoc(await api.reopenReport(doc.id)));

  const download = () => run(() => api.downloadDocx(doc.id)); // 실패하면 run이 서버 사유를 알림으로 보여 준다

  const restoreDraft = () => {
    if (!window.confirm("고친 내용을 버리고 AI 초안으로 되돌릴까요?")) return;
    onChange(report.aiDraft || "");
  };

  const reached = report && (doc.state === "REPORT" || doc.state === "COMPLETE");

  return (
    <section
      id="report"
      data-locked={reached ? undefined : "1"}
      className={`sec ${styles.anchor} ${!reached ? styles.lock : doc.state === "COMPLETE" ? styles.done : ""}`}
    >
      <div className={styles.secH}>
        <span className={styles.num}>3</span>
        <h2>보고서 작성</h2>
        <span className="pill p-ai">AI 초안 · 가설 형태 · 진단명 없음</span>
        <span className="sp" />
        {editing && <span className={`pill ${saved ? "p-ok" : "p-gray"}`}>{saved ? "✓ 자동 저장됨" : "저장 대기"}</span>}
      </div>

      {!reached && (
        <div className={styles.secB}>
          <div className={styles.locked}>구조적 요약 점수를 확정하면 AI가 여기에 보고서 초안을 작성합니다.</div>
        </div>
      )}

      {reached && (
        <div className={styles.secB}>
          <div className={styles.repGrid}>
            <div>
              <h3 className={styles.docTitle}>해석 보고서 {editing ? "초안 (직접 고칠 수 있음)" : ""}</h3>
              {editing ? (
                <textarea className={`input ${styles.docText}`} value={text} onChange={(e) => onChange(e.target.value)} rows={14} />
              ) : (
                <div className={styles.docRead}>{report.text}</div>
              )}
            </div>
            <aside className={styles.side}>
              <h5>초안이 근거로 쓴 점수</h5>
              <table>
                <tbody>
                  {Object.entries(report.basis || {}).map(([k, v]) => (
                    <tr key={k}>
                      <td>{k}</td>
                      <td className="code">{v}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {report.aiModel && <p className="ex">초안 작성: {report.aiModel}</p>}
            </aside>
          </div>
        </div>
      )}

      {reached && (
        <div className={styles.secF}>
          {editing ? (
            <>
              <span className={styles.note}>고칠 내용이 없으면 그대로 확정합니다. 확정한 보고서만 내려받을 수 있습니다.</span>
              {text !== report.aiDraft && (
                <button className="btn sm" disabled={busy} onClick={restoreDraft}>
                  AI 초안으로 되돌리기
                </button>
              )}
              <button className="btn ok" disabled={busy || !text.trim()} onClick={confirm}>
                보고서 확정
              </button>
            </>
          ) : (
            <>
              <span className={styles.note}>✓ 작성 완료</span>
              <button className="btn sm" disabled={busy} onClick={reopen}>
                보고서 다시 고치기
              </button>
              <button className="btn pri" onClick={download}>
                ⤓ Word (.docx) 내려받기
              </button>
            </>
          )}
        </div>
      )}
    </section>
  );
}
