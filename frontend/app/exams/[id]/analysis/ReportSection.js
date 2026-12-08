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

  useEffect(() => {
    setText(report?.text || "");
    setSaved(true);
  }, [report?.aiDraft, doc.state]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => () => clearTimeout(timer.current), []);

  const save = async (value) => {
    try {
      await api.saveReport(doc.id, value);
      setSaved(true);
    } catch (e) {
      toast(e.message, "error");
    }
  };

  const onChange = (value) => {
    setText(value);
    setSaved(false);
    clearTimeout(timer.current);
    timer.current = setTimeout(() => save(value), 800);
  };

  const confirm = () =>
    run(async () => {
      clearTimeout(timer.current);
      await api.saveReport(doc.id, text);
      setDoc(await api.confirmReport(doc.id));
      toast("보고서를 확정했습니다. 이제 내려받을 수 있습니다.");
    });

  const reopen = () => run(async () => setDoc(await api.reopenReport(doc.id)));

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
              <a className="btn pri" href={api.docxUrl(doc.id)}>
                ⤓ Word (.docx) 내려받기
              </a>
            </>
          )}
        </div>
      )}
    </section>
  );
}
