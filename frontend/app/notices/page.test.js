import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import NoticesPage from "./page";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const toast = vi.hoisted(() => vi.fn());
vi.mock("@/components/Toast", () => ({ useToast: () => toast }));
vi.mock("@/components/TopBar", () => ({ default: () => null }));
vi.mock("@/lib/api", async (original) => ({
  ...(await original()),
  api: {
    listNotices: async () => ({ items: [], totalPages: 0 }),
    getNotice: async () => {
      throw new Error("공지를 찾을 수 없습니다.");
    },
  },
}));

it("링크로 들어온 공지를 불러오지 못하면 알려 준다", async () => {
  window.location.hash = "#notice-7";
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(NoticesPage)));
  expect(toast).toHaveBeenCalledWith("공지를 찾을 수 없습니다.", "error");
  act(() => root.unmount());
  host.remove();
});
