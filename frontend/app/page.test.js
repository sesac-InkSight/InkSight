import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import ClientListPage from "./page";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

let items = [1, 2].map((id) => ({ id, clientCode: `C-${id}`, clientName: "", examDate: "2026-01-01", state: "WRITING" }));

vi.mock("next/navigation", () => ({ useRouter: () => ({ push() {} }) }));
vi.mock("@/components/TopBar", () => ({ default: () => null }));
vi.mock("@/components/NoticeBanner", () => ({ default: () => null }));
vi.mock("@/lib/api", async (original) => ({
  ...(await original()),
  api: {
    listExams: async () => ({ items, totalPages: 1 }),
    updateExam: async (id, body) => {
      if (body.clientCode === "C-2") throw new Error("이미 존재하는 내담자 코드입니다.");
      items = items.map((x) => (x.id === id ? { ...x, ...body } : x));
    },
    deleteExam: async (id) => void (items = items.filter((x) => x.id !== id)),
  },
}));

it("검사를 지우면 남은 줄의 작업 링크로, 남은 줄이 없으면 [+ 새 검사]로 포커스를 옮긴다", async () => {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(ClientListPage)));
  window.confirm = () => true;
  const remove = () => act(async () => host.querySelector('button[title="검사 기록 지우기"]').click());

  await remove();
  expect(document.activeElement.getAttribute("href")).toBe("/exams/2/record");

  await remove();
  expect(document.activeElement.textContent.trim()).toBe("+ 새 검사");
  act(() => root.unmount());
});

it("연필 버튼으로 연 창에서 코드·이름·검사일을 함께 고치고, 실패하면 창을 닫지 않고 알린다", async () => {
  items = [1, 2].map((id) => ({ id, clientCode: `C-${id}`, clientName: "", examDate: "2026-01-01", state: "WRITING" }));
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(ClientListPage)));
  await act(async () => host.querySelector('button[aria-label="수정, C-1"]').click());
  const dialog = () => host.querySelector('[role="dialog"]');
  const type = (i, value) =>
    act(async () => {
      const input = dialog().querySelectorAll("input")[i];
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(input, value);
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
  const save = () => act(async () => dialog().querySelector('button[type="submit"]').click());

  await type(0, "C-2");
  await save();
  expect(dialog().textContent).toContain("이미 존재하는 내담자 코드입니다.");

  await type(0, "C-9");
  await type(1, "홍길동");
  await type(2, "2026-02-03");
  await save();
  expect(dialog()).toBeNull();
  expect(host.textContent).toContain("C-9");
  expect(host.textContent).toContain("홍길동");
  expect(host.textContent).toContain("2026-02-03");
  act(() => root.unmount());
  host.remove();
});
