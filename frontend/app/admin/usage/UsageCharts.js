"use client";

import { Bar, BarChart, CartesianGrid, Legend, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { Box, TipBox, axisTick, withAxisLabels } from "../ai/AccuracyCharts";
import ai from "../ai/ai.module.css";
import css from "./usage.module.css";
import { FEATURE, average, count, smallUsd } from "./format";

const DAYS = 30;
// 색은 기능을 따라간다. 색약으로도 구별되는 순서라 바꾸려면 함께 바꾼다
const COLOR = { CODING: "#257de0", REPORT: "#f47230", JUDGE: "#00b894", OCR: "#f2a600" };

const METRIC = {
  cost: { title: "금액", text: smallUsd, tick: (v) => `$${v.toFixed(2)}` },
  tokens: { title: "토큰", text: (n) => count(Math.round(n)), tick: count },
};

/** 날짜별 요청 1건 평균을 기능별로 쌓은 막대. metric은 cost 또는 tokens */
export function DailyChart({ days, metric }) {
  const { title, text, tick } = METRIC[metric];
  const data = withAxisLabels(
    days.slice(-DAYS).map((d) => ({
      date: d.date,
      ...Object.fromEntries(d.byFeature.map((t) => [t.label, average(t)[metric]])),
    }))
  );
  const used = Object.keys(FEATURE).filter((f) => data.some((d) => d[f] != null));
  return (
    <Box title={`날짜별 1건 평균 ${title}`} note={`그날 기능마다 1건에 든 평균입니다. AI를 쓴 최근 ${DAYS}일을 보여 줍니다.`} empty={data.length === 0}>
      <div className={ai.chart}>
        <ResponsiveContainer width="100%" height={260}>
          <BarChart data={data} margin={{ top: 8, right: 8, bottom: 4, left: 0 }}>
            <CartesianGrid stroke="var(--line)" vertical={false} />
            <XAxis dataKey="label" tick={axisTick} tickLine={false} axisLine={{ stroke: "var(--line)" }} minTickGap={16} />
            <YAxis tickFormatter={tick} tick={axisTick} tickLine={false} axisLine={false} width={64} />
            <Tooltip
              cursor={{ fill: "var(--accent)", fillOpacity: 0.06 }}
              content={({ active, payload }) => {
                if (!active || !payload?.length) return null;
                const d = payload[0].payload;
                return <TipBox title={d.date} lines={used.filter((f) => d[f] != null).map((f) => `${FEATURE[f]} ${text(d[f])}`)} />;
              }}
            />
            <Legend itemSorter={null} iconType="circle" iconSize={8} formatter={(name) => <span className={css.legend}>{name}</span>} />
            {used.map((f) => (
              <Bar
                key={f}
                dataKey={f}
                name={FEATURE[f]}
                stackId="day"
                fill={COLOR[f]}
                stroke="var(--card)"
                strokeWidth={1}
                maxBarSize={24}
                isAnimationActive={false}
              />
            ))}
          </BarChart>
        </ResponsiveContainer>
      </div>
      <details>
        <summary>표로 보기</summary>
        <table>
          <thead>
            <tr>
              <th>날짜</th>
              {used.map((f) => (
                <th key={f} className={css.num}>{FEATURE[f]}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {data.map((d) => (
              <tr key={d.date}>
                <td>{d.date}</td>
                {used.map((f) => (
                  <td key={f} className={css.num}>{d[f] == null ? "-" : text(d[f])}</td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </details>
    </Box>
  );
}

/** 기능별 요청 1건 평균: 금액 막대와 토큰 */
export function FeatureAverage({ rows }) {
  const data = rows.map((r) => ({ ...r, ...average(r) }));
  const max = Math.max(...data.map((r) => r.cost ?? 0));
  return (
    <Box title="기능별 1건 평균" note="쓴 토큰과 금액을 요청 수로 나눈 값입니다. 실패한 요청도 셉니다. 부호화 1건은 검사 한 건의 반응 전체입니다." empty={rows.length === 0}>
      <table>
        <thead>
          <tr>
            <th>기능</th>
            <th style={{ width: "40%" }}>평균 금액</th>
            <th className={css.num}>평균 입력 토큰</th>
            <th className={css.num}>평균 출력 토큰</th>
            <th className={css.num}>요청</th>
          </tr>
        </thead>
        <tbody>
          {data.map((r) => (
            <tr key={r.label}>
              <td>{FEATURE[r.label] || r.label}</td>
              <td>
                <div className={ai.bar}>
                  <span style={{ width: `${max > 0 ? ((r.cost ?? 0) / max) * 100 : 0}%` }} />
                  <b>{smallUsd(r.cost)}</b>
                </div>
              </td>
              <td className={css.num}>{count(Math.round(r.inputTokens / r.requests))}</td>
              <td className={css.num}>{count(Math.round(r.outputTokens / r.requests))}</td>
              <td className={css.num}>{count(r.requests)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </Box>
  );
}
