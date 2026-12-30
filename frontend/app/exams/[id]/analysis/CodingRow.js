"use client";

import { Fragment } from "react";
import CardCanvas from "@/components/CardCanvas";
import { cardImage } from "@/lib/api";
import styles from "./analysis.module.css";

// 반응별 상태 코드(서버가 계산해서 보낸다) → 알약 색과 화면에 보일 한국어
const STATUS_CLASS = {
  CONFIRMED: "p-ok",
  PENDING: "p-blue",
  LOW_CONFIDENCE: "p-warn",
  RULE_MISMATCH: "p-warn",
  NEEDS_CHECK: "p-warn",
  NO_AI_SUGGESTION: "p-red",
  AI_SKIPPED: "p-gray",
};
const STATUS_LABEL = {
  CONFIRMED: "확정",
  PENDING: "확정 대기",
  LOW_CONFIDENCE: "확신 낮음",
  RULE_MISMATCH: "규칙 불일치",
  NEEDS_CHECK: "확인 필요",
  NO_AI_SUGGESTION: "AI 제안 없음",
  AI_SKIPPED: "AI 분석 안 함",
};
// 확신도 3단계. 0.5는 서버의 "확신 낮음" 기준값(application.yml low-confidence)과 같다(v7 정답 세트로 정함, 12-21)
const confidenceLevel = (v) => (v == null ? null : v < 0.5 ? "낮음" : v < 0.7 ? "보통" : "높음");
// AI가 확인이 필요하다고 본 칸 이름(AI 서버 uncertain_fields) → 화면 이름
const FIELD_LABEL = {
  dq: "발달질",
  det: "결정인",
  fq: "형태질",
  pair: "쌍반응",
  cont: "반응내용",
  p: "평범반응",
  z: "조직화(Z)",
  sp: "특수점수",
  s: "흰 공간",
};
const altText = (v) => (v === "true" ? "있음" : v === "false" ? "없음" : v);
// 상태 코드를 영어로 바꾸기 전에 저장된 검사 파일은 한국어 상태가 들어 있다
const LEGACY_STATUS = Object.fromEntries(Object.entries(STATUS_LABEL).map(([code, ko]) => [ko, code]));
const statusOf = (c) => (c.status ? LEGACY_STATUS[c.status] || c.status : "");

// 부호는 영문·숫자·기호로만 쓴다. 한글은 입력하거나 붙여 넣어도 지운다
const HANGUL = /[\u1100-\u11FF\u3130-\u318F\uAC00-\uD7AF]/g;

