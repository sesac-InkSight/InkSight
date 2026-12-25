import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import CodingSection from "./CodingSection";
import { api } from "@/lib/api";

vi.mock("@/lib/api", () => ({
  api: { analyze: vi.fn(), analysisStatus: vi.fn(), getAnalysis: vi.fn() },
  cardImage: () => "",
}));
vi.mock("@/components/Toast", () => ({ useToast: () => () => {} }));

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const doc = { id: 1, state: "ENCODING", responses: [] };
let root;
let host;

function render(setDoc) {
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
  const run = (fn) => fn();
  return act(async () => root.render(createElement(CodingSection, { doc, setDoc, busy: false, run })));
}

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.clearAllMocks();
  vi.useRealTimers();
});

describe("화면을 열었을 때", () => {
  it("분석이 돌고 있으면 새로 시작하지 않고 진행 창을 띄운 뒤 결과를 가져온다", async () => {
    vi.useFakeTimers();
    api.analysisStatus.mockResolvedValueOnce({ status: "RUNNING" }).mockResolvedValue({ status: "DONE" });
    api.getAnalysis.mockResolvedValue("새 결과");
    const setDoc = vi.fn();

    await render(setDoc);
    expect(document.body.textContent).toContain("AI가 부호를 제안하고 있습니다");

    await act(async () => vi.advanceTimersByTimeAsync(2000));
    expect(setDoc).toHaveBeenCalledWith("새 결과");
    expect(document.body.textContent).not.toContain("AI가 부호를 제안하고 있습니다");
    expect(api.analyze).not.toHaveBeenCalled();
  });

  it("돌고 있는 분석이 없으면 아무것도 하지 않는다", async () => {
    api.analysisStatus.mockResolvedValue({ status: "NONE" });
    const setDoc = vi.fn();

    await render(setDoc);

    expect(document.body.textContent).not.toContain("AI가 부호를 제안하고 있습니다");
    expect(setDoc).not.toHaveBeenCalled();
  });
});
