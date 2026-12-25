import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import SummarySection from "./SummarySection";
import { api } from "@/lib/api";

vi.mock("@/lib/api", () => ({ api: { saveSummary: vi.fn(), confirmSummary: vi.fn() } }));
vi.mock("@/components/Toast", () => ({ useToast: () => () => {} }));

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const doc = { id: 1, state: "SUMMARY", recordVersion: 7, summary: { core: { R: 14 } } };
let root;
let host;

async function render(setDoc) {
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
  await act(async () => root.render(createElement(SummarySection, { doc, setDoc, busy: false, run: (fn) => fn().catch(() => {}) })));
}
const click = (text) =>
  act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent === text).click());
const typeR = async (value) => {
  await click("전체 표 펼치기");
  await act(async () => {
    const input = host.querySelector('input[aria-label="핵심 (Core) R"]');
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(input, value);
    input.dispatchEvent(new Event("input", { bubbles: true }));
  });
};

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.clearAllMocks();
});

describe("화면이 본 점수의 번호", () => {
  it("[점수 확정]에 함께 보낸다", async () => {
    api.confirmSummary.mockResolvedValue({ ...doc, state: "REPORT" });
    await render(vi.fn());

    await click("점수 확정");

    expect(api.confirmSummary).toHaveBeenCalledWith(1, 7);
  });

  it("고친 값이 있으면 그 번호로 저장하고, 저장해서 받은 번호로 확정한다", async () => {
    const saved = { ...doc, recordVersion: 8, summary: { core: { R: 15 } } };
    api.saveSummary.mockResolvedValue(saved);
    api.confirmSummary.mockRejectedValue(new Error("AI 서버 오류"));
    const setDoc = vi.fn();
    await render(setDoc);
    await typeR("15");

    await click("점수 확정");

    expect(api.saveSummary).toHaveBeenCalledWith(1, { core: { R: 15 } }, 7);
    expect(api.confirmSummary).toHaveBeenCalledWith(1, 8);
    expect(setDoc).toHaveBeenCalledWith(saved); // 초안이 실패해도 화면은 저장한 값과 번호를 갖는다
  });
});
