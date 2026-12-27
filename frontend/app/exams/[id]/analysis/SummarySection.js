"use client";

import { useEffect, useState } from "react";
import AiProgress from "@/components/AiProgress";
import { useToast } from "@/components/Toast";
import { askNotifyPermission, notify } from "@/lib/notify";
import { api } from "@/lib/api";
import { buildPayload } from "@/lib/summaryEdits";
import { useLeaveWarning } from "@/lib/useLeaveWarning";
import styles from "./analysis.module.css";

const KEY_BOXES = [
  ["핵심", "core", ["R", "L", "EB", "EA", "D", "Adj D"]],
  ["중재", "mediation", ["XA%", "WDA%", "X+%", "X-%", "P"]],
  ["정서", "affect", ["FC:CF+C", "SumC':WSumC", "Afr", "Blends:R"]],
  ["대인관계", "interpersonal", ["COP", "AG", "GHR:PHR", "Pure H", "Iso Index"]],
  ["특수지표", "specialIndices", ["S-CON", "PTI", "DEPI", "CDI", "HVI", "OBS"]],
];

const GROUPS = [
  ["핵심 (Core)", "core", ["R", "L", "EB", "EA", "EBPer", "eb", "es", "D", "Adj es", "Adj D", "FM", "m", "SumC'", "SumT", "SumV", "SumY"]],
  ["관념 (Ideation)", "ideation", ["a:p", "Ma:Mp", "2AB+Art+Ay", "MOR", "Sum6", "Lv2", "WSum6", "M-", "Mnone"]],
  ["정서 (Affect)", "affect", ["FC:CF+C", "Pure C", "SumC':WSumC", "Afr", "S", "Blends:R", "CP"]],
  ["중재 (Mediation)", "mediation", ["XA%", "WDA%", "X-%", "S-", "P", "X+%", "Xu%"]],
  ["처리 (Processing)", "processing", ["Zf", "Zd", "W:D:Dd", "W:M", "PSV", "DQ+", "DQv"]],
  ["대인관계 (Interpersonal)", "interpersonal", ["COP", "AG", "GHR:PHR", "a:p", "Food", "SumT", "Human Cont", "Pure H", "PER", "Iso Index"]],
  ["자기지각 (Self-perception)", "selfPerception", ["3r+(2)/R", "Fr+rF", "SumV", "FD", "An+Xy", "H:(H)+Hd+(Hd)"]],
  ["특수지표", "specialIndices", ["PTI", "DEPI", "CDI", "S-CON", "HVI", "OBS"]],
];

const isPositive = (v) => v?.positive === true;

// 보고서 초안 작성 시간. AI를 한 번 부르므로 서버도 진행률을 모른다. 지난 작성 시간으로 예상 시간을 보여 준다.
const REPORT_TIME_KEY = "inksight.reportDraftMs"; // 이 브라우저에서 최근 작성에 걸린 시간들(ms)
const REPORT_TIME_KEEP = 5; // 최근 몇 번의 평균을 쓸지
// 기록이 없을 때의 예상 시간. 2026-12-21 실제 AI(gpt-4.1-mini, 보고서 프롬프트 v7)로 반응 14개 검사의 초안을 만드는 데 22.1초 걸렸다
const DEFAULT_REPORT_MS = 22000;

const recentReportTimes = () => {
  try {
    const list = JSON.parse(localStorage.getItem(REPORT_TIME_KEY) || "[]");
    return Array.isArray(list) ? list.filter((n) => Number.isFinite(n) && n > 0) : [];
  } catch {
    return [];
  }
};
const expectedReportMs = () => {
  const list = recentReportTimes();
  return list.length ? Math.round(list.reduce((a, b) => a + b, 0) / list.length) : DEFAULT_REPORT_MS;
};
const rememberReportMs = (ms) => {
  try {
    localStorage.setItem(REPORT_TIME_KEY, JSON.stringify([...recentReportTimes(), ms].slice(-REPORT_TIME_KEEP)));
  } catch {
    // 저장 공간을 쓸 수 없으면 다음에도 기본값을 쓴다
  }
};

