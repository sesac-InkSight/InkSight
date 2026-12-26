import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import ImportPage from "./page";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const api = vi.hoisted(() => ({
  getOcrStatus: vi.fn(async () => ({ available: true })),
  discardOpenOcr: vi.fn(async () => {}),
  uploadDocument: vi.fn(async () => ({ id: 1, status: "PENDING" })),
  uploadOcr: vi.fn(),
  getOcr: vi.fn(async () => ({ id: 1, status: "DONE", result: { cards: [{ cardNo: 1, responses: [{ responseText: "박쥐" }] }] } })),
}));
vi.mock("next/navigation", () => ({ useParams: () => ({ id: "1" }), useRouter: () => ({ push: () => {} }) }));
vi.mock("@/components/TopBar", () => ({ default: () => null }));
vi.mock("@/lib/notify", () => ({ askNotifyPermission: () => {}, notify: () => {} }));
vi.mock("@/lib/api", () => ({ CARDS: ["I"], api }));

it("문서만 받아 불러오기 주소로 올리고, 읽은 반응을 보여 준다", async () => {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(ImportPage)));
  const input = host.querySelector('input[type="file"]');
  expect(input.accept).toBe(".docx,.hwpx,.pdf,.txt");

  Object.defineProperty(input, "files", { value: [new File(["x"], "기록.HWPX"), new File(["x"], "옛날.hwp"), new File(["x"], "둘째.txt")], configurable: true });
  await act(async () => {
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });
  expect(host.textContent).toContain("기록.HWPX");
  expect(host.textContent).not.toContain("옛날.hwp");

  await act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent.startsWith("문서 분석")).click());

  // 함께 분석한 파일은 같은 번호로 올려 1회로 센다
  const batches = api.uploadDocument.mock.calls.map((c) => c[2]);
  expect(batches).toHaveLength(2);
  expect(batches[0]).toBeTruthy();
  expect(batches[1]).toBe(batches[0]);
  expect(api.uploadOcr).not.toHaveBeenCalled();
  expect(host.querySelector('input[aria-label="1번 반응"]').value).toBe("박쥐");
  expect(host.querySelector("img")).toBeNull();
  act(() => root.unmount());
});
