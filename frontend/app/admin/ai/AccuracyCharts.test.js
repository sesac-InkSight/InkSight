import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it } from "vitest";
import { FieldChart } from "./AccuracyCharts";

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
