"use client";

import Link from "next/link";
import styles from "./ExamSteps.module.css";

// 검사 한 건의 전체 과정: 검사 기록 → 부호 검토 → 구조적 요약 → 보고서 작성.
// 어느 화면에서든 지나온 단계로 돌아가고, 열린 다음 단계로 넘어갈 수 있다.
// 지나온 단계를 고치는 일은 각 화면의 [다시 고치기] 버튼이 맡는다(분석 결과가 바뀌면 경고).
export const EXAM_STEPS = [
  { key: "record", label: "검사 기록" },
  { key: "coding", label: "부호 검토" },
  { key: "summary", label: "구조적 요약" },
  { key: "report", label: "보고서 작성" },
];

// 검사 상태로 본 진행: 몇 번째 단계까지 열렸는지, 몇 번째 단계까지 끝났는지
const OPENED = { WRITING: 0, EXAMINATION: 1, ENCODING: 1, SUMMARY: 2, REPORT: 3, COMPLETE: 3 };
const DONE = { WRITING: -1, EXAMINATION: 0, ENCODING: 0, SUMMARY: 1, REPORT: 2, COMPLETE: 3 };

export const stepHref = (id, key) => (key === "record" ? `/exams/${id}/record` : `/exams/${id}/analysis#${key}`);

export default function ExamSteps({ id, state, current, onGo, beforeGo }) {
  const opened = OPENED[state] ?? 0;
  const done = DONE[state] ?? -1;
  const i = EXAM_STEPS.findIndex((s) => s.key === current);
  const prev = i > 0 ? EXAM_STEPS[i - 1] : null;
  const next = i < EXAM_STEPS.length - 1 && i + 1 <= opened ? EXAM_STEPS[i + 1] : null;

  // 같은 화면 안의 구역이면 부드럽게 옮기고, 다른 화면이면 링크로 이동한다
  const go = (e, key) => {
    if (beforeGo && key !== current) return beforeGo(e, stepHref(id, key)); // 떠나기 전에 할 일이 있는 화면
    if (onGo && key !== "record" && current !== "record") {
      e.preventDefault();
      onGo(key);
    }
  };

  const nav = (step, text, cls) =>
    step ? (
      <Link href={stepHref(id, step.key)} className={`btn sm ${cls}`} onClick={(e) => go(e, step.key)}>
        {text}
      </Link>
    ) : (
      <span className={`btn sm ${cls} ${styles.off}`} aria-disabled="true">
        {text}
      </span>
    );

  return (
    <nav className={styles.bar} aria-label="검사 진행 단계">
      {nav(prev, "‹ 이전 단계", styles.side)}
      <ol className={styles.steps}>
        {EXAM_STEPS.map((s, n) => {
          const cls = n === i ? styles.now : n <= done ? styles.done : "";
          const mark = n <= done ? "✓" : "①②③④"[n];
          return (
            <li key={s.key} className={styles.item}>
              {n > 0 && <span className={styles.arrow}>›</span>}
              {n <= opened ? (
                <Link
                  href={stepHref(id, s.key)}
                  className={`${styles.st} ${cls}`}
                  aria-current={n === i ? "step" : undefined}
                  onClick={(e) => go(e, s.key)}
                >
                  {mark} {s.label}
                </Link>
              ) : (
                <span className={`${styles.st} ${styles.locked}`} title="앞 단계를 마치면 열립니다">
                  {mark} {s.label}
                </span>
              )}
            </li>
          );
        })}
      </ol>
      {nav(next, "다음 단계 ›", styles.side)}
    </nav>
  );
}
