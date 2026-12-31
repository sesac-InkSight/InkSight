"use client";

import { useEffect, useRef, useState } from "react";
import AiLimitNote, { MAX_AI_RESPONSES } from "@/components/AiLimitNote";
import AiProgress from "@/components/AiProgress";
import CodingRow from "./CodingRow";
import { useToast } from "@/components/Toast";
import { askNotifyPermission, notify } from "@/lib/notify";
import { api } from "@/lib/api";
import { pollAnalysis as runPoll } from "@/lib/pollAnalysis";
import { useLeaveWarning } from "@/lib/useLeaveWarning";
import styles from "./analysis.module.css";

// v7 정답 세트(130문항)에서 틀린 칸의 약 82%가 이 네 칸이었다(12-21)
const OFTEN_WRONG = "결정인 · 반응내용 · 특수점수 · 형태질";
// ① 부호 검토. AI가 제안한 부호를 반응마다 확인하고 확정한다(한꺼번에 수락하는 버튼은 두지 않는다).
export default function CodingSection({ doc, setDoc, busy, run, onLeaveWarning }) {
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
      for (const rid of Object.keys(now)) {
        next[rid] = rid in cur && before[rid] === now[rid] ? cur[rid] : now[rid];
      }
      return next;
    });
  }, [doc]);

  // 고치고 아직 확정하지 않은 부호는 화면에만 있어서, 벗어나기 전에 묻는다
  const unsaved =
    editing && doc.responses.some((r) => !r.coding?.confirmed && r.id in drafts && drafts[r.id].trim() !== (r.coding?.code || ""));
  const leaveMessage = "고치고 확정하지 않은 부호가 있습니다. 저장하지 않고 이동할까요?";
  useLeaveWarning(unsaved, leaveMessage, undefined, true);
  // 로그아웃 버튼은 위쪽 막대에 있어서 화면에 알려 준다
  useEffect(() => {
    onLeaveWarning?.(unsaved ? leaveMessage : undefined);
  }, [unsaved, onLeaveWarning]);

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
  const startAnalysis = async (start) => {
    setProgress({ total: Math.min(doc.responses.length, MAX_AI_RESPONSES), done: 0, since: Date.now() });
    try {
      if (await pollAnalysis(start)) notify("AI 부호 제안이 끝났습니다", "화면에서 반응마다 확인해 주세요.");
    } catch (e) {
      // 409는 "다시 분석할까요?"를 묻는 경우라 실패가 아니다
      if (e.status !== 409) notify("AI 부호 제안을 마치지 못했습니다", "화면에서 확인해 주세요.");
      throw e;
    } finally {
      if (alive.current) setProgress(null);
    }
  };
  const pollAnalysis = async (start) => {
    const done = await runPoll({
      start,
      status: () => api.analysisStatus(id),
      fetchResult: () => api.getAnalysis(id),
      onProgress: (s) => setProgress({ ...s, since: Date.now() }),
      alive: () => alive.current,
    });
    if (done) setDoc(done);
    return done;
  };

  const analyze = (force) => {
    askNotifyPermission(); // 다른 탭에서 기다려도 끝나면 알려 줄 수 있게 허용을 묻는다
    return run(async () => {
      try {
        await startAnalysis(() => api.analyze(id, force));
        toast("AI 부호 제안을 받았습니다. 반응마다 확인해 주세요.");
      } catch (e) {
        if (e.status === 409 && !force && window.confirm(e.message)) {
          await startAnalysis(() => api.analyze(id, true));
          toast("다시 분석했습니다.");
        } else if (e.status !== 409) {
          throw e;
        }
      }
    });
  };

  // AI 비용이나 하루 횟수를 다 썼을 때도 검사를 끝까지 할 수 있게 한다. 나중에 [다시 분석]으로 AI 제안을 받을 수 있다
  const startManual = () =>
    run(async () => {
      setDoc(await api.startManual(id));
      toast("AI 없이 시작했습니다. 반응마다 부호를 직접 입력해 주세요.");
    });

  // 새로 고쳤거나 다른 탭에서 시작한 분석이 돌고 있으면 이어서 기다린다. 새로 시작하지는 않는다
  const checked = useRef(false);
  useEffect(() => {
    if (checked.current || (doc.state !== "EXAMINATION" && doc.state !== "ENCODING")) return;
    checked.current = true;
    api
      .analysisStatus(id)
      .then((s) => s.status === "RUNNING" && run(() => startAnalysis(() => {})))
      .catch(() => {}); // 확인하지 못해도 화면은 쓸 수 있다. 분석 중의 저장은 서버가 막는다
    // 화면을 처음 열 때 한 번만 확인한다
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  // 수락하면 그 입력칸이 없어지므로 다음에 할 일로 포커스를 옮긴다: 아래쪽부터 찾은 미확정 칸, 없으면 [부호 확정]
  const finishRef = useRef(null);
  const toFinish = useRef(false);
  useEffect(() => {
    if (busy || !toFinish.current) return; // [부호 확정]은 저장이 끝나야 눌리고 포커스를 받는다
    toFinish.current = false;
    finishRef.current?.focus();
  }, [busy]);
  const accepted = (next, rid) => {
    setDoc(next);
    const i = next.responses.findIndex((x) => x.id === rid);
    const todo = [...next.responses.slice(i + 1), ...next.responses.slice(0, i)].find((x) => !x.coding?.confirmed);
    if (todo) document.getElementById(`code-${todo.id}`)?.focus();
    else toFinish.current = true;
  };

  const accept = (r) =>
    run(async () => {
      const draft = (drafts[r.id] || "").trim();
      if (!draft) return;
      // 안 고친 부호도 화면에 보이는 것을 보낸다. 서버에 있는 것을 확정하면, 다른 탭에서 다시 분석해 바뀐 부호가 확정된다
      const submit = (reviewedWarnings) => api.updateCode(id, r.id, draft, reviewedWarnings);
      try {
        accepted(await submit(), r.id);
      } catch (error) {
        if (error.code !== "CODING_WARNINGS") throw error;
        if (window.confirm(`${error.message}\n\n이 경고를 확인하고 입력한 부호를 확정할까요?`)) {
          accepted(await submit(error.message), r.id);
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
        since={progress.since}
        done={progress.done}
        total={progress.total}
        running={progress.running}
        ahead={progress.ahead}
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
              </button>{" "}
              <button className="btn" disabled={busy} onClick={startManual}>
                AI 없이 직접 입력
              </button>
            </div>
            <div style={{ marginTop: 10 }}>
              <AiLimitNote feature="coding" doc={doc} />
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
          {doc.responses.some((r) => r.coding?.aiCode) && (
            <p className="ex" style={{ margin: "0 0 8px", padding: "0 20px" }}>
              AI가 자주 틀리는 칸: <b>{OFTEN_WRONG}</b>. 확정하기 전에 이 칸과 &quot;확인 필요&quot;로 표시된 칸을 먼저 보세요.
            </p>
          )}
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
                {doc.responses.map((r) => (
                  <CodingRow
                    key={r.id}
                    r={r}
                    isOpen={open.has(r.id)}
                    draft={drafts[r.id] ?? ""}
                    editing={editing}
                    busy={busy}
                    onToggle={() => toggle(r.id)}
                    onDraft={(value) => setDrafts({ ...drafts, [r.id]: value })}
                    onAccept={() => accept(r)}
                    onUnconfirm={() => unconfirm(r)}
                  />
                ))}
              </tbody>
            </table>
          </div>
          <div className={styles.secF}>
            {editing ? (
              <>
                <span className={styles.note}>
                  반응이나 카드 그림을 누르면 검사 기록 때 표시한 위치를 크게 볼 수 있습니다. 모든 부호를 확정하면 아래 구조적 요약으로 이동합니다.
                  <br />
                  <AiLimitNote feature="coding" doc={doc} />
                </span>
                <button className="btn sm" disabled={busy} onClick={() => analyze(false)}>
                  다시 분석
                </button>
                <button ref={finishRef} className="btn pri" disabled={busy || confirmedCount < total} onClick={confirmAll}>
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