// 값 표시: {left, right} → "7:4", 특수지표 → "음성 (4개 일치)", 목록 → "W, D"
const fmt = (v) =>
  v === null || v === undefined ? "-"
  : Array.isArray(v) ? v.join(", ")
  : typeof v !== "object" ? String(v)
  : "left" in v ? `${v["left"]}:${v["right"]}`
  : "positive" in v ? (v["positive"] ? "양성" : "음성") + (v["score"] != null ? ` (${v["score"]}개 일치)` : "")
  : Object.entries(v).map(([a, b]) => `${a} ${b}`).join(", ");

const fmtKey = (v) =>
  v instanceof Object && "positive" in v
    ? v["score"] != null ? `${v["score"]}${v["positive"] ? " (해당)" : ""}` : v["positive"] ? "해당" : "해당 없음"
    : fmt(v);

// ② 구조적 요약. 프로그램이 계산한 값이며, 임상심리사가 값을 직접 고칠 수 있다.
export default function SummarySection({ doc, setDoc, busy, run }) {
  const toast = useToast();
  const [full, setFull] = useState(false);
  const [edits, setEdits] = useState({});
  const [drafting, setDrafting] = useState(null); // 보고서 초안 작성 진행 창: { startedAt, expectedMs }
  const summary = doc.summary;
  const editing = doc.state === "SUMMARY";
  const reached = summary && ["SUMMARY", "REPORT", "COMPLETE"].includes(doc.state);

  useEffect(() => {
    setEdits({});
  }, [summary]);

  const dirty = Object.keys(edits).length > 0;
  useLeaveWarning(editing && dirty, "저장하지 않은 고친 값이 있습니다. 저장하지 않고 이동할까요?");

  const payload = () => buildPayload(edits, summary);

  const saveEdits = () =>
    run(async () => {
      setDoc(await api.saveSummary(doc.id, payload(), doc.recordVersion));
      toast("고친 값을 저장했습니다.");
    });

  const confirm = () => {
    askNotifyPermission(); // 다른 탭에서 기다려도 끝나면 알려 줄 수 있게 허용을 묻는다
    const drafted = () => notify("보고서 초안이 만들어졌습니다", "화면에서 확인해 주세요.");
    return run(async () => {
      let seen = doc.recordVersion;
      let startedAt;
      let updated;
      try {
        if (dirty) {
          const saved = await api.saveSummary(doc.id, payload(), seen);
          setDoc(saved); // 초안 작성이 실패해도 다시 누를 수 있게 새 번호를 갖는다
          seen = saved.recordVersion;
        }
        startedAt = Date.now();
        setDrafting({ startedAt, expectedMs: expectedReportMs() });
        updated = await api.confirmSummary(doc.id, seen);
      } catch (e) {
        // 서버는 초안을 만들었는데 응답만 못 받았을 수 있다. 다음 단계로 넘어가 있으면 그 상태를 보여 준다.
        // 아직 이 단계면 화면의 고친 값이 지워지지 않게 그대로 둔다.
        const latest = await api.getAnalysis(doc.id).catch(() => null);
        if (!latest || latest.state === "SUMMARY") {
          notify("보고서 초안을 만들지 못했습니다", "화면에서 확인해 주세요.");
          throw e;
        }
        drafted();
        setDoc(latest);
        toast("이미 만들어진 보고서 초안을 불러왔습니다.");
        return;
      } finally {
        setDrafting(null);
      }
      rememberReportMs(Date.now() - startedAt); // 성공한 작성 시간만 다음 예상에 쓴다
      setDoc(updated);
      toast("점수를 확정했습니다. 보고서 초안을 만들었습니다.");
      drafted();
    });
  };

  const overriddenCells = summary?.overridden || [];
  const reset = () => {
    if (!window.confirm("직접 고친 값을 모두 버리고 부호로 다시 계산합니다. 계속할까요?")) return;
    run(async () => {
      setDoc(await api.resetSummary(doc.id, doc.recordVersion));
      toast("계산값으로 되돌렸습니다.");
    });
  };

  // 저장해 둔 직접 고친 값의 이름 옆 표시
  const mark = (category, k) =>
    overriddenCells.includes(`${category}.${k}`) && (
      <>
        {" "}
        <span role="img" aria-label="직접 고친 값" title="직접 고친 값">✎</span>
      </>
    );

  const reopen = () => {
    if (!window.confirm("점수를 다시 고칩니다. 점수를 다시 확정하면 보고서 초안을 새로 만들고, 지금 고친 보고서 글은 바뀝니다." +
          (doc.state === "COMPLETE" ? " 작성 완료도 취소됩니다." : "") +
          " 계속할까요?")) return;
    run(async () => setDoc(await api.reopenSummary(doc.id)));
  };

  const cell = (category, k, group) => {
    const original = summary[category]?.[k];
    const value = edits[category]?.[k] ?? original; // 저장 전에 고친 값은 접은 표에도 보인다
    const overridden = edits[category]?.[k] !== undefined || overriddenCells.includes(`${category}.${k}`);
    if (editing && full && (!(original instanceof Object) || "left" in original)) {
      const shown = edits[category]?.[k] ?? "";
      return (
        <input
          className={`${styles.vInput} ${overridden ? styles.edited : ""}`}
          aria-label={`${group} ${k}${overridden ? ", 고친 값" : ""}`}
          value={shown}
          placeholder={fmt(original)}
          disabled={busy} // 저장·확정 중 넣은 값은 응답이 오면 지워지므로 막는다
          onChange={(e) => {
            const next = { ...edits, [category]: { ...edits[category] } };
            if (e.target.value === "") delete next[category][k];
            else next[category][k] = e.target.value;
            if (Object.keys(next[category]).length === 0) delete next[category];
            setEdits(next);
          }}
        />
      );
    }
    return (
      <span className={`${styles.v} ${isPositive(original) ? styles.yes : ""} ${overridden ? styles.edited : ""}`} title={original?.met?.length ? `일치한 항목\n${original.met.join("\n")}` : undefined}>
        {full ? fmt(value) : fmtKey(value)}
        {overridden && <span className="sr-only"> (고친 값)</span>}
      </span>
    );
  };

  return (
    <>
    {drafting && (
      <AiProgress
        title="AI가 보고서 초안을 작성하고 있습니다"
        expectedMs={drafting.expectedMs}
        receivedAt={drafting.startedAt}
        estimated
      />
    )}
    <section
      id="summary"
      data-locked={reached ? undefined : "1"}
      className={`sec ${styles.anchor} ${!reached ? styles.lock : doc.state !== "SUMMARY" ? styles.done : ""}`}
    >
      <div className={styles.secH}>
        <span className={styles.num}>2</span>
        <h2>구조적 요약</h2>
        <span className="pill p-prog">프로그램 계산 · AI 사용 안 함</span>
        <span className="sp" />
        {reached && (
          <button className="btn sm" onClick={() => setFull(!full)}>
            {full ? "전체 표 접기" : "전체 표 펼치기"}
          </button>
        )}
      </div>

      {!reached && (
        <div className={styles.secB}>
          <div className={styles.locked}>부호를 모두 확정하면 여기에 구조적 요약이 계산됩니다.</div>
        </div>
      )}

      {reached && (
        <div className={styles.secB}>
          {summary["note"] && (
            <ul className={styles.notes}>
              <li>{summary["note"]}</li>
            </ul>
          )}

          {!full && (
            <div className={styles.keyRow}>
              {KEY_BOXES.map(([title, category, keys]) => (
                <div key={title} className={styles.kbox}>
                  <h5>{title}</h5>
                  {keys.map((k) => (
                    <div key={k} className={styles.kv}>
                      <span>{k}{mark(category, k)}</span>
                      {cell(category, k, title)}
                    </div>
                  ))}
                </div>
              ))}
            </div>
          )}

          {full && (
            <>
              {editing && (
                <p className="ex" style={{ margin: "0 0 10px" }}>
                  확정한 부호를 세어 계산한 전체 표입니다. 칸에 값을 넣으면 계산값 대신 그 값을 씁니다. 고친 값은 노란색이고,
                  저장한 뒤에는 이름 옆에 ✎ 표시가 붙습니다.
                </p>
              )}
              <UpperTables upper={summary} />
              <div className={styles.sheet}>
                {GROUPS.map(([title, category, keys]) => (
                  <div key={title} className={styles.sb}>
                    <h6>{title}</h6>
                    {keys.map((k) => (
                      <div key={k} className={styles.p}>
                        <span>{k}{mark(category, k)}</span>
                        {cell(category, k, title)}
                      </div>
                    ))}
                  </div>
                ))}
              </div>
            </>
          )}
        </div>
      )}

      {reached && (
        <div className={styles.secF}>
          {editing ? (
            <>
              <span className={styles.note}>점수를 확정하면 AI가 아래에 보고서 초안을 작성합니다.</span>
              {overriddenCells.length > 0 && (
                <button className="btn sm" disabled={busy} onClick={reset}>
                  계산값으로 되돌리기
                </button>
              )}
              {dirty && (
                <button className="btn sm" disabled={busy} onClick={saveEdits}>
                  고친 값 저장
                </button>
              )}
              <button className="btn pri" disabled={busy} onClick={confirm}>
                점수 확정
              </button>
            </>
          ) : (
            <>
              <span className={styles.note}>✓ 점수 확정됨 · 보고서를 쓰는 동안 위 점수를 계속 볼 수 있습니다.</span>
              {(doc.state === "REPORT" || doc.state === "COMPLETE") && (
                <button className="btn sm" disabled={busy} onClick={reopen}>
                  점수 다시 고치기
                </button>
              )}
            </>
          )}
        </div>
      )}
    </section>
    </>
  );
}

