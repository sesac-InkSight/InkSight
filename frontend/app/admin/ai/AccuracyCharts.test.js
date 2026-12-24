import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it } from "vitest";
import { FieldChart, TrendTable, withAxisLabels } from "./AccuracyCharts";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

it("기록이 없으면 빈 막대 대신 안내를 보여 준다", () => {
  const host = document.createElement("div");
  const root = createRoot(host);
  // 기록이 없을 때 서버가 보내는 모양: 항목은 있고 값이 없다
  const rows = ["반응영역", "S"].map((label) => ({ label, total: 0, count: 0, rate: null }));

  act(() => root.render(createElement(FieldChart, { rows })));

  expect(host.textContent).toContain("기록이 없습니다.");
  act(() => root.unmount());
});

it("기간이 두 해에 걸치면 가로축에 연도를 붙인다", () => {
  const labels = (...dates) => withAxisLabels(dates.map((date) => ({ date }))).map((p) => p.label);

  expect(labels("2026-01-05", "2026-12-28")).toEqual(["01-05", "12-28"]);
  expect(labels("2025-01-06", "2026-01-05")).toEqual(["25-01-06", "26-01-05"]);
});

it("추세 값을 표로도 읽을 수 있다", () => {
  const host = document.createElement("div");
  const root = createRoot(host);
  const points = [{ date: "2026-01-05", rate: 0.925, responses: 4, kept: 37, cells: 40 }];

  act(() => root.render(createElement(TrendTable, { points, unit: "week" })));

  expect(host.querySelector("summary").textContent).toBe("표로 보기");
  expect([...host.querySelectorAll("th")].map((c) => c.textContent)[0]).toBe("주 시작일");
  expect([...host.querySelectorAll("td")].map((c) => c.textContent)).toEqual(["2026-01-05", "92.5%", "4", "37 / 40"]);
  act(() => root.unmount());
});
