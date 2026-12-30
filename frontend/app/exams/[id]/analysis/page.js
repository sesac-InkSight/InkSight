"use client";

import Link from "next/link";
import { useParams } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import ExamSteps from "@/components/ExamSteps";
import ReplaceWordsModal from "@/components/ReplaceWordsModal";
import TopBar from "@/components/TopBar";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import CodingSection from "./CodingSection";
import ReportSection from "./ReportSection";
import SummarySection from "./SummarySection";
import styles from "./analysis.module.css";

const SECTIONS = ["coding", "summary", "report"];

// 결과지 분석: 부호 검토 → 구조적 요약 → 보고서 작성이 한 페이지에 위에서 아래로 이어진다.
export default function AnalysisPage() {
  const { id } = useParams();
  const toast = useToast();
  const [doc, setDoc] = useState(null);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [current, setCurrent] = useState("coding");
  const [askWords, setAskWords] = useState(false); // 대체할 단어 입력 창
  const [codingWarning, setCodingWarning] = useState(); // 확정하지 않은 부호가 있을 때 로그아웃 전에 물을 말
  const jumping = useRef(0);
  const [leaveWarning, setLeaveWarning] = useState(); // 저장하지 않은 보고서가 있을 때 로그아웃 전에 물을 말

  useEffect(() => {
    api.getAnalysis(id).then(setDoc).catch((e) => setError(e.message));
  }, [id]);

  // 스크롤 위치로 지금 보고 있는 구역을 정한다(위쪽 단계 막대에 표시)
  useEffect(() => {
    if (!doc) return;
    const onScroll = () => {
      // 단계 막대를 눌러 옮기는 중이면 누른 단계를 그대로 둔다
      if (Date.now() < jumping.current) return;
      const open = SECTIONS.filter((key) => {
        const el = document.getElementById(key);
        return el && !el.dataset.locked;
      });
      let now = "coding";
      for (const key of open) {
        if (document.getElementById(key).getBoundingClientRect().top <= 160) now = key;
      }
      // 맨 아래까지 내리면 마지막 구역이 위로 올라오지 못하므로 마지막 열린 구역으로 본다
      const bottom = window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 4;
      if (bottom && window.scrollY > 0 && open.length) now = open[open.length - 1];
      setCurrent(now);
    };
    onScroll();
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => window.removeEventListener("scroll", onScroll);
  }, [doc]);

  // 다른 화면에서 #summary처럼 구역을 정해 들어오면 그 구역으로 옮긴다
  const loaded = doc !== null;
  useEffect(() => {
    if (!loaded) return;
    const key = window.location.hash.slice(1);
    if (SECTIONS.includes(key)) document.getElementById(key)?.scrollIntoView();
  }, [loaded]);

  const goSection = (key) => {
    window.history.replaceState(null, "", `#${key}`);
    setCurrent(key);
    jumping.current = Date.now() + 900;
    if (key === "coding") window.scrollTo({ top: 0, behavior: "smooth" });
    else document.getElementById(key)?.scrollIntoView({ behavior: "smooth" });
  };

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
        <main id="main" className="wrap">
          <div className="error" role="alert">{error}</div>
        </main>
      </>
    );
  }
  if (!doc) return <TopBar />;

  return (
    <>
      <TopBar client={doc.clientCode} logoutWarning={codingWarning || leaveWarning} />
      <ExamSteps id={id} state={doc.state} current={doc.state === "WRITING" ? "record" : current} onGo={goSection} />
      {askWords && (
        <ReplaceWordsModal
          examId={id}
          onClose={() => setAskWords(false)}
          onDone={async (n) => {
            setAskWords(false);
            toast(n > 0 ? `반응 ${n}개의 단어를 바꿨습니다.` : "바꿀 단어가 들어 있는 반응이 없습니다.");
            if (n > 0) setDoc(await api.getAnalysis(id)); // 바뀐 반응을 다시 불러온다
          }}
        />
      )}
      <main id="main" className="wrap">
        <h1 className="sr-only">결과지 분석</h1>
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
                  {" · "}
                  <button type="button" className={styles.metaLink} onClick={() => setAskWords(true)}>
                    단어 대체
                  </button>
                </>
              )}
            </p>
            <CodingSection doc={doc} setDoc={setDoc} busy={busy} run={run} onLeaveWarning={setCodingWarning} />
            <SummarySection doc={doc} setDoc={setDoc} busy={busy} run={run} />
            <ReportSection doc={doc} setDoc={setDoc} busy={busy} run={run} onLeaveWarning={setLeaveWarning} />
          </>
        )}
      </main>
    </>
  );
}
