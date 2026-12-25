import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import SummarySection from "./SummarySection";
import { api } from "@/lib/api";

vi.mock("@/lib/api", () => ({ api: { saveSummary: vi.fn(), confirmSummary: vi.fn(), resetSummary: vi.fn() } }));
vi.mock("@/components/Toast", () => ({ useToast: () => () => {} }));

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const doc = { id: 1, state: "SUMMARY", recordVersion: 7, summary: { core: { R: 14 } } };
let root;
let host;

async function render(setDoc, shown = doc) {
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
  await act(async () => root.render(createElement(SummarySection, { doc: shown, setDoc, busy: false, run: (fn) => fn().catch(() => {}) })));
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

describe("저장해 둔 직접 고친 값", () => {
  const edited = { ...doc, summary: { core: { R: 25, L: 1 }, overridden: ["core.R"] } };
  const marked = () =>
    [...host.querySelectorAll('[aria-label="직접 고친 값"]')].map((mark) => mark.parentElement.textContent);

  it("고친 칸에만 표시가 붙는다", async () => {
    await render(vi.fn(), edited);

    expect(marked()).toEqual(["R ✎"]);
  });

  it("[계산값으로 되돌리기]는 확인을 받고 화면이 본 번호로 요청한다", async () => {
    vi.spyOn(window, "confirm").mockReturnValue(true);
    api.resetSummary.mockResolvedValue("계산값");
    const setDoc = vi.fn();
    await render(setDoc, edited);

    await click("계산값으로 되돌리기");

    expect(api.resetSummary).toHaveBeenCalledWith(1, 7);
    expect(setDoc).toHaveBeenCalledWith("계산값");
  });

  it("고친 값이 없으면 되돌리기 버튼이 없다", async () => {
    await render(vi.fn());

    expect(host.textContent).not.toContain("계산값으로 되돌리기");
  });
});

describe("전체 표를 접었을 때", () => {
  it("저장 전에 고친 값을 보여 준다", async () => {
    await render(vi.fn());
    await typeR("15");

    await click("전체 표 접기");

    const name = [...host.querySelectorAll("span")].find((s) => s.textContent === "R");
    expect(name.nextElementSibling.textContent).toBe("15");
  });
});
