import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import OcrPage from "./page";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

vi.mock("next/navigation", () => ({ useParams: () => ({ id: "1" }), useRouter: () => ({ push: () => {} }) }));
vi.mock("@/components/TopBar", () => ({ default: () => null }));
vi.mock("@/lib/shrinkImage", () => ({ shrinkImage: async (f) => f }));
vi.mock("@/lib/api", () => ({
  CARDS: [],
  api: { getOcrStatus: async () => ({ available: true }), discardOpenOcr: async () => {} },
}));

it("사진을 골라도 포커스는 사진 선택 칸에 남고, 지운 사진을 다시 고를 수 있다", async () => {
  URL.createObjectURL = () => "blob:x";
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(OcrPage)));

  const input = host.querySelector('input[type="file"]');
  Object.defineProperty(input, "files", { value: [new File(["x"], "a.jpg", { type: "image/jpeg" })] });
  // 같은 사진을 다시 골라도 change가 나려면 고른 값을 비워야 한다
  const cleared = vi.fn();
  Object.defineProperty(input, "value", { get: () => "", set: cleared });
  input.focus();
  await act(async () => {
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });

  expect(host.textContent).toContain("a.jpg");
  expect(document.activeElement).toBe(input);
  expect(cleared).toHaveBeenCalledWith("");
  act(() => root.unmount());
});
