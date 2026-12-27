import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import AdminAuditPage from "./page";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const calls = vi.hoisted(() => []);
vi.mock("@/components/AdminFrame", () => ({ default: ({ children }) => children }));
vi.mock("@/lib/api", () => ({
  api: {
    adminUsers: async (role) =>
      role === "ADMIN" ? [{ id: 1, loginId: "root", role }] : [{ id: 2, loginId: "Doctor@hospital.com", role }],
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

it("계정을 치면 추천이 뜨고, 고르면 그 계정으로 조회한다", async () => {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(AdminAuditPage)));
  const input = host.querySelector("#audit-actor");
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(input, "doc");
    input.dispatchEvent(new Event("input", { bubbles: true }));
  });
  await act(() => new Promise((r) => setTimeout(r, 300))); // 입력이 멈춘 뒤에 찾는다
  const options = host.querySelectorAll('[role="option"]');
  expect(options).toHaveLength(1);
  await act(async () => options[0].dispatchEvent(new MouseEvent("mousedown", { bubbles: true })));
  expect(input.value).toBe("Doctor@hospital.com");
  await act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent === "조회").click());
  expect(calls.at(-1)).toMatchObject({ actor: "Doctor@hospital.com", page: 0 });
  act(() => root.unmount());
  host.remove();
});
