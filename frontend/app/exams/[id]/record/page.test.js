import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import RecordPage from "./page";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

vi.mock("next/navigation", () => {
  const params = { id: "1" };
  return { useParams: () => params, useRouter: () => ({ push() {} }) };
});
vi.mock("@/components/TopBar", () => ({ default: () => null }));
vi.mock("@/components/ExamSteps", () => ({ default: () => null }));
vi.mock("@/lib/api", async (original) => ({
  ...(await original()),
  api: { autoSave: async () => ({ recordVersion: 2 }), getRecord: async () => ({ clientCode: "C-1", state: "WRITING", recordVersion: 1, responses: [] }) },
}));

it("반응을 지우면 남은 반응 칸으로, 남은 게 없으면 [+ 반응 추가]로 포커스를 옮긴다", async () => {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(RecordPage)));
  const button = (text) => [...host.querySelectorAll("button")].find((b) => b.textContent.trim() === text);
  const type = (value) => {
    const box = [...host.querySelectorAll("textarea")].filter((t) => t.closest("label").textContent.startsWith("반응")).at(-1);
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value").set.call(box, value);
    act(() => box.dispatchEvent(new Event("input", { bubbles: true })));
  };
  window.confirm = () => true;

  type("박쥐");
  await act(async () => button("+ 반응 추가").click());
  type("나비");
  await act(async () => button("반응 지우기").click());
  expect(document.activeElement.value).toBe("나비");

  await act(async () => button("반응 지우기").click());
  expect(document.activeElement).toBe(button("+ 반응 추가"));
  act(() => root.unmount());
});

it("반응 칸 안에서 누른 방향키는 카드를 넘기지 않는다", async () => {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(RecordPage)));
  const card = () => host.querySelector("h2").textContent.match(/카드 ([IVX]+)/)[1];
  const press = (el) => act(() => el.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowRight", bubbles: true })));

  await press(host.querySelector('[role="group"][aria-label="카드 방향"] button'));
  expect(card()).toBe("I");

  await press(document.body);
  expect(card()).toBe("II");
  act(() => root.unmount());
});