// 부호 검토 표의 반응 한 줄(표 행 최대 세 개: 본 줄, 펼친 설명, 경고 줄).
// draft는 입력 중인 부호, 나머지는 위 구역이 정한 동작이다.
export default function CodingRow({ r, isOpen, draft, editing, busy, onToggle, onDraft, onAccept, onUnconfirm }) {
  const c = r.coding || {};
  const status = statusOf(c);
  const warn = !c.confirmed && status && status !== "PENDING";
  const changed = draft.trim() !== (c.code || "");
  const level = confidenceLevel(c.confidence);
  const hints = (c.uncertainFields || []).map((f) => {
    const alt = (c.alternatives || []).find((a) => a.field === f);
    return `${FIELD_LABEL[f] || f}${alt ? ` (대안 ${altText(alt.value)})` : ""}`;
  });
  return (
    <Fragment>
      <tr className={`${warn ? styles.low : ""} ${isOpen ? styles.openRow : ""}`}>
        <td>{r.card}</td>
        <td>{r.no}</td>
        <td>
          <button
            className={styles.thumb}
            onClick={onToggle}
            title="눌러서 크게 보기"
            aria-label={`반응 ${r.no} 표시 위치 크게 보기`}
            aria-expanded={isOpen}
          >
            <CardCanvas
              src={cardImage(r.card)}
              alt=""
              width={78}
              compact
              marks={r.marks.map((m, i) => ({ ...m, label: i + 1 }))}
              wholeLabel={r.wholeW ? "W" : null}
            />
          </button>
          <div className={styles.locLine}>
            {c.location || (r.wholeW ? "W" : "-")}
            {c.areaCodes?.length > 0 && ` ${c.areaCodes.join(",")}`}
          </div>
        </td>
        <td>
          <button className={styles.respBtn} onClick={onToggle} aria-expanded={isOpen}>
            <span className={styles.tw}>{isOpen ? "▼" : "▶"}</span>
            {r.response}
          </button>
        </td>
        <td className={styles.inquiry}>{r.inquiry}</td>
        <td>
          {editing && !c.confirmed ? (
            <div className={styles.sug}>
              <input
                id={`code-${r.id}`}
                className={`input code ${styles.codeInput}`}
                value={draft}
                aria-label={`반응 ${r.no} 부호`}
                placeholder="예: W+ Mpo (H) Cg 1.0 GHR"
                onChange={(e) => onDraft(e.target.value.replace(HANGUL, ""))}
                // 한글 조합 중 Enter는 글자를 확정하는 키라서 "수락"으로 보지 않는다
                onKeyDown={(e) =>
                  e.key === "Enter" && !e.repeat && !e.nativeEvent.isComposing && !busy && draft.trim() && onAccept()
                }
              />
              <button className="btn sm pri" disabled={busy || !draft.trim()} onClick={() => onAccept()}>
                {changed ? "고쳐서 확정" : c.locationUncertain ? "영역 확인 후 확정" : "수락"}
              </button>
            </div>
          ) : (
            <span className="code">{c.code || "-"}</span>
          )}
          {c.aiCode && c.code !== c.aiCode && <div className="ex">AI 제안: <span className="code">{c.aiCode}</span></div>}
          {!c.confirmed && hints.length > 0 && <div className="ex">확인 필요: {hints.join(" · ")}</div>}
        </td>
        <td>
          <span className={`pill ${STATUS_CLASS[status] || "p-gray"}`}>
            {c.confirmed ? "✓ 확정" : STATUS_LABEL[status] || status || "-"}
          </span>
          {!c.confirmed && level && status !== "LOW_CONFIDENCE" && <div className="ex">AI 확신 {level}</div>}
          {editing && c.confirmed && (
            <button className={`btn sm ${styles.undo}`} disabled={busy} onClick={() => onUnconfirm()}>
              확정 취소
            </button>
          )}
        </td>
      </tr>
      {isOpen && (
        <tr className={styles.expRow}>
          <td colSpan={7}>
            <div className={styles.expIn}>
              <CardCanvas
                src={cardImage(r.card)}
                alt={`카드 ${r.card}`}
                width={280}
                marks={r.marks.map((m, i) => ({ ...m, label: i + 1 }))}
                wholeLabel={r.wholeW ? `W : ${r.no}` : null}
              />
              <div className={styles.expText}>
                <p className={styles.expTitle}>
                  카드 {r.card} · 반응 {r.no} 위치
                </p>
                <p className="ex">
                  프로그램 판정: <b>{c.location || "판정 못 함"}</b>
                  {c.areaCodes?.length > 0 && ` (${c.areaCodes.join(", ")})`}
                  {c.spaceCandidate && " · 흰 공간(S) 후보"}
                  {c.locationUncertain && " · 확인 필요"}
                </p>
                <p className="ex">
                  {r.wholeW
                    ? r.marks.length > 0
                      ? `검사 기록 때 [전체(W)]로 표시하고, 짚은 부분 ${r.marks.length}개를 그렸습니다(흰 공간 판단에만 씀).`
                      : "검사 기록 때 [전체(W)]로 표시했습니다."
                    : `검사 기록 때 그린 표시 ${r.marks.length}개 (그린 순서대로 1, 2, 3 …)`}
                </p>
                {c.evidence && (
                  <p className="ex">
                    AI 근거: {c.evidence} {level && `(AI 확신 ${level})`}
                  </p>
                )}
                {c.ruleIssues?.length > 0 && (
                  <ul className={styles.issues}>
                    {c.ruleIssues.map((t, i) => (
                      <li key={i}>{t}</li>
                    ))}
                  </ul>
                )}
              </div>
            </div>
          </td>
        </tr>
      )}
      {!isOpen && c.ruleIssues?.length > 0 && (
        <tr className={`${styles.issueRow} ${warn ? styles.low : ""}`}>
          <td colSpan={3} />
          <td colSpan={4}>
            <span className="ex">⚠ {c.ruleIssues.join(" · ")}</span>
          </td>
        </tr>
      )}
    </Fragment>
  );
}
