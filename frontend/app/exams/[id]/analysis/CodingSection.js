"use client";

import { Fragment, useEffect, useRef, useState } from "react";
import AiProgress from "@/components/AiProgress";
import CardCanvas from "@/components/CardCanvas";
import { useToast } from "@/components/Toast";
import { api, cardImage } from "@/lib/api";
import styles from "./analysis.module.css";

// 반응별 상태 코드(서버가 계산해서 보낸다) → 알약 색과 화면에 보일 한국어
const STATUS_CLASS = {
  CONFIRMED: "p-ok",
  PENDING: "p-blue",
  LOW_CONFIDENCE: "p-warn",
  RULE_MISMATCH: "p-warn",
  NEEDS_CHECK: "p-warn",
  NO_AI_SUGGESTION: "p-red",
};
const STATUS_LABEL = {
  CONFIRMED: "확정",
  PENDING: "확정 대기",
  LOW_CONFIDENCE: "확신 낮음",
  RULE_MISMATCH: "규칙 불일치",
  NEEDS_CHECK: "확인 필요",
  NO_AI_SUGGESTION: "AI 제안 없음",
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
// v7 정답 세트(130문항)에서 틀린 칸의 약 82%가 이 네 칸이었다(12-21)
const OFTEN_WRONG = "결정인 · 반응내용 · 특수점수 · 형태질";
// 상태 코드를 영어로 바꾸기 전에 저장된 검사 파일은 한국어 상태가 들어 있다
const LEGACY_STATUS = Object.fromEntries(Object.entries(STATUS_LABEL).map(([code, ko]) => [ko, code]));
const statusOf = (c) => (c.status ? LEGACY_STATUS[c.status] || c.status : "");

// 부호는 영문·숫자·기호로만 쓴다. 한글은 입력하거나 붙여 넣어도 지운다
const HANGUL = /[\u1100-\u11FF\u3130-\u318F\uAC00-\uD7AF]/g;
const POLL_LIMIT_MS = 10 * 60 * 1000; // 상태 확인을 이어 가는 최대 시간(차례를 기다린 시간은 빼고 센다)
const POLL_MISSES = 5; // 연달아 이만큼 실패하면 알린다

// ① 부호 검토. AI가 제안한 부호를 반응마다 확인하고 확정한다(한꺼번에 수락하는 버튼은 두지 않는다).
export default function CodingSection({ doc, setDoc, busy, run }) {
  const toast = useToast();
  const [drafts, setDrafts] = useState({});
  const [open, setOpen] = useState(() => new Set());
  const [folded, setFolded] = useState(true);
  const [progress, setProgress] = useState(null); // AI 분석 진행 창에 보일 서버 진행 상태

  const id = doc.id;
  const analyzed = doc.responses.some((r) => r.coding);
  const editing = doc.state === "ENCODING";
  const passed = doc.state !== "ENCODING" && doc.state !== "EXAMINATION" && doc.state !== "WRITING";
  const confirmedCount = doc.responses.filter((r) => r.coding?.confirmed).length;
  const total = doc.responses.length;

  // 서버 값이 바뀐 줄만 입력칸을 서버 값으로 맞춘다. 서버 값이 그대로인 줄은 사용자가 고치던 글을 지키지 않으면
  // 한 줄을 수락할 때마다(doc이 새로 바뀔 때마다) 다른 줄에 고쳐 둔 값이 사라진다.
  const serverCodes = useRef({});
  useEffect(() => {
    const before = serverCodes.current;
    const now = {};
    doc.responses.forEach((r) => {
      now[r.id] = r.coding?.code || "";
    });
    serverCodes.current = now;
    setDrafts((cur) => {
      const next = {};
      for (const id of Object.keys(now)) {
        next[id] = id in cur && before[id] === now[id] ? cur[id] : now[id];
      }
      return next;
    });
  }, [doc]);

  const toggle = (rid) => {
    const next = new Set(open);
    next.has(rid) ? next.delete(rid) : next.add(rid);
    setOpen(next);
  };

  // 분석은 서버가 뒤에서 돌리므로, 시작한 뒤 끝날 때까지 2초마다 상태를 확인하고 결과를 가져온다.
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);
  const startAnalysis = async (force) => {
    setProgress({ total: doc.responses.length, done: 0, receivedAt: Date.now() });
    try {
      await pollAnalysis(force);
    } finally {
      if (alive.current) setProgress(null);
    }
  };
  const pollAnalysis = async (force) => {
    await api.analyze(id, force);
    let giveUp = Date.now() + POLL_LIMIT_MS;
    let misses = 0; // 상태 확인이 연달아 실패한 횟수. 서버는 분석을 계속하므로 잠깐의 실패로 멈추지 않는다
    while (alive.current) {
      await new Promise((resolve) => setTimeout(resolve, 2000));
      if (Date.now() > giveUp) throw new Error("분석이 너무 오래 걸립니다. 잠시 후 화면을 새로 고쳐 확인해 주세요.");
      let s;
      try {
        s = await api.analysisStatus(id);
        misses = 0;
      } catch (e) {
        // 연결 끊김(0)과 서버 오류(5xx)만 다시 시도한다. 로그인 풀림·없는 검사 같은 오류는 바로 알린다
        if ((e.status === 0 || e.status >= 500) && ++misses < POLL_MISSES) continue;
        throw e;
      }
      if (s.status === "FAILED") throw new Error(s.error || "분석하지 못했습니다. 잠시 후 다시 시도해 주세요.");
      if (s.status === "NONE") throw new Error("분석이 중단되었습니다. 다시 시도해 주세요.");
      if (s.status === "DONE") {
        setDoc(await api.getAnalysis(id));
        return;
      }
      if (s.ahead != null) giveUp = Date.now() + POLL_LIMIT_MS;
      // 진행 중: 끝난 반응 수와 예상 시간을, 차례를 기다리는 중이면 대기 순서와 예상 대기 시간을 진행 창에 넘긴다
      if (s.total != null) setProgress({ ...s, receivedAt: Date.now() });
    }
  };

  const analyze = (force) =>
    run(async () => {
      try {
        await startAnalysis(force);
        toast("AI 부호 제안을 받았습니다. 반응마다 확인해 주세요.");
      } catch (e) {
        if (e.status === 409 && !force && window.confirm(e.message)) {
          await startAnalysis(true);
          toast("다시 분석했습니다.");
        } else if (e.status !== 409) {
          throw e;
        }
      }
    });

  const accept = (r) =>
    run(async () => {
      const draft = (drafts[r.id] || "").trim();
      if (!draft) return;
      const submit = (reviewedWarnings) => draft !== r.coding?.code
        ? api.updateCode(id, r.id, draft, reviewedWarnings)
        : api.acceptCode(id, r.id, Boolean(r.coding?.locationUncertain), reviewedWarnings);
      try {
        setDoc(await submit());
      } catch (error) {
        if (error.code !== "CODING_WARNINGS") throw error;
        if (window.confirm(`${error.message}\n\n이 경고를 확인하고 입력한 부호를 확정할까요?`)) {
          setDoc(await submit(error.message));
        }
      }
    });

  const unconfirm = (r) => run(async () => setDoc(await api.unconfirmCode(id, r.id)));

  const confirmAll = () =>
    run(async () => {
      setDoc(await api.confirmCoding(id));
      toast("부호를 확정했습니다. 구조적 요약을 계산했습니다.");
    });

  const reopen = () => {
    const extra =
      doc.state === "SUMMARY"
        ? ""
        : ` 지금 쓰고 있는 보고서는 점수를 다시 확정할 때 새 초안으로 바뀝니다.${doc.state === "COMPLETE" ? " 작성 완료도 취소됩니다." : ""}`;
    if (!window.confirm(`부호를 다시 고치면 구조적 요약을 다시 계산합니다.${extra} 계속할까요?`)) return;
    run(async () => setDoc(await api.reopenCoding(id)));
  };

  return (
    <>
    {progress && (
      <AiProgress
        title="AI가 부호를 제안하고 있습니다"
        done={progress.done}
        total={progress.total}
        elapsedMs={progress.elapsedMs}
        expectedMs={progress.expectedMs}
        receivedAt={progress.receivedAt}
        ahead={progress.ahead}
        waiting={progress.waiting}
        waitMs={progress.waitMs}
      />
    )}
    <section id="coding" className={`sec ${styles.anchor} ${passed ? styles.done : ""}`}>
      <div className={styles.secH}>
        <span className={styles.num}>1</span>
        <h2>부호 검토</h2>
        <span className="pill p-ai">AI 부호 제안</span>
        <span className="sp" />
        {editing && (
          <>
            <span className="ex">
              확정 {confirmedCount} / {total}
            </span>
            <button className="btn sm" onClick={() => setOpen(new Set(doc.responses.map((r) => r.id)))}>
              모두 펼치기
            </button>
            <button className="btn sm" onClick={() => setOpen(new Set())}>
              모두 접기
            </button>
          </>
        )}
      </div>

      {total === 0 && (
        <div className={styles.secB}>
          <div className={styles.locked}>검토할 데이터가 없습니다.</div>
        </div>
      )}

      {total > 0 && doc.state === "EXAMINATION" && !analyzed && (
        <div className={styles.secB}>
          <div className={styles.locked}>
            반응 {total}개가 기록되어 있습니다. [AI 분석 시작]을 누르면 프로그램이 표시 위치로 반응영역을 판정하고, AI가 나머지
            부호를 제안합니다.
            <div style={{ marginTop: 12 }}>
              <button className="btn pri" disabled={busy} onClick={() => analyze(false)}>
                AI 분석 시작
              </button>
            </div>
          </div>
        </div>
      )}

      {total > 0 && passed && folded && (
        <div className={styles.secB}>
          <div className={styles.foldLine}>
            <span className="pill p-ok">✓ 부호 {total}개 확정</span>
            접어 두었습니다. 다시 고치면 아래 점수가 다시 계산됩니다.
            <span className="sp" />
            <button className="btn sm" onClick={() => setFolded(false)}>
              펼치기
            </button>
          </div>
        </div>
      )}

      {analyzed && (editing || !folded) && (
        <>
          <p className="ex" style={{ margin: "0 0 8px", padding: "0 20px" }}>
            AI가 자주 틀리는 칸: <b>{OFTEN_WRONG}</b>. 확정하기 전에 이 칸과 &quot;확인 필요&quot;로 표시된 칸을 먼저 보세요.
          </p>
          <div className={styles.tableWrap}>
            <table className={styles.ctable}>
              <thead>
                <tr>
                  <th style={{ width: 52 }}>카드</th>
                  <th style={{ width: 48 }}>반응</th>
                  <th style={{ width: 92 }}>표시 위치</th>
                  <th style={{ width: 160 }}>자유반응</th>
                  <th>질문 단계</th>
                  <th style={{ width: 330 }}>부호화 (직접 고칠 수 있음)</th>
                  <th style={{ width: 130 }}>상태</th>
                </tr>
              </thead>
              <tbody>
                {doc.responses.map((r) => {
                  const c = r.coding || {};
                  const isOpen = open.has(r.id);
                  const status = statusOf(c);
                  const warn = !c.confirmed && status && status !== "PENDING";
                  const changed = (drafts[r.id] || "").trim() !== (c.code || "");
                  const level = confidenceLevel(c.confidence);
                  const hints = (c.uncertainFields || []).map((f) => {
                    const alt = (c.alternatives || []).find((a) => a.field === f);
                    return `${FIELD_LABEL[f] || f}${alt ? ` (대안 ${altText(alt.value)})` : ""}`;
                  });
                  return (
                    <Fragment key={r.id}>
                      <tr className={`${warn ? styles.low : ""} ${isOpen ? styles.openRow : ""}`}>
                        <td>{r.card}</td>
                        <td>{r.no}</td>
                        <td>
                          <button
                            className={styles.thumb}
                            onClick={() => toggle(r.id)}
                            title="눌러서 크게 보기"
                            aria-label={`반응 ${r.no} 표시 위치 크게 보기`}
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
                          <button className={styles.respBtn} onClick={() => toggle(r.id)}>
                            <span className={styles.tw}>{isOpen ? "▼" : "▶"}</span>
                            {r.response}
                          </button>
                        </td>
                        <td className={styles.inquiry}>{r.inquiry}</td>
                        <td>
                          {editing && !c.confirmed ? (
                            <div className={styles.sug}>
                              <input
                                className={`input code ${styles.codeInput}`}
                                value={drafts[r.id] ?? ""}
                                placeholder="예: W+ Mpo (H) Cg 1.0 GHR"
                                onChange={(e) => setDrafts({ ...drafts, [r.id]: e.target.value.replace(HANGUL, "") })}
                                // 한글 조합 중 Enter는 글자를 확정하는 키라서 "수락"으로 보지 않는다
                                onKeyDown={(e) =>
                                  e.key === "Enter" && !e.nativeEvent.isComposing && !busy && (drafts[r.id] || "").trim() && accept(r)
                                }
                              />
                              <button className="btn sm pri" disabled={busy || !(drafts[r.id] || "").trim()} onClick={() => accept(r)}>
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
                            <button className={`btn sm ${styles.undo}`} disabled={busy} onClick={() => unconfirm(r)}>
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
                })}
              </tbody>
            </table>
          </div>
          <div className={styles.secF}>
            {editing ? (
              <>
                <span className={styles.note}>
                  반응이나 카드 그림을 누르면 검사 기록 때 표시한 위치를 크게 볼 수 있습니다. 모든 부호를 확정하면 아래 구조적 요약으로 이동합니다.
                </span>
                <button className="btn sm" disabled={busy} onClick={() => analyze(false)}>
                  다시 분석
                </button>
                <button className="btn pri" disabled={busy || confirmedCount < total} onClick={confirmAll}>
                  부호 확정
                </button>
              </>
            ) : (
              <>
                <span className={styles.note}>확정한 부호입니다.</span>
                <button className="btn sm" onClick={() => setFolded(true)}>
                  접기
                </button>
                <button className="btn sm" disabled={busy} onClick={reopen}>
                  부호 다시 고치기
                </button>
              </>
            )}
          </div>
        </>
      )}
    </section>
    </>
  );
}
