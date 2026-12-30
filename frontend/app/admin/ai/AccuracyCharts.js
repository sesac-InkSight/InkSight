"use client";

import {
  Bar,
  BarChart,
  CartesianGrid,
  LabelList,
  Line,
  LineChart,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from "recharts";
import ai from "./ai.module.css";

// 그래프 색은 globals.css를 따른다. 한 계열만 그리므로 강조색 하나. 글자는 글자색(계열 색을 쓰지 않음)
const ACCENT = "var(--accent)";
const GRID = "var(--line)";
const MUTED = "var(--muted)";
const TEXT = "var(--text)";

const pctText = (v) => (v == null ? "-" : `${Math.round(v * 1000) / 10}%`);
export const axisTick = { fill: MUTED, fontSize: 12 };

export function Box({ title, note, children, empty }) {
  return (
    <section className={ai.box}>
      <h2>{title}</h2>
      {note && <p className={ai.note}>{note}</p>}
      {empty ? <p className={ai.empty}>기록이 없습니다.</p> : children}
    </section>
  );
}

export function TipBox({ title, lines }) {
  return (
    <div className={ai.tip}>
      <b>{title}</b>
      {lines.map((l) => (
        <div key={l}>{l}</div>
      ))}
    </div>
  );
}

// y축 아래쪽: 값이 몰려 있으면 0부터 그리지 않고 10% 단위로 내려 보여 준다(선 그래프만)
function lowerBound(values) {
  const min = Math.min(...values.filter((v) => v != null));
  return Number.isFinite(min) ? Math.max(0, Math.floor(min * 10 - 1) / 10) : 0;
}

// 가로축 글자: 월-일. 기간이 두 해에 걸치면 같은 날짜가 헷갈리지 않게 연-월-일로 쓴다
export function withAxisLabels(points = []) {
  const manyYears = new Set(points.map((p) => p.date.slice(0, 4))).size > 1;
  return points.map((p) => ({ ...p, label: p.date.slice(manyYears ? 2 : 5) }));
}

// 그래프의 값을 화면 읽기 프로그램과 키보드로도 읽을 수 있게 표로도 둔다(접어 둠)
export function TrendTable({ points, unit }) {
  return (
    <details>
      <summary>표로 보기</summary>
      <table>
        <thead>
          <tr>
            <th>{unit === "week" ? "주 시작일" : "날짜"}</th>
            <th>칸 정확도</th>
            <th>확정한 반응</th>
            <th>고치지 않은 칸</th>
          </tr>
        </thead>
        <tbody>
          {points.map((p) => (
            <tr key={p.date}>
              <td>{p.date}</td>
              <td>{pctText(p.rate)}</td>
              <td>{p.responses}</td>
              <td>
                {p.kept} / {p.cells}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </details>
  );
}

/** 칸 정확도 날짜별 추세 (선 하나, y축 하나). 반응 수는 툴팁에 */
export function TrendChart({ points, unit, overall }) {
  const data = withAxisLabels(points ?? []);
  const unitName = unit === "week" ? "주" : "일";
  return (
    <Box
      title={`칸 정확도 추세 (${unitName} 단위)`}
      note="칸 정확도 = AI 초안에서 고치지 않은 칸 ÷ (AI 제안이 있던 반응 × 10칸). 점 하나가 그 날(주)에 확정한 반응입니다. 반응 수가 적은 날은 크게 흔들립니다."
      empty={data.length === 0}
    >
      <div className={ai.chart}>
        <ResponsiveContainer width="100%" height={260}>
          <LineChart data={data} margin={{ top: 16, right: 24, bottom: 4, left: 0 }}>
            <CartesianGrid stroke={GRID} vertical={false} />
            <XAxis dataKey="label" tick={axisTick} tickLine={false} axisLine={{ stroke: GRID }} minTickGap={16} />
            <YAxis
              domain={[lowerBound(data.map((d) => d.rate)), 1]}
              tickFormatter={(v) => `${Math.round(v * 100)}%`}
              tick={axisTick}
              tickLine={false}
              axisLine={false}
              width={48}
            />
            {overall != null && (
              <ReferenceLine
                y={overall}
                stroke={MUTED}
                strokeDasharray="4 4"
                label={{ value: `기간 전체 ${pctText(overall)}`, position: "insideTopRight", fill: MUTED, fontSize: 12 }}
              />
            )}
            <Tooltip
              cursor={{ stroke: MUTED, strokeDasharray: "3 3" }}
              content={({ active, payload }) => {
                if (!active || !payload?.length) return null;
                const p = payload[0].payload;
                return (
                  <TipBox
                    title={unit === "week" ? `${p.date} 주` : p.date}
                    lines={[`칸 정확도 ${pctText(p.rate)}`, `확정한 반응 ${p.responses}개`, `고치지 않은 칸 ${p.kept} / ${p.cells}`]}
                  />
                );
              }}
            />
            <Line
              type="linear"
              dataKey="rate"
              stroke={ACCENT}
              strokeWidth={2}
              dot={{ r: 4, fill: ACCENT, stroke: "var(--card)", strokeWidth: 2 }}
              activeDot={{ r: 6, fill: ACCENT, stroke: "var(--card)", strokeWidth: 2 }}
              isAnimationActive={false}
            />
          </LineChart>
        </ResponsiveContainer>
      </div>
      <TrendTable points={data} unit={unit} />
    </Box>
  );
}

/** 가로 막대(0~100%). rows: [{label, rate, count, total}] */
function RateBars({ rows, unitLabel, labelWidth }) {
  const data = (rows || []).map((r) => ({ ...r, pct: r.rate == null ? 0 : r.rate }));
  const height = Math.max(120, data.length * 34 + 30);
  return (
    <div className={ai.chart}>
      <ResponsiveContainer width="100%" height={height}>
        <BarChart data={data} layout="vertical" margin={{ top: 4, right: 56, bottom: 4, left: 0 }} barCategoryGap={8}>
          <CartesianGrid stroke={GRID} horizontal={false} />
          <XAxis
            type="number"
            domain={[0, 1]}
            ticks={[0, 0.25, 0.5, 0.75, 1]}
            tickFormatter={(v) => `${v * 100}%`}
            tick={axisTick}
            tickLine={false}
            axisLine={{ stroke: GRID }}
          />
          <YAxis
            type="category"
            dataKey="label"
            width={labelWidth}
            tick={{ fill: TEXT, fontSize: 12.5 }}
            tickLine={false}
            axisLine={false}
          />
          <Tooltip
            cursor={{ fill: ACCENT, fillOpacity: 0.06 }}
            content={({ active, payload }) => {
              if (!active || !payload?.length) return null;
              const r = payload[0].payload;
              const lines = [`칸 정확도 ${pctText(r.rate)}`, `${unitLabel} ${r.count} / ${r.total}`];
              if (r.responses != null) lines.splice(1, 0, `확정한 반응 ${r.responses}개`);
              return <TipBox title={r.label} lines={lines} />;
            }}
          />
          <Bar dataKey="pct" fill={ACCENT} radius={[0, 4, 4, 0]} maxBarSize={20} isAnimationActive={false}>
            <LabelList dataKey="rate" position="right" formatter={pctText} style={{ fill: TEXT, fontSize: 12 }} />
          </Bar>
        </BarChart>
      </ResponsiveContainer>
    </div>
  );
}

/** 모델·프롬프트 버전별 칸 정확도 */
export function VersionChart({ rows }) {
  return (
    <Box
      title="모델·프롬프트 버전별 칸 정확도"
      note="버전마다 들어온 검사가 다르므로, 반응 수가 적은 버전끼리의 작은 차이는 차이로 보지 않습니다. 개선 판단은 정답 세트 평가와 함께 봅니다."
      empty={!rows || rows.length === 0}
    >
      {/* 버전별 값은 칸 수로 오고 반응 하나가 10칸이다 */}
      <RateBars rows={rows?.map((r) => ({ ...r, responses: r.total / 10 }))} unitLabel="고치지 않은 칸" labelWidth={200} />
    </Box>
  );
}

/** 항목(칸)별 정확도: 그 칸을 고치지 않은 반응 비율 */
export function FieldChart({ rows }) {
  return (
    <Box
      title="항목별 칸 정확도"
      note="그 칸을 고치지 않고 확정한 반응의 비율입니다. 낮은 칸부터 개선합니다. 반응영역은 프로그램이 정한 값입니다."
      empty={!rows?.some((r) => r.total)} // 기록이 없어도 서버는 10개 항목을 값 없이 보낸다
    >
      <RateBars rows={rows} unitLabel="고치지 않은 반응" labelWidth={72} />
    </Box>
  );
}
