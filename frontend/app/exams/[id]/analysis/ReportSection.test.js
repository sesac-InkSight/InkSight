import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import ReportSection from "./ReportSection";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const doc = (state, text) => ({ id: 1, state, report: { aiDraft: "초안", text, basis: {} } });
const server = { state: "REPORT", text: "초안" };

vi.mock("@/lib/api", async (original) => ({
  ...(await original()),
  api: {
    saveReport: async (_, text) => doc("REPORT", (server.text = text)),
    confirmReport: async () => doc((server.state = "COMPLETE"), server.text),
    getAnalysis: async () => doc(server.state, server.text),
  },
}));

it("서버의 글이 그사이 바뀌었어도 화면에 보이는 글이 확정된다", async () => {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  const setDoc = vi.fn();
  const run = (fn) => fn();
  await act(async () => root.render(createElement(ReportSection, { doc: doc("REPORT", "초안"), setDoc, busy: false, run })));

  server.text = "다른 탭에서 저장한 글";
  await act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent === "보고서 확정").click());

  expect(server).toEqual({ state: "COMPLETE", text: "초안" });
  expect(setDoc).toHaveBeenLastCalledWith(doc("COMPLETE", "초안"));
  act(() => root.unmount());
});
