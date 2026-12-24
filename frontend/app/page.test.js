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
