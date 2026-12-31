import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import CodingSection from "./CodingSection";
import ReportSection from "./ReportSection";
import SummarySection from "./SummarySection";
import { api } from "@/lib/api";

vi.mock("@/lib/api", () => ({
  ApiError: class extends Error {},
  api: { aiLimit: vi.fn(async () => null), analysisStatus: vi.fn(async () => ({ status: "NONE" })), analyze: vi.fn(),
    startManual: vi.fn(), saveSummary: vi.fn(), confirmSummary: vi.fn(), confirmSummaryManual: vi.fn() },
  cardImage: () => "",
}));
vi.mock("@/components/Toast", () => ({ useToast: () => () => {} }));

globalThis.IS_REACT_ACT_ENVIRONMENT = true;
let root;
let host;
const setDoc = vi.fn();
const render = (section, doc) => {
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
  return act(async () => root.render(createElement(section, { doc, setDoc, busy: false, run: (fn) => fn() })));
};
const click = (text) => act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent.trim() === text).click());

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.clearAllMocks();
});

it("[AI 없이 직접 입력]은 AI 분석을 부르지 않고 부호 검토를 연다", async () => {
  api.startManual.mockResolvedValue("부호 검토");
  await render(CodingSection, { id: 1, state: "EXAMINATION", responses: [{ id: "r1", no: 1, card: "I", response: "나비", marks: [] }] });
  await click("AI 없이 직접 입력");
  expect(api.startManual).toHaveBeenCalledWith(1);
  expect(setDoc).toHaveBeenCalledWith("부호 검토");
  expect(api.analyze).not.toHaveBeenCalled();
});

it("[보고서 직접 작성]은 AI 초안을 부르지 않는다", async () => {
  api.confirmSummaryManual.mockResolvedValue("보고서");
  await render(SummarySection, { id: 1, state: "SUMMARY", recordVersion: 7, summary: { core: { R: 14 } } });
  await click("점수 확정 (보고서 직접 작성)");
  expect(api.confirmSummaryManual).toHaveBeenCalledWith(1, 7);
  expect(setDoc).toHaveBeenCalledWith("보고서");
  expect(api.confirmSummary).not.toHaveBeenCalled();
});

it("AI 초안이 없는 보고서에는 초안으로 되돌리기와 근거 점수가 없다", async () => {
  await render(ReportSection, { id: 1, state: "REPORT", report: { aiDraft: null, text: "내가 쓴 글", basis: null } });
  expect(host.textContent).toContain("직접 작성 · AI 사용 안 함");
  expect(host.textContent).not.toContain("AI 초안으로 되돌리기");
  expect(host.textContent).not.toContain("근거로 쓴 점수");
});
