import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import AdminAuditPage from "./page";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const calls = vi.hoisted(() => []);
vi.mock("@/components/AdminFrame", () => ({ default: ({ children }) => children }));
vi.mock("@/lib/api", () => ({
  api: {
    adminAudit: async (q) => {
      calls.push(q);
      const entry = { time: "2026-12-27T10:00:00", actor: "anonymous", action: "DELETE", examId: null, status: 403, ip: "1.2.3.4", method: "DELETE", path: "/api/exams/1" };
      return { items: [entry], page: q.page, totalItems: 60, totalPages: 2 };
    },
  },
}));

it("기록을 알아보기 쉽게 보여 주고, 조건을 유지한 채 쪽을 넘긴다", async () => {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(AdminAuditPage)));
  expect(host.textContent).toContain("2026-12-27 10:00:00");
  expect(host.textContent).toContain("로그인 안 함");
  expect(host.textContent).toContain("실패 (403)");

  await act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent.includes("다음")).click());
  expect(calls.at(-1)).toMatchObject({ page: 1, actor: "" });
  act(() => root.unmount());
  host.remove();
});
