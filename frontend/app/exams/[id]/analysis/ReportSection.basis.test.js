// 근거 점수 표에는 프로그램 안에서 쓰는 이름(core.R) 대신 요약표에 보이는 이름이 나와야 한다.
import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import ReportSection from "./ReportSection";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;
vi.mock("@/components/Toast", () => ({ useToast: () => () => {} }));

it("묶음 이름을 떼고, 떼면 같아지는 이름은 그대로 둔다", async () => {
  const basis = {
    "기본 지표 / core.R": "21",
    "기본 지표 / core.EB.left": "2",
    "특수지표 / specialIndices.CDI.score": "1",
    "형태질 / fq.FQx.o": "11",
    "대인관계 / ideation.a:p.left": "3",
    "대인관계 / interpersonal.a:p.left": "4",
    "R / L": "21 / .50", // 더미 AI의 이름은 건드리지 않는다
  };
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  const doc = { id: 1, state: "REPORT", report: { aiDraft: "초안", text: "초안", basis } };
  await act(async () => root.render(createElement(ReportSection, { doc, setDoc() {}, busy: false, run() {} })));

  expect([...host.querySelectorAll("aside tr td:first-child")].map((td) => td.textContent)).toEqual([
    "기본 지표 / R",
    "기본 지표 / EB 왼쪽",
    "특수지표 / CDI",
    "형태질 / FQx.o",
    "대인관계 / ideation.a:p.left",
    "대인관계 / interpersonal.a:p.left",
    "R / L",
  ]);
  act(() => root.unmount());
});