function Pairs({ title, map, cols = 1 }) {
  return (
    <div className={styles.sb}>
      <h6>{title}</h6>
      <div className={styles.pairGrid} style={{ gridTemplateColumns: `repeat(${cols}, 1fr)` }}>
        {Object.entries(map || {}).map(([k, v]) =>
          // 안에 항목이 더 있는 값(location 의 DQ 등)은 하위 항목을 한 줄씩 들여 써서 보여준다
          v instanceof Object && !Array.isArray(v) && !("left" in v) && !("positive" in v) ? (
            <div key={k} style={{ gridColumn: "1 / -1" }}>
              <div className={styles.p}>
                <span>{k}</span>
              </div>
              {Object.entries(v).map(([sk, sv]) => (
                <div key={sk} className={styles.p} style={{ paddingLeft: 12 }}>
                  <span>{sk}</span>
                  <span className={styles.v}>{fmt(sv)}</span>
                </div>
              ))}
            </div>
          ) : (
            <div key={k} className={styles.p}>
              <span>{k}</span>
              <span className={styles.v}>{fmt(v)}</span>
            </div>
          )
        )}
      </div>
    </div>
  );
}

function UpperTables({ upper }) {
  if (!upper) return null;
  const determinants = upper["determinants"] || {};
  const fq = upper["fq"] || {};
  const groups = Object.keys(fq);
  const levels = groups.length ? Object.keys(fq[groups[0]]) : [];
  return (
    <div className={styles.upper}>
      <Pairs title="반응영역" map={upper["location"]} />
      <div className={styles.sb}>
        <h6>형태질</h6>
        <table className={styles.ftab}>
          <thead>
            <tr>
              <th />
              {groups.map((g) => (
                <th key={g}>{g}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {levels.map((l) => (
              <tr key={l}>
                <td>{l}</td>
                {groups.map((g) => (
                  <td key={g}>{fq[g][l]}</td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className={styles.sb}>
        <h6>결정인</h6>
        <div className="ex" style={{ margin: "6px 0 2px", fontWeight: 600 }}>혼합</div>
        {determinants["blends"]?.length ? (
          determinants["blends"].map((b, i) => (
            <div key={i} className={styles.p}>
              <span>{b}</span>
            </div>
          ))
        ) : (
          <div className="ex">없음</div>
        )}
        <div className="ex" style={{ margin: "10px 0 2px", fontWeight: 600 }}>단일</div>
        <div className={styles.pairGrid} style={{ gridTemplateColumns: "repeat(2, 1fr)" }}>
          {Object.entries(determinants["single"] || {}).map(([k, v]) => (
            <div key={k} className={styles.p}>
              <span>{k}</span>
              <span className={styles.v}>{fmt(v)}</span>
            </div>
          ))}
        </div>
        <div className="ex" style={{ margin: "10px 0 2px", fontWeight: 600 }}>쌍반응</div>
        <div className={styles.p}>
          <span>(2)</span>
          <span className={styles.v}>{fmt(determinants["pair"])}</span>
        </div>
      </div>
      <Pairs title="반응내용" map={upper["contents"]} cols={3} />
      <Pairs title="접근방식" map={upper["approach"]} cols={1} />
      <Pairs title="특수점수" map={upper["specialScores"]} cols={2} />
    </div>
  );
}