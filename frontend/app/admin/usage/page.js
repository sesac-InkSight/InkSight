"use client";

import { useCallback, useEffect, useState } from "react";
import AdminFrame from "@/components/AdminFrame";
import Pager from "@/components/Pager";
import { useToast } from "@/components/Toast";
import { useLatest } from "@/lib/useLatest";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";
import ai from "../ai/ai.module.css";
import css from "./usage.module.css";
import { FEATURE, count, smallUsd } from "./format";
import { DailyChart, FeatureAverage } from "./UsageCharts";

const STATUS = { SUCCEEDED: "성공", PARTIAL: "일부 실패", FAILED: "실패" };
const REASON = {
  QUOTA: "AI 사용 한도 초과",
  AI_UNAVAILABLE: "AI 서버 연결 실패 또는 전부 실패",
  AI_FAILED: "AI 결과를 받지 못함",
  NO_SUGGESTION: "AI 답을 받지 못한 반응이 있음",
  RECORD_CHANGED: "분석 중 검사 기록이 바뀜",
  ERROR: "프로그램 오류",
};

const usd = (n) => `${n < 0 ? "-" : ""}$${Math.abs(n).toLocaleString("en-US", { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
const time = (t) => t?.slice(0, 19).replace("T", " ");

function TotalTable({ title, label, rows }) {
  return (
    <section className={ai.box}>
      <h2>{title}</h2>
      {rows.length === 0 ? (
        <p className={styles.empty}>기록이 없습니다.</p>
      ) : (
        <table>
          <thead>
            <tr>
              <th>{label}</th>
              <th className={css.num}>요청</th>
              <th className={css.num}>입력 토큰</th>
              <th className={css.num}>출력 토큰</th>
              <th className={css.num}>금액</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.label}>
                <td>{r.label}</td>
                <td className={css.num}>{count(r.requests)}</td>
                <td className={css.num}>{count(r.inputTokens)}</td>
                <td className={css.num}>{count(r.outputTokens)}</td>
                <td className={css.num}>{smallUsd(r.costUsd)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}

function Budget({ data, onSaved }) {
  const toast = useToast();
  const [amount, setAmount] = useState(null); // 고치는 중이면 입력값
  const [busy, setBusy] = useState(false);
  const none = data.availableUsd == null;
  const ratio = none ? 0 : data.availableUsd > 0 ? data.usedUsd / data.availableUsd : 1;

  const save = async (e) => {
    e.preventDefault();
    setBusy(true);
    try {
      onSaved(await api.changeAiBudget({ availableUsd: Number(amount) }));
      setAmount(null);
      toast("금액을 저장했습니다.");
    } catch (err) {
      toast(err.message, "error");
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className={css.budget}>
      <div className={css.budgetHead}>
        <h2>쓸 수 있는 금액</h2>
        <span className="ex">
          {none ? "아직 정하지 않았습니다." : `${time(data.budgetChangedAt)} 기준${data.budgetChangedBy ? ` · ${data.budgetChangedBy}` : ""}`}
        </span>
        <span className="sp" />
        {amount == null && (
          <button type="button" className="btn sm" onClick={() => setAmount(none ? "" : String(Math.max(0, data.remainingUsd).toFixed(2)))}>
            금액 고치기
          </button>
        )}
      </div>
      {!none && (
        <>
          <div className={css.bar} role="img" aria-label={`쓸 수 있는 금액의 ${Math.round(ratio * 100)}% 사용`}>
            <span className={ratio >= 1 ? css.full : ""} style={{ width: `${Math.min(ratio, 1) * 100}%` }} />
          </div>
          <span className="ex">
            {usd(data.availableUsd)}에서 그 뒤로 ${data.usedUsd.toFixed(4)} 사용 ({Math.round(ratio * 100)}%)
          </span>
        </>
      )}
      {amount != null && (
        <form className={css.form} onSubmit={save}>
          <label>
            지금 쓸 수 있는 금액 (달러)
            <input
              type="number"
              min="0"
              max="99999999"
              step="0.01"
              required
              autoFocus
              value={amount}
              onChange={(e) => setAmount(e.target.value)}
            />
          </label>
          <button className="btn pri sm" disabled={busy}>
            {busy ? "저장 중…" : "저장"}
          </button>
          <button type="button" className="btn sm" disabled={busy} onClick={() => setAmount(null)}>
            취소
          </button>
          <span className="ex">저장한 때부터 쓴 금액을 빼서 남은 금액을 보여 줍니다.</span>
        </form>
      )}
    </section>
  );
}

// 관리자 AI 사용량: 토큰, 추정 금액, 남은 예산, 요청별 성공·실패(ai_usage)
export default function AdminUsagePage() {
  const [data, setData] = useState(null);
  const [list, setList] = useState(null);
  const [status, setStatus] = useState("");
  const [page, setPage] = useState(0);
  const [error, setError] = useState("");
  const next = useLatest();

  const load = useCallback(
    async () => {
      const fresh = next();
      try {
        const [summary, requests] = await Promise.all([api.aiUsage(), api.aiUsageRequests({ status, page })]);
        if (!fresh()) return;
        setData(summary);
        setList(requests);
        setError("");
      } catch (e) {
        if (fresh()) setError(e.message);
      }
    },
    [status, page] // eslint-disable-line react-hooks/exhaustive-deps
  );

  useEffect(() => {
    load();
    // 누군가 AI를 쓸 때마다 서버가 알려 준다. 보고 있지 않은 탭은 다시 볼 때 한 번만 고친다
    const stream = api.aiUsageStream();
    let stale = false;
    const refresh = () => {
      stale = document.hidden;
      if (!stale) load();
    };
    const shown = () => stale && refresh();
    stream.onmessage = refresh;
    document.addEventListener("visibilitychange", shown);
    return () => {
      stream.close();
      document.removeEventListener("visibilitychange", shown);
    };
  }, [load]);

  // 저장하기 전에 보낸 새로 고침이 늦게 와서 옛 금액으로 되돌리지 않게 한다
  const saved = (summary) => {
    next();
    setData(summary);
  };
  const choose = (s) => {
    setStatus(s);
    setPage(0);
  };

  return (
    <AdminFrame>
      <div className={styles.head}>
        <h1>AI 사용량</h1>
        <span className="sp" />
        <span className="ex">AI를 쓸 때마다 자동으로 바뀝니다</span>
      </div>
      <p className={css.note}>
        금액은 토큰 수에 단가를 곱한 추정값이라 실제 청구 금액과 조금 다를 수 있습니다.
        {data?.total.unpriced > 0 && ` 단가를 모르는 모델의 요청 ${count(data.total.unpriced)}건은 금액에서 빠졌습니다.`}
      </p>
      {error && <div className="error" role="alert">{error}</div>}
      {data && (
        <>
          <div className={css.cards}>
            <div className={`${css.main} ${data.remainingUsd < 0 ? css.over : ""}`}>
              <span>남은 금액</span>
              <b>{data.remainingUsd == null ? "-" : usd(data.remainingUsd)}</b>
              <small>{data.remainingUsd == null ? "쓸 수 있는 금액을 입력해 주세요" : data.remainingUsd < 0 ? "금액을 넘었습니다" : `${usd(data.availableUsd)} 중`}</small>
            </div>
            <div>
              <span>검사 1건 평균</span>
              <b>{data.exams ? smallUsd(data.total.costUsd / data.exams) : "-"}</b>
              <small>검사 {count(data.exams)}건에 {usd(data.total.costUsd)}</small>
            </div>
            <div>
              <span>입력 토큰</span>
              <b>{count(data.total.inputTokens)}</b>
              <small>그중 캐시 {count(data.total.cachedTokens)}</small>
            </div>
            <div>
              <span>출력 토큰</span>
              <b>{count(data.total.outputTokens)}</b>
            </div>
            <div>
              <span>AI 요청 {count(data.total.requests)}건</span>
              <b>성공 {count(data.succeeded)}</b>
              <small>
                일부 실패 {count(data.partial)} · 실패 {count(data.failed)}
              </small>
            </div>
          </div>
          <Budget data={data} onSaved={saved} />
          <FeatureAverage rows={data.byFeature} />
          <div className={ai.grid}>
            <DailyChart days={data.byDay} metric="cost" />
            <DailyChart days={data.byDay} metric="tokens" />
          </div>
          <div className={ai.grid}>
            <TotalTable title="기능별 합계" label="기능" rows={data.byFeature.map((r) => ({ ...r, label: FEATURE[r.label] || r.label }))} />
            <TotalTable title="이용자별 합계" label="이용자" rows={data.byUser} />
            <TotalTable title="모델별 합계" label="모델" rows={data.byModel} />
          </div>
        </>
      )}

      {list && (
        <>
          <div className={styles.head}>
            <h1>요청 기록</h1>
            <span className="sp" />
            <div className={styles.tabs}>
              {[["", "전체"], ...Object.entries(STATUS)].map(([key, name]) => (
                <button
                  key={key}
                  type="button"
                  className={`btn sm ${status === key ? styles.on : ""}`}
                  aria-pressed={status === key}
                  onClick={() => choose(key)}
                >
                  {name}
                </button>
              ))}
            </div>
          </div>
          <div className="sec">
            <table>
              <thead>
                <tr>
                  <th>시각</th>
                  <th>기능</th>
                  <th>이용자</th>
                  <th>검사 번호</th>
                  <th>결과</th>
                  <th className={css.num}>성공한 반응</th>
                  <th className={css.num}>입력 토큰</th>
                  <th className={css.num}>출력 토큰</th>
                  <th className={css.num}>금액</th>
                  <th className={css.num}>걸린 시간</th>
                </tr>
              </thead>
              <tbody>
                {list.items.map((r) => (
                  <tr key={r.id}>
                    <td className="ex">{time(r.createdAt)}</td>
                    <td>{FEATURE[r.feature] || r.feature}</td>
                    <td>{r.user}</td>
                    <td>{r.examId}</td>
                    <td>
                      {STATUS[r.status]}
                      {r.errorCode && <div className="ex">{REASON[r.errorCode] || r.errorCode}</div>}
                    </td>
                    <td className={css.num}>
                      {r.feature === "CODING" ? `${r.totalCount - r.failedCount} / ${r.totalCount}` : "-"}
                    </td>
                    <td className={css.num}>{count(r.inputTokens)}</td>
                    <td className={css.num}>{count(r.outputTokens)}</td>
                    <td className={css.num}>{smallUsd(r.costUsd)}</td>
                    <td className={css.num}>{r.elapsedMs ? `${Math.round(r.elapsedMs / 1000)}초` : "-"}</td>
                  </tr>
                ))}
                {list.items.length === 0 && (
                  <tr>
                    <td colSpan={10}>기록이 없습니다.</td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
          <Pager data={list} page={page} setPage={setPage} />
        </>
      )}
    </AdminFrame>
  );
}
