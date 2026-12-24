import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api";
import ReportSection from "./ReportSection";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const doc = (state, text) => ({ id: 1, state, report: { aiDraft: "초안", text, basis: {} } });
const server = { state: "REPORT", text: "초안" };

const { api } = vi.hoisted(() => ({ api: {} }));
vi.mock("@/lib/api", async (original) => ({ ...(await original()), api }));

// 평소처럼 답하는 서버. 각 테스트가 필요한 요청만 실패로 바꾼다.
beforeEach(() => {
  Object.assign(server, { state: "REPORT", text: "초안" });
  Object.assign(api, {
    saveReport: vi.fn(async (_, text) => doc("REPORT", (server.text = text))),
    confirmReport: vi.fn(async () => doc((server.state = "COMPLETE"), server.text)),
    getAnalysis: vi.fn(async () => doc(server.state, server.text)),
  });
});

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

it("고친 글이 있으면 뒤로 가기에서 묻고, 로그아웃에 쓸 경고 문구를 올려 보낸다", async () => {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  const onLeaveWarning = vi.fn();
  window.confirm = vi.fn(() => false);
  await act(async () => root.render(createElement(ReportSection, { doc: doc("REPORT", "초안"), setDoc() {}, busy: false, run() {}, onLeaveWarning })));
  expect(onLeaveWarning).toHaveBeenLastCalledWith(undefined);

  const box = host.querySelector("textarea");
  Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value").set.call(box, "고친 글");
  await act(async () => box.dispatchEvent(new Event("input", { bubbles: true })));
  expect(onLeaveWarning).toHaveBeenLastCalledWith(expect.stringContaining("저장하지 않은"));

  window.history.replaceState({}, ""); // 뒤로 가기로 경고용 방문 기록이 빠진 상태
  window.dispatchEvent(new PopStateEvent("popstate"));
  expect(window.confirm).toHaveBeenCalledTimes(1);
  act(() => root.unmount());
});

describe("확정이 실패할 때", () => {
  // 화면을 띄우고, 실패 안내(run이 잡는 오류)와 상태 표시를 볼 수 있게 한다
  async function open() {
    const host = document.body.appendChild(document.createElement("div"));
    const root = createRoot(host);
    const errors = [];
    const setDoc = vi.fn();
    const run = (task) => task().catch((e) => errors.push(e.message));
    await act(async () => root.render(createElement(ReportSection, { doc: doc("REPORT", "초안"), setDoc, busy: false, run })));
    return {
      errors,
      setDoc,
      status: () => host.querySelector('[role="status"]').textContent,
      locked: () => host.querySelector("textarea").disabled,
      press: (label) => act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent === label).click()),
      close: () => act(() => root.unmount()),
      type: (value) => {
        const box = host.querySelector("textarea");
        Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value").set.call(box, value);
        return act(async () => box.dispatchEvent(new Event("input", { bubbles: true })));
      },
    };
  }
  const offline = async () => {
    throw new TypeError("Failed to fetch");
  };

  it("저장이 거절되면 확정을 요청하지 않는다", async () => {
    api.saveReport.mockRejectedValue(new ApiError(409, "보고서 작성 단계가 아닙니다."));
    const page = await open();
    await page.press("보고서 확정");

    expect(api.confirmReport).not.toHaveBeenCalled();
    expect(page.errors[0]).toContain("저장하지 못해 확정하지 않았습니다");
    expect(page.status()).toBe("저장 실패");
    expect(page.locked()).toBe(false);
    page.close();
  });

  it("저장 결과를 모른 채 글을 고치면 없는 저장 버튼 대신 다시 확정하라고 안내한다", async () => {
    api.saveReport.mockImplementation(offline);
    const page = await open();
    await page.press("보고서 확정");
    await page.type("고친 글");

    expect(page.status()).toBe("저장 결과 확인 필요 · 다시 확정해 주세요");
    page.close();
  });

  it("확정 응답을 못 받았지만 서버가 확정했으면 완료로 본다", async () => {
    api.confirmReport.mockImplementation(async () => {
      server.state = "COMPLETE";
      return offline();
    });
    const page = await open();
    await page.press("보고서 확정");

    expect(page.errors).toEqual([]);
    expect(page.setDoc).toHaveBeenLastCalledWith(doc("COMPLETE", "초안"));
    page.close();
  });

  it("서버가 아직 확정하지 않았으면 다시 시도할 수 있게 둔다", async () => {
    api.confirmReport.mockImplementation(offline);
    const page = await open();
    await page.press("보고서 확정");

    expect(page.errors[0]).toContain("확정하지 못했습니다");
    expect(page.status()).toBe("저장 완료 · 확정 실패");
    expect(page.locked()).toBe(false);
    page.close();
  });

  it("결과를 알 수 없으면 입력을 잠그고, 다시 확인할 때는 확정을 또 요청하지 않는다", async () => {
    api.confirmReport.mockImplementation(offline);
    api.getAnalysis.mockImplementation(offline);
    const page = await open();
    await page.press("보고서 확정");

    expect(page.status()).toBe("확정 결과 확인 필요");
    expect(page.locked()).toBe(true);

    server.state = "COMPLETE";
    api.getAnalysis.mockImplementation(async () => doc(server.state, server.text));
    await page.press("확정 상태 확인");

    expect(api.confirmReport).toHaveBeenCalledTimes(1);
    expect(page.setDoc).toHaveBeenLastCalledWith(doc("COMPLETE", "초안"));
    page.close();
  });
});
