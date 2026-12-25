import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import CodingSection from "./CodingSection";
import { api } from "@/lib/api";

vi.mock("@/lib/api", () => ({
  api: { analyze: vi.fn(), analysisStatus: vi.fn(), getAnalysis: vi.fn(), updateCode: vi.fn(), acceptCode: vi.fn() },
  cardImage: () => "",
}));
vi.mock("@/components/Toast", () => ({ useToast: () => () => {} }));

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const doc = { id: 1, state: "ENCODING", responses: [] };
let root;
let host;

function render(setDoc, shown = doc, onLeaveWarning = () => {}) {
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
  const run = (fn) => fn();
  return act(async () => root.render(createElement(CodingSection, { doc: shown, setDoc, busy: false, run, onLeaveWarning })));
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

describe("[수락]", () => {
  it("화면에 보이는 부호를 보낸다. 서버에 지금 있는 부호를 확정해 달라고 하지 않는다", async () => {
    api.analysisStatus.mockResolvedValue({ status: "NONE" });
    api.updateCode.mockResolvedValue("새 결과");
    const response = { id: "r1", no: 1, card: "I", response: "나비", marks: [], coding: { code: "Do Fo A", status: "PENDING" } };
    const setDoc = vi.fn();
    await render(setDoc, { id: 1, state: "ENCODING", responses: [response] });

    const button = [...host.querySelectorAll("button")].find((b) => b.textContent === "수락");
    await act(async () => button.click());

    expect(api.updateCode).toHaveBeenCalledWith(1, "r1", "Do Fo A", undefined);
    expect(api.acceptCode).not.toHaveBeenCalled();
    expect(setDoc).toHaveBeenCalledWith("새 결과");
  });
});

describe("화면을 벗어날 때", () => {
  const response = { id: "r1", no: 1, card: "I", response: "나비", marks: [], coding: { code: "Do Fo A", status: "PENDING" } };
  // React가 알아차리도록 원래 setter로 값을 넣고 input 이벤트를 보낸다
  const type = (value) =>
    act(async () => {
      const input = host.querySelector("input");
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(input, value);
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
  const unloadBlocked = () => {
    const e = new Event("beforeunload", { cancelable: true });
    window.dispatchEvent(e);
    return e.defaultPrevented;
  };

  it("고치고 확정하지 않은 부호가 있을 때만 경고한다", async () => {
    api.analysisStatus.mockResolvedValue({ status: "NONE" });
    const onLeaveWarning = vi.fn();
    await render(vi.fn(), { id: 1, state: "ENCODING", responses: [response] }, onLeaveWarning);
    expect(unloadBlocked()).toBe(false);

    await type("Wo FMo A");
    expect(unloadBlocked()).toBe(true);
    expect(onLeaveWarning).toHaveBeenLastCalledWith(expect.stringContaining("확정하지 않은 부호"));

    await type("Do Fo A"); // 원래 값으로 되돌리면 잃을 것이 없다
    expect(unloadBlocked()).toBe(false);
    expect(onLeaveWarning).toHaveBeenLastCalledWith(undefined);
  });
});
