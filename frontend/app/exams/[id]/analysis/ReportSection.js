"use client";

import { useEffect, useRef, useState } from "react";
import { useToast } from "@/components/Toast";
import { api, ApiError } from "@/lib/api";
import styles from "./analysis.module.css";

// 공백, 제어 문자, 채움 문자만 있는 보고서는 확정하지 않는다.
function hasReportContent(value) {
  return value.replace(
    /[\s\p{Cf}\p{Cc}\p{Default_Ignorable_Code_Point}\u115F\u1160\u2800\u3164\uFFA0]/gu,
    "",
  ).length > 0;
}

// 저장 전에 거절되는 것으로 분류한 응답만 요청 거절로 처리한다.
// 그 외 오류는 서버에 변경 사항이 반영되었을 가능성을 배제하지 않는다.
function isRejectedRequest(error) {
  return (
    error instanceof ApiError &&
    [400, 401, 403, 404, 405, 409, 415].includes(error.status)
  );
}

// 공통 API가 전달한 오류 사유를 기존 안내 문구와 함께 표시한다.
function withErrorReason(message, error) {
  if (error instanceof ApiError && error.message) {
    return `${message} 사유: ${error.message}`;
  }

  return message;
}

// 로그인은 30분 동안 요청이 없으면 풀린다. 글을 고치는 동안에는 요청이 없어서, 저장이나 확정에서 처음 알게 된다.
const LOGIN_AGAIN = "로그인이 풀렸습니다. 이 화면은 그대로 두고 새 탭에서 로그인한 뒤 다시 눌러 주세요.";
const isLoggedOut = (error) => error instanceof ApiError && error.status === 401;

// 근거 이름은 "영역 / core.R"처럼 온다. 요약표의 묶음 이름(core 등)은 떼고 보여 준다.
const SUMMARY_GROUP =
  /(^|\/ )(?:location|fq|determinants|contents|approach|specialScores|core|ideation|affect|mediation|processing|interpersonal|selfPerception|specialIndices)\./;
const shortName = (key) =>
  key.replace(SUMMARY_GROUP, "$1").replace(/\.score$/, "").replace(/\.left$/, " 왼쪽").replace(/\.right$/, " 오른쪽");

// 표에 보일 [이름, 값]. 묶음을 떼면 다른 지표와 같아지는 이름(a:p 등)은 구분되게 원래 이름을 둔다.
function basisRows(basis) {
  const entries = Object.entries(basis || {});
  const names = entries.map(([key]) => shortName(key));
  return entries.map(([key, value], i) => [
    key,
    names.indexOf(names[i]) === names.lastIndexOf(names[i]) ? names[i] : key,
    value,
  ]);
}

// ③ 보고서 작성. AI 초안을 임상심리사가 수정하고 수동 저장한 뒤 확정한다.
export default function ReportSection({ doc, setDoc, busy, run }) {
  const report = doc.report;

  return (
    <ReportEditor
      key={JSON.stringify([doc.id, doc.state, report?.aiDraft])}
      doc={doc}
      setDoc={setDoc}
      busy={busy}
      run={run}
    />
  );
}

