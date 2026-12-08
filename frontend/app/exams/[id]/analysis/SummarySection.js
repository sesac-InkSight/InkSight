"use client";

import { useEffect, useState } from "react";
import { useToast } from "@/components/Toast";
import { api } from "@/lib/api";
import styles from "./analysis.module.css";

const KEY_BOXES = [
  ["핵심", ["R", "L", "EB", "EA", "D", "Adj D"]],
  ["중재", ["XA%", "WDA%", "X+%", "X-%", "P"]],
  ["정서", ["FC:CF+C", "SumC':WSumC", "Afr", "Blends:R"]],
  ["대인관계", ["COP", "AG", "GHR:PHR", "Pure H", "Isol Index"]],
  ["특수지표", ["S-CON", "PTI", "DEPI", "CDI", "HVI", "OBS"]],
];

const GROUPS = [
  ["핵심 (Core)", ["R", "L", "EB", "EA", "EBPer", "eb", "es", "D", "Adj es", "Adj D", "FM", "m", "SumC'", "SumT", "SumV", "SumY"]],
  ["관념 (Ideation)", ["a:p", "Ma:Mp", "2AB+Art+Ay", "MOR", "Sum6", "Lv2", "WSum6", "M-", "Mnone"]],
  ["정서 (Affect)", ["FC:CF+C", "Pure C", "SumC':WSumC", "Afr", "S", "Blends:R", "CP"]],
  ["중재 (Mediation)", ["XA%", "WDA%", "X-%", "S-", "P", "X+%", "Xu%"]],
  ["처리 (Processing)", ["Zf", "ZSum", "Zest", "Zd", "W:D:Dd", "W:M", "PSV", "DQ+", "DQv"]],
  ["대인관계 (Interpersonal)", ["COP", "AG", "GHR:PHR", "a:p", "Food", "SumT", "Human Cont", "Pure H", "PER", "Isol Index"]],
  ["자기지각 (Self-perception)", ["3r+(2)/R", "Fr+rF", "SumV", "FD", "An+Xy", "MOR", "H:(H)+Hd+(Hd)"]],
  ["특수지표", ["PTI", "DEPI", "CDI", "S-CON", "HVI", "OBS"]],
];

const isPositive = (v) => typeof v === "string" && (v.includes("(해당)") || v === "해당");

// ② 구조적 요약. 프로그램이 계산한 값이며, 임상심리사가 값을 직접 고칠 수 있다.
export default function SummarySection({ doc, setDoc, busy, run }) {
  const toast = useToast();
  const [full, setFull] = useState(false);
  const [edits, setEdits] = useState({});
  const summary = doc.summary;
  const editing = doc.state === "SUMMARY";
  const reached = summary && ["SUMMARY", "REPORT", "COMPLETE"].includes(doc.state);

  useEffect(() => {
    setEdits(summary ? { ...summary.overrides } : {});
  }, [summary]);

  const value = (k) => (summary.overrides?.[k] ?? summary.values?.[k]);
  const dirty = summary && JSON.stringify(edits) !== JSON.stringify(summary.overrides || {});

  const saveEdits = () =>
    run(async () => {
      setDoc(await api.saveSummary(doc.id, edits));
      toast("고친 값을 저장했습니다.");
    });

  const confirm = () =>
    run(async () => {
      if (dirty) await api.saveSummary(doc.id, edits);
      setDoc(await api.confirmSummary(doc.id));
      toast("점수를 확정했습니다. 보고서 초안을 만들었습니다.");
    });

  const reopen = () => {
    if (!window.confirm("점수를 다시 고칩니다. 점수를 다시 확정하면 보고서 초안을 새로 만들고, 지금 고친 보고서 글은 바뀝니다." +
          (doc.state === "COMPLETE" ? " 작성 완료도 취소됩니다." : "") +
          " 계속할까요?")) return;
    run(async () => setDoc(await api.reopenSummary(doc.id)));
  };

  const cell = (k) => {
    const original = summary.values?.[k];
    const overridden = summary.overrides?.[k] !== undefined;
    if (editing && full) {
      const shown = edits[k] ?? "";
      return (
        <input
          className={`${styles.vInput} ${edits[k] !== undefined && edits[k] !== "" ? styles.edited : ""}`}
          value={shown}
          placeholder={String(original ?? "")}
          onChange={(e) => {
            const next = { ...edits };
            if (e.target.value === "") delete next[k];
            else next[k] = e.target.value;
            setEdits(next);
          }}
        />
      );
    }
    return (
      <span className={`${styles.v} ${isPositive(value(k)) ? styles.yes : ""} ${overridden ? styles.edited : ""}`} title={overridden ? `계산값 ${original}` : undefined}>
        {String(value(k) ?? "-")}
      </span>
    );
  };

  return (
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
          {summary.notes?.length > 0 && (
            <ul className={styles.notes}>
              {summary.notes.map((n, i) => (
                <li key={i}>{n}</li>
              ))}
            </ul>
          )}

          {!full && (
            <div className={styles.keyRow}>
              {KEY_BOXES.map(([title, keys]) => (
                <div key={title} className={styles.kbox}>
                  <h5>{title}</h5>
                  {keys.map((k) => (
                    <div key={k} className={styles.kv}>
                      <span>{k}</span>
                      {cell(k)}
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
                  확정한 부호를 세어 계산한 전체 표입니다. 칸에 값을 넣으면 계산값 대신 그 값을 씁니다(빈 칸은 계산값). 고친 값은
                  노란색으로 표시됩니다.
                </p>
              )}
              <UpperTables upper={summary.values["상단부"]} />
              <div className={styles.sheet}>
                {GROUPS.map(([title, keys]) => (
                  <div key={title} className={styles.sb}>
                    <h6>{title}</h6>
                    {keys.map((k) => (
                      <div key={k} className={styles.p}>
                        <span>{k}</span>
                        {cell(k)}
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
  );
}

function Pairs({ title, map, cols = 1 }) {
  return (
    <div className={styles.sb}>
      <h6>{title}</h6>
      <div className={styles.pairGrid} style={{ gridTemplateColumns: `repeat(${cols}, 1fr)` }}>
        {Object.entries(map || {}).map(([k, v]) => (
          <div key={k} className={styles.p}>
            <span>{k}</span>
            <span className={styles.v}>{String(v)}</span>
          </div>
        ))}
      </div>
    </div>
  );
}

function UpperTables({ upper }) {
  if (!upper) return null;
  const fq = upper["형태질"] || {};
  const groups = Object.keys(fq);
  const levels = groups.length ? Object.keys(fq[groups[0]]) : [];
  return (
    <div className={styles.upper}>
      <Pairs title="반응영역" map={upper["반응영역"]} />
      <Pairs title="발달질 (DQ)" map={upper["발달질"]} />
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
        <h6 style={{ marginTop: 10 }}>혼합반응</h6>
        <div className="ex">{upper["혼합반응"]?.length ? upper["혼합반응"].join(", ") : "없음"}</div>
        <h6 style={{ marginTop: 10 }}>쌍반응 (2)</h6>
        <div className="ex">{upper["쌍반응"]}</div>
      </div>
      <Pairs title="단일 결정인" map={upper["단일 결정인"]} cols={2} />
      <Pairs title="반응내용" map={upper["반응내용"]} cols={3} />
      <Pairs title="특수점수" map={upper["특수점수"]} cols={2} />
    </div>
  );
}
