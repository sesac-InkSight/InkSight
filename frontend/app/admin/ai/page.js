"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import AdminFrame from "@/components/AdminFrame";
import { useToast } from "@/components/Toast";
import { useLatest } from "@/lib/useLatest";
import { api } from "@/lib/api";
import styles from "@/components/Board.module.css";
import ai from "./ai.module.css";
import ChangeList from "./ChangeList";
import { FieldChart, TrendChart, VersionChart } from "./AccuracyCharts";

const pct = (r) => (r == null || r.rate == null ? "-" : `${Math.round(r.rate * 100)}%`);

// 비율 표: 이름, 비율 막대, 건수
function RateTable({ title, rows, countLabel, note }) {
  return (
    <section className={ai.box}>
      <h2>{title}</h2>
      {note && <p className={ai.note}>{note}</p>}
      {!rows || rows.length === 0 ? (
        <p className={styles.empty}>기록이 없습니다.</p>
      ) : (
        <table>
          <thead>
            <tr>
              <th>구분</th>
              <th style={{ width: "45%" }}>{countLabel}</th>
              <th>건수</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.label}>
                <td>{r.label}</td>
                <td>
                  <div className={ai.bar}>
                    <span style={{ width: `${(r.rate || 0) * 100}%` }} />
                    <b>{pct(r)}</b>
                  </div>
                </td>
                <td>
                  {r.count} / {r.total}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}

// 관리자 AI 정확도: 임상심리사가 AI 초안을 얼마나 고쳤는지(ai_feedback, 반응마다 마지막 확정 기준)
export default function AdminAiPage() {
  const toast = useToast();
  const [filter, setFilter] = useState({ from: "", to: "", model: "", promptVersion: "" });
  const [stats, setStats] = useState(null);
  const [error, setError] = useState("");
  const form = useRef(null);

  const next = useLatest();
  const load = useCallback(
    async (f) => {
      const fresh = next();
      try {
        setError("");
        const res = await api.aiAccuracy(f);
        // 목록은 입력 중인 값이 아니라 통계를 조회한 조건을 따른다
        if (fresh()) setStats({ ...res, filter: f });
      } catch (e) {
        if (!fresh()) return;
        setStats(null);
        setError(e.message);
      }
    },
    [] // eslint-disable-line react-hooks/exhaustive-deps
  );

  useEffect(() => {
    load({});
  }, [load]);

  const set = (k) => (e) => setFilter({ ...filter, [k]: e.target.value });
  const search = (e) => {
    e.preventDefault();
    load(filter);
  };
  const download = async () => {
    // 내려받기 버튼은 폼 밖이라 날짜 검사를 직접 부른다
    if (!form.current.reportValidity()) return;
    try {
      await api.downloadAiFeedback(filter);
    } catch (e) {
      toast(e.message, "error");
    }
  };

  return (
    <AdminFrame>
      <div className={styles.head}>
        <h1>AI 정확도</h1>
        <span className="sp" />
        <button className="btn sm" onClick={download} title="오류 분석·few-shot 후보 추출용 (ai-server/eval/feedback_report.py)">
          기록 내려받기
        </button>
      </div>

      <form ref={form} className={ai.filter} onSubmit={search}>
        <label>
          시작일 <input type="date" value={filter.from} max={filter.to} onChange={set("from")} />
        </label>
        <label>
          종료일 <input type="date" value={filter.to} min={filter.from} onChange={set("to")} />
        </label>
        <label>
          모델 <input value={filter.model} onChange={set("model")} placeholder="전체" />
        </label>
        <label>
          프롬프트 버전 <input type="number" min="1" value={filter.promptVersion} onChange={set("promptVersion")} placeholder="전체" />
        </label>
        <button className="btn pri sm">조회</button>
      </form>

      {error && <p className={styles.empty}>{error}</p>}
      {stats && (
        <>
          <div className={ai.cards}>
            <div className={ai.main}>
              <span>칸 정확도 (10칸 중 고치지 않은 칸)</span>
              <b>{stats.cellAccuracy?.rate == null ? "-" : `${Math.round(stats.cellAccuracy.rate * 1000) / 10}%`}</b>
            </div>
            <div>
              <span>확정한 반응</span>
              <b>{stats.total}</b>
            </div>
            <div>
              <span>수락률 (고치지 않고 확정)</span>
              <b>{pct(stats.accepted)}</b>
            </div>
            <div>
              <span>AI 제안 없음</span>
              <b>{pct(stats.noSuggestion)}</b>
            </div>
            <div>
              <span>규칙 불일치</span>
              <b>{pct(stats.ruleIssues)}</b>
            </div>
          </div>
          <p className={ai.note}>
            칸 정확도는 AI가 낸 부호 10칸(반응영역, S, 발달질, 결정인, 형태질, 쌍반응, 반응내용, 평범반응, Z, 특수점수)을 하나씩 비교해, 임상심리사가
            고치지 않은 칸의 비율입니다. AI 제안이 없던 반응은 빼고 셉니다. 수락률은 진짜 정확도가 아닙니다. 틀린 답도 수락될 수 있으므로 정답 세트 평가 점수와 함께 봅니다. 같은 반응을 여러 번
            확정했으면 마지막 확정만 셉니다.
          </p>

          <TrendChart points={stats.trend} unit={stats.trendUnit} overall={stats.cellAccuracy?.rate} />
          <div className={ai.grid}>
            <VersionChart rows={stats.versionCells} />
            <FieldChart rows={stats.fieldAccuracy} />
          </div>

          <div className={ai.grid}>
            <RateTable title="모델·프롬프트 버전별 수락률" rows={stats.versions} countLabel="수락률" note="개선 효과 비교" />
            <RateTable
              title="확신도별 수락률"
              rows={stats.confidence}
              countLabel="수락률"
              note="확신도가 높을수록 수락률도 높아야 확신도를 믿을 수 있습니다."
            />
            <RateTable title="카드별 수정률" rows={stats.cards} countLabel="고친 비율" />
          </div>

          <section className={ai.box}>
            <h2>자주 고친 방향</h2>
            <p className={ai.note}>
              맨 위부터 한 가지씩 고칩니다: 프로그램 규칙으로 옮기기 → 프롬프트 규칙 설명 보강 → 전문가가 확인한 사례를 few-shot으로
              추가. 새 프롬프트는 정답 세트로 점수가 떨어지지 않는지 확인한 뒤 배포합니다.
            </p>
            {stats.directions.length === 0 ? (
              <p className={styles.empty}>고친 기록이 없습니다.</p>
            ) : (
              <table>
                <thead>
                  <tr>
                    <th>항목</th>
                    <th>AI 값</th>
                    <th>확정 값</th>
                    <th>건수</th>
                    <th>고친 사람 수</th>
                  </tr>
                </thead>
                <tbody>
                  {stats.directions.map((d, i) => (
                    <tr key={i}>
                      <td>{d.field}</td>
                      <td className={ai.code}>{d.ai}</td>
                      <td className={ai.code}>{d.fin}</td>
                      <td>{d.count}</td>
                      <td>{d.users}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </section>

          <ChangeList
            key={JSON.stringify(stats.filter)}
            filter={stats.filter}
            fields={stats.fieldAccuracy.map((f) => f.label)}
          />

          <RateTable
            title="사람별 비중"
            rows={stats.users}
            countLabel="비중"
            note="한두 사람이 기록을 많이 내면 그 사람의 습관이 AI 개선에 옮겨 갑니다."
          />
        </>
      )}
    </AdminFrame>
  );
}