function ReportEditor({ doc, setDoc, busy, run }) {
  const toast = useToast();
  const report = doc.report;
  const editing = doc.state === "REPORT";

  const [text, setText] = useState(report?.text || "");
  const [savedText, setSavedText] = useState(report?.text || "");
  const [operation, setOperation] = useState(null);
  const [saveFailed, setSaveFailed] = useState(false);
  const [saveUncertain, setSaveUncertain] = useState(false);
  const [confirmFailed, setConfirmFailed] = useState(false);
  const [confirmUncertain, setConfirmUncertain] = useState(false);
  const [loggedOut, setLoggedOut] = useState(false);

  const unsure = useRef(new Set()); // 응답을 못 받아 저장됐는지 모르는 글
  const actionLock = useRef(false);
  const active = useRef(false);

  const dirty = text !== savedText || saveUncertain;
  const needsProtection = dirty || confirmUncertain;
  const blocked = busy || operation !== null;
  const canConfirm = hasReportContent(text);

  useEffect(() => {
    active.current = true;

    return () => {
      active.current = false;
    };
  }, []);

  // 미저장 내용 또는 확인되지 않은 요청 결과가 있으면 이동 전에 경고한다.
  useEffect(() => {
    if (!editing || !needsProtection) return;

    const warn = (e) => {
      e.preventDefault();
      e.returnValue = "";
    };

    window.addEventListener("beforeunload", warn);

    return () => {
      window.removeEventListener("beforeunload", warn);
    };
  }, [editing, needsProtection]);

  // 현재 탭에서 다른 페이지로 이동하는 링크를 보호한다.
  // 새 탭 열기, 다운로드, 동일 페이지 내 이동은 차단하지 않는다.
  useEffect(() => {
    if (!editing || !needsProtection) return;

    const warnNavigation = (e) => {
      if (
        e.defaultPrevented ||
        e.button !== 0 ||
        e.ctrlKey ||
        e.metaKey ||
        e.shiftKey ||
        e.altKey
      ) {
        return;
      }

      const link =
        e.target instanceof Element
          ? e.target.closest("a[href]")
          : null;

      if (!link || link.hasAttribute("download")) return;

      const target = link.getAttribute("target")?.toLowerCase();

      if (
        target &&
        !["_self", "_top", "_parent"].includes(target)
      ) {
        return;
      }

      const destination = new URL(link.href, window.location.href);
      const current = new URL(window.location.href);

      if (!["http:", "https:"].includes(destination.protocol)) return;

      if (
        destination.origin === current.origin &&
        destination.pathname === current.pathname &&
        destination.search === current.search
      ) {
        return;
      }

      // 외부 사이트 이동은 beforeunload의 기본 경고에 맡긴다.
      if (destination.origin !== current.origin) return;

      if (actionLock.current) {
        e.preventDefault();
        e.stopPropagation();
        toast("보고서 처리 중입니다. 잠시 후 이동해 주세요.", "error");
        return;
      }

      const leave = window.confirm(
        confirmUncertain
          ? "보고서 확정 결과가 확인되지 않았습니다. 이 화면에서 이동할까요?"
          : "저장하지 않은 보고서 수정 내용이 있습니다. 저장하지 않고 이동할까요?",
      );

      if (!leave) {
        e.preventDefault();
        e.stopPropagation();
      }
    };

    document.addEventListener("click", warnNavigation, true);

    return () => {
      document.removeEventListener("click", warnNavigation, true);
    };
  }, [editing, needsProtection, confirmUncertain, toast]);

  // 입력 내용만 변경한다. 자동 저장 요청은 보내지 않는다.
  // 저장 여부가 불확실한 상태는 입력을 변경해도 해제하지 않는다.
  const onChange = (value) => {
    if (actionLock.current || busy || confirmUncertain) return;

    setText(value);
    setSaveFailed(false);
    setConfirmFailed(false);
  };

  // 저장 및 확정 요청의 중복 실행을 방지한다.
  const execute = async (type, task) => {
    if (busy || actionLock.current) return;

    actionLock.current = true;
    setOperation(type);

    try {
      await run(task);
    } finally {
      actionLock.current = false;

      if (active.current) {
        setOperation(null);
      }
    }
  };

  // 서버 저장에 성공한 경우에만 저장 완료 상태로 변경한다.
  const persist = async (value) => {
    try {
      // 서버는 고치기 시작한 글이 그대로일 때만 저장한다. 응답을 못 받은 저장이 실은 들어갔으면 그 글이 기준이다.
      let base = savedText;
      if (unsure.current.size) {
        const latest = await api.getAnalysis(doc.id);
        if (unsure.current.has(latest?.report?.text)) base = latest.report.text;
      }

      const updated = await api.saveReport(doc.id, value, base);

      if (!active.current) {
        return { success: false, error: null };
      }

      if (
        !updated ||
        updated.id !== doc.id ||
        updated.state !== "REPORT" ||
        updated.report?.text !== value
      ) {
        throw new Error("저장 응답이 요청한 보고서 내용과 일치하지 않습니다.");
      }

      unsure.current.clear();
      setDoc(updated);
      setSavedText(updated.report.text);
      setLoggedOut(false);
      setSaveFailed(false);
      setSaveUncertain(false);
      setConfirmFailed(false);
      setConfirmUncertain(false);

      return { success: true, error: null };
    } catch (error) {
      if (active.current) {
        setSaveFailed(true);
        setLoggedOut(isLoggedOut(error));

        // 요청 거절은 새로운 불확실성을 만들지 않는다.
        // 이전 요청의 불확실성은 정상 저장이 확인될 때까지 유지한다.
        if (!isRejectedRequest(error)) {
          unsure.current.add(value);
          setSaveUncertain(true);
        }

        setConfirmFailed(false);
      }

      return { success: false, error };
    }
  };

  // 확정 응답에 문제가 발생하면 서버의 실제 보고서 상태를 조회한다.
  const reconcileConfirmation = async (value) => {
    let latest;

    try {
      latest = await api.getAnalysis(doc.id);
    } catch (error) {
      if (!active.current) return "inactive";
      if (!isLoggedOut(error)) return "unknown";
      setLoggedOut(true);
      return "loggedOut";
    }

    if (!active.current) return "inactive";
    setLoggedOut(false);

    if (
      !latest ||
      latest.id !== doc.id ||
      latest.report?.text !== value ||
      latest.report?.aiDraft !== report?.aiDraft
    ) {
      return "unknown";
    }

    if (latest.state === "COMPLETE") {
      setConfirmFailed(false);
      setConfirmUncertain(false);
      setDoc(latest);

      return "complete";
    }

    if (latest.state === "REPORT") {
      setDoc(latest);
      setSavedText(latest.report.text);
      setSaveFailed(false);
      setSaveUncertain(false);
      setConfirmFailed(true);
      setConfirmUncertain(false);

      return "report";
    }

    return "unknown";
  };

  // 미저장 수정 내용이 있으면 먼저 저장하고, 성공한 경우에만 확정한다.
  const confirm = () => {
    if (!editing || !canConfirm) return;

    return execute("confirming", async () => {
      // 이전 확정 결과가 불확실하면 중복 확정 요청보다 상태 조회를 우선한다.
      if (confirmUncertain) {
        const result = await reconcileConfirmation(text);

        if (!active.current || result === "inactive") return;

        if (result === "loggedOut") throw new Error(LOGIN_AGAIN);

        if (result === "complete") {
          toast("보고서가 확정된 것을 확인했습니다.");
          return;
        }

        if (result === "report") {
          throw new Error(
            "보고서가 아직 확정되지 않았습니다. 다시 확정해 주세요.",
          );
        }

        throw new Error(
          "보고서 확정 결과를 확인하지 못했습니다. 다시 확인하거나 화면을 새로고침해 주세요.",
        );
      }

      setConfirmFailed(false);

      if (dirty) {
        const result = await persist(text);

        if (!active.current) return;

        if (!result.success) {
          if (isLoggedOut(result.error)) throw new Error(LOGIN_AGAIN);

          throw new Error(
            withErrorReason(
              "보고서를 저장하지 못해 확정하지 않았습니다. 다시 시도해 주세요.",
              result.error,
            ),
          );
        }
      }

      if (!active.current) return;

      let updated;

      try {
        updated = await api.confirmReport(doc.id);

        if (
          !updated ||
          updated.id !== doc.id ||
          updated.state !== "COMPLETE" ||
          updated.report?.text !== text
        ) {
          throw new Error("보고서 확정 응답이 예상한 내용과 일치하지 않습니다.");
        }
      } catch (error) {
        if (!active.current) return;

        // 401은 서버가 요청을 처리하기 전에 거절한 것이라 확정 결과를 따질 필요가 없다.
        if (isLoggedOut(error)) {
          setLoggedOut(true);
          throw new Error(LOGIN_AGAIN);
        }

        // 4xx 응답이어도 이미 확정되었을 수 있으므로 재조회를 유지한다.
        const result = await reconcileConfirmation(text);

        if (!active.current || result === "inactive") return;

        if (result === "complete") {
          toast("보고서가 확정된 것을 확인했습니다.");
          return;
        }

        if (result === "report") {
          throw new Error(
            withErrorReason(
              "보고서 내용은 저장되었지만 확정하지 못했습니다. 다시 시도해 주세요.",
              error,
            ),
          );
        }

        setConfirmFailed(true);
        setConfirmUncertain(true);

        throw new Error(
          withErrorReason(
            "보고서 확정 결과를 확인하지 못했습니다. 확정 상태를 다시 확인하거나 화면을 새로고침해 주세요.",
            error,
          ),
        );
      }

      if (!active.current) return;

      setLoggedOut(false);
      setConfirmFailed(false);
      setConfirmUncertain(false);
      setDoc(updated);
      toast("보고서를 확정했습니다. 이제 내려받을 수 있습니다.");
    });
  };

  // 확정하지 않고 지금까지 고친 글만 저장한다.
  const save = () =>
    execute("saving", async () => {
      const result = await persist(text);

      if (!active.current) return;

      if (!result.success) {
        if (isLoggedOut(result.error)) throw new Error(LOGIN_AGAIN);

        throw new Error(
          withErrorReason("보고서를 저장하지 못했습니다. 다시 시도해 주세요.", result.error),
        );
      }

      toast("임시 저장했습니다.");
    });

  const reopen = () =>
    execute("reopening", async () => {
      const updated = await api.reopenReport(doc.id);

      if (active.current) {
        setDoc(updated);
      }
    });

  // Word 다운로드 실패 시 서버 오류 사유를 알림으로 표시한다.
  const download = () => run(() => api.downloadDocx(doc.id));
  const downloadHwpx = () => run(() => api.downloadHwpx(doc.id));

  // 초안 복원은 화면의 편집 내용만 변경한다.
  const restoreDraft = () => {
    if (blocked || confirmUncertain) return; // 버튼이 막힌 때와 같다. onChange가 진행 중 잠금을 다시 확인한다

    if (!window.confirm("고친 내용을 버리고 AI 초안으로 되돌릴까요?")) {
      return;
    }

    onChange(report.aiDraft || "");
  };

  const reached =
    report && (doc.state === "REPORT" || doc.state === "COMPLETE");

  const statusText =
    operation === "confirming" ? "확정 처리 중"
    : operation === "saving" ? "저장 중"
    : confirmUncertain ? "확정 결과 확인 필요"
    : saveFailed ? "저장 실패"
    : saveUncertain ? "저장 결과 확인 필요 · 다시 저장"
    : confirmFailed ? "저장 완료 · 확정 실패"
    : dirty ? "미저장 변경 사항"
    : "✓ 저장 완료";

  // 실패와 확인이 필요한 상태는 빨간색, 진행 중이거나 저장 전이면 회색, 저장됐으면 초록색
  const statusClass =
    operation
      ? "p-gray" // 처리 중 문구("확정 처리 중")가 먼저 보이므로 색도 맞춘다
      : saveFailed || confirmUncertain
        ? "p-red"
        : saveUncertain || confirmFailed || dirty
          ? "p-gray"
          : "p-ok";

  return (
    <section
      id="report"
      data-locked={reached ? undefined : "1"}
      className={`sec ${styles.anchor} ${!reached ? styles.lock : doc.state === "COMPLETE" ? styles.done : ""}`}
    >
      <div className={styles.secH}>
        <span className={styles.num}>3</span>
        <h2>보고서 작성</h2>
        <span className="pill p-ai">
          AI 초안 · 임상심리사 검토 필요
        </span>
        <span className="sp" />
        {editing && (
          <span
            className={`pill ${statusClass}`}
            role="status"
            aria-live="polite"
          >
            {statusText}
          </span>
        )}
      </div>

      {!reached && (
        <div className={styles.secB}>
          <div className={styles.locked}>
            구조적 요약점수를 확정하면 AI가 여기에 보고서 초안을 작성합니다.
          </div>
        </div>
      )}

      {reached && (
        <div className={styles.secB}>
          <h3 className={styles.docTitle}>
            해석 보고서 {editing ? "초안 (직접 고칠 수 있음)" : ""}
          </h3>
          {editing && loggedOut && (
            <div className="error" role="alert">
              {LOGIN_AGAIN}{" "}
              <a className="btn sm pri" href="/login" target="_blank" rel="noopener noreferrer">
                새 탭에서 로그인
              </a>
            </div>
          )}
          <div className={styles.repGrid}>
            <div>
              {editing ? (
                <textarea
                  className={`input ${styles.docText}`}
                  aria-label="해석 보고서 본문"
                  value={text}
                  onChange={(e) => onChange(e.target.value)}
                  disabled={blocked || confirmUncertain}
                  rows={14}
                />
              ) : (
                <div className={styles.docRead}>{report.text}</div>
              )}
            </div>
            <aside className={styles.side}>
              <h5>초안이 근거로 쓴 점수</h5>
              <table>
                <tbody>
                  {basisRows(report.basis).map(([k, name, v]) => (
                    <tr key={k}>
                      <td>{name}</td>
                      <td className="code">{v}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {report.aiModel && (
                <p className="ex">초안 작성: {report.aiModel}</p>
              )}
            </aside>
          </div>
        </div>
      )}

      {reached && (
        <div className={styles.secF}>
          {editing ? (
            <>
              <span className={styles.note}>
                {confirmUncertain
                  ? "확정 상태를 확인한 뒤 보고서를 수정하거나 확정해 주세요."
                  : "[임시 저장]을 누르거나 보고서를 확정하면 저장됩니다. 확정한 보고서만 내려받을 수 있습니다."}
              </span>

              {text !== report.aiDraft && (
                <button
                  className="btn sm"
                  disabled={blocked || confirmUncertain}
                  onClick={restoreDraft}
                >
                  AI 초안으로 되돌리기
                </button>
              )}

              <button
                className="btn sm"
                disabled={blocked || confirmUncertain || !dirty}
                onClick={save}
              >
                임시 저장
              </button>

              <button
                className="btn ok"
                disabled={blocked || !canConfirm}
                onClick={confirm}
              >
                {operation === "confirming"
                  ? confirmUncertain
                    ? "확인 중..."
                    : "확정 중..."
                  : confirmUncertain
                    ? "확정 상태 확인"
                    : "보고서 확정"}
              </button>
            </>
          ) : (
            <>
              <span className={styles.note}>✓ 작성 완료</span>
              <button
                className="btn sm"
                disabled={blocked}
                onClick={reopen}
              >
                보고서 다시 고치기
              </button>
              <button className="btn pri" disabled={blocked} onClick={download}>
                ⤓ Word (.docx) 내려받기
              </button>
              <button className="btn" disabled={blocked} onClick={downloadHwpx}>
                ⤓ 한글 (.hwpx) 내려받기
              </button>
            </>
          )}
        </div>
      )}
    </section>
  );
}