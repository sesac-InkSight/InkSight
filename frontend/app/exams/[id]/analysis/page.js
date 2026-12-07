"use client";

import Link from "next/link";
import { useParams } from "next/navigation";
import { useCallback, useEffect, useState } from "react";
import TopBar from "@/components/TopBar";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import CodingSection from "./CodingSection";
import ReportSection from "./ReportSection";
import SummarySection from "./SummarySection";
import styles from "./analysis.module.css";

const STEP_OF = { EXAMINATION: 1, ENCODING: 1, SUMMARY: 2, REPORT: 3, COMPLETE: 4 };

// 결과지 분석: 부호 검토 → 구조적 요약 → 보고서 작성이 한 페이지에 위에서 아래로 이어진다.
export default function AnalysisPage() {
  const { id } = useParams();
  const toast = useToast();
  const [doc, setDoc] = useState(null);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api.getExam(id).then(setDoc).catch((e) => setError(e.message));
  }, [id]);

  // 버튼 동작을 한 번에 하나만 실행하고, 실패하면 서버 문구를 알림으로 보여 준다
  const run = useCallback(
    async (fn) => {
      setBusy(true);
      try {
        await fn();
      } catch (e) {
        toast(e.message, "error");
      } finally {
        setBusy(false);
      }
    },
    [toast],
  );

  if (error) {
    return (
      <>
        <TopBar />
        <main className="wrap">
          <div className="error">{error}</div>
        </main>
      </>
    );
  }
  if (!doc) return <TopBar />;

  const step = STEP_OF[doc.state] || 0;
  const stepCls = (n) => (step > n ? "done" : step === n ? "now" : "");

  return (
    <>
      <TopBar client={doc.clientCode}>
        <div className={styles.stSteps}>
          {["부호 검토", "구조적 요약", "보고서 작성"].map((label, i) => (
            <span key={label} className={styles.stItem}>
              {i > 0 && <span className="arrow">›</span>}
              <span className={`${styles.st} ${styles[stepCls(i + 1)] || ""}`}>
                {step > i + 1 ? "✓ " : `${"①②③"[i]} `}
                {label}
              </span>
            </span>
          ))}
        </div>
      </TopBar>
      <main className="wrap">
        {doc.state === "WRITING" ? (
          <div className={styles.locked}>
            아직 검사 기록 중입니다. 기록을 마치고 [검사 완료]를 누르면 결과지 분석을 시작할 수 있습니다.
            <div style={{ marginTop: 12 }}>
              <Link className="btn pri" href={`/exams/${id}/record`}>
                검사 기록으로
              </Link>
            </div>
          </div>
        ) : (
          <>
            <p className={styles.meta}>
              검사일 {doc.examDate} · 반응 {doc.responses.length}개
              {doc.state === "EXAMINATION" && (
                <>
                  {" · "}
                  <Link href={`/exams/${id}/record`} className={styles.metaLink}>
                    검사 기록 고치기
                  </Link>
                </>
              )}
            </p>
            <CodingSection doc={doc} setDoc={setDoc} busy={busy} run={run} />
            <SummarySection doc={doc} setDoc={setDoc} busy={busy} run={run} />
            <ReportSection doc={doc} setDoc={setDoc} busy={busy} run={run} />
          </>
        )}
      </main>
    </>
  );
}
