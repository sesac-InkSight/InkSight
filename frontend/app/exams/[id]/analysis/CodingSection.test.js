import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import CodingSection from "./CodingSection";
import { api } from "@/lib/api";
import { notify } from "@/lib/notify";

vi.mock("@/lib/notify", () => ({ askNotifyPermission: vi.fn(), notify: vi.fn() }));

vi.mock("@/lib/api", () => ({
  api: { aiLimit: vi.fn(async () => null), analyze: vi.fn(), analysisStatus: vi.fn(), getAnalysis: vi.fn(), updateCode: vi.fn(), acceptCode: vi.fn(), confirmCoding: vi.fn(), unconfirmCode: vi.fn() },
  cardImage: () => "",
}));
vi.mock("@/components/Toast", () => ({ useToast: () => () => {} }));

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const doc = { id: 1, state: "ENCODING", responses: [] };
const saved = { responses: [] }; // updateCode가 돌려주는 검사. 화면이 다음 칸을 찾으려고 responses를 읽는다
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
    expect(notify).toHaveBeenCalledWith("AI 부호 제안이 끝났습니다", expect.any(String));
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
    api.updateCode.mockResolvedValue(saved);
    const response = { id: "r1", no: 1, card: "I", response: "나비", marks: [], coding: { code: "Do Fo A", status: "PENDING" } };
    const setDoc = vi.fn();
    await render(setDoc, { id: 1, state: "ENCODING", responses: [response] });

    const button = [...host.querySelectorAll("button")].find((b) => b.textContent === "수락");
    await act(async () => button.click());

    expect(api.updateCode).toHaveBeenCalledWith(1, "r1", "Do Fo A", undefined);
    expect(api.acceptCode).not.toHaveBeenCalled();
    expect(setDoc).toHaveBeenCalledWith(saved);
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

describe("확정 흐름", () => {
  const row = (id, code, extra = {}) => ({
    id, no: Number(id.slice(1)), card: "I", response: "나비", marks: [], coding: { code, status: "PENDING", ...extra },
  });
  const exam = (...responses) => ({ id: 1, state: "ENCODING", responses });
  const button = (text) => [...host.querySelectorAll("button")].find((b) => b.textContent === text);
  const click = (text) => act(async () => button(text).click());
  const inputs = () => [...host.querySelectorAll("input")];
  const type = (input, value) =>
    act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(input, value);
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
  const open = async (shown, setDoc = vi.fn()) => {
    api.analysisStatus.mockResolvedValue({ status: "NONE" });
    await render(setDoc, shown);
    return setDoc;
  };
  const warning = () => Object.assign(new Error("발달질을 확인해 주세요."), { status: 409, code: "CODING_WARNINGS" });

  it("다른 줄이 저장돼 검사가 새로 와도 고치던 부호는 남고, 서버 값이 바뀐 줄만 바뀐다", async () => {
    await open(exam(row("r1", "Do Fo A"), row("r2", "Wo Fo A"), row("r3", "Do Fu A")));
    await type(inputs()[0], "Do Mo H");

    const next = exam(row("r1", "Do Fo A"), row("r2", "Wo Fo A", { confirmed: true }), row("r3", "Do F- A"));
    await act(async () =>
      root.render(createElement(CodingSection, { doc: next, setDoc: vi.fn(), busy: false, run: (fn) => fn() })),
    );

    expect(inputs().map((i) => i.value)).toEqual(["Do Mo H", "Do F- A"]); // r2는 확정돼 입력 칸이 없다
  });

  it("부호 경고는 확인을 받은 뒤에 같은 부호와 경고 문구로 다시 보낸다", async () => {
    vi.spyOn(window, "confirm").mockReturnValue(true);
    api.updateCode.mockRejectedValueOnce(warning()).mockResolvedValueOnce(saved);
    const setDoc = await open(exam(row("r1", "Do Fo A")));

    await click("수락");

    expect(window.confirm).toHaveBeenCalledWith(expect.stringContaining("발달질을 확인해 주세요."));
    expect(api.updateCode).toHaveBeenLastCalledWith(1, "r1", "Do Fo A", "발달질을 확인해 주세요.");
    expect(setDoc).toHaveBeenCalledWith(saved);
  });

  it("부호 경고에서 취소하면 다시 보내지 않는다", async () => {
    vi.spyOn(window, "confirm").mockReturnValue(false);
    api.updateCode.mockRejectedValueOnce(warning());
    const setDoc = await open(exam(row("r1", "Do Fo A")));

    await click("수락");

    expect(api.updateCode).toHaveBeenCalledTimes(1);
    expect(setDoc).not.toHaveBeenCalled();
  });

  it.each([[true, 2], [false, 1]])("다시 분석은 확인 창의 답(%s)에 따라 force로 %i번 요청한다", async (answer, calls) => {
    vi.useFakeTimers();
    vi.spyOn(window, "confirm").mockReturnValue(answer);
    api.analyze
      .mockRejectedValueOnce(Object.assign(new Error("기존 분석 결과가 지워집니다. 계속할까요?"), { status: 409 }))
      .mockResolvedValue({});
    await open(exam(row("r1", "Do Fo A")));
    api.analysisStatus.mockResolvedValue({ status: "DONE" });
    api.getAnalysis.mockResolvedValue("새 결과");

    await click("다시 분석");
    await act(async () => vi.advanceTimersByTimeAsync(2000));

    expect(api.analyze).toHaveBeenCalledTimes(calls);
    expect(api.analyze).toHaveBeenLastCalledWith(1, answer);
  });

  it("모두 확정하기 전에는 [부호 확정]이 꺼져 있다", async () => {
    await open(exam(row("r1", "Do Fo A", { confirmed: true }), row("r2", "Wo Fo A")));

    expect(button("부호 확정").disabled).toBe(true);
  });

  it("모두 확정하면 [부호 확정]으로 저장하고, [확정 취소]는 그 반응만 되돌린다", async () => {
    api.confirmCoding.mockResolvedValue("요약 단계");
    api.unconfirmCode.mockResolvedValue("취소됨");
    const setDoc = await open(exam(row("r1", "Do Fo A", { confirmed: true })));

    await click("확정 취소");
    expect(api.unconfirmCode).toHaveBeenCalledWith(1, "r1");
    await click("부호 확정");
    expect(api.confirmCoding).toHaveBeenCalledWith(1);
    expect(setDoc.mock.calls).toEqual([["취소됨"], ["요약 단계"]]);
  });
});
