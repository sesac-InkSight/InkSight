import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import InquiryWidget from "./InquiryWidget";
import { api } from "@/lib/api";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

vi.mock("next/navigation", () => ({ usePathname: () => "/" }));
vi.mock("@/components/Toast", () => ({ useToast: () => () => {} }));
vi.mock("@/components/HospitalInput", () => ({ default: () => null }));
vi.mock("@/lib/api", () => ({
  api: { inquiryOptions: vi.fn(async () => ({ categories: ["기타"], targetFuncs: [] })), createInquiry: vi.fn(async () => ({ id: 1 })) },
}));

let host, root;
const image = (name, size = 10) => Object.defineProperty(new File(["x"], name, { type: "image/png" }), "size", { value: size });
const button = (text) => [...host.querySelectorAll("button")].find((b) => b.textContent === text || b.getAttribute("aria-label") === text);
const pick = (...files) =>
  act(async () => {
    const input = host.querySelector('input[type="file"]');
    Object.defineProperty(input, "files", { configurable: true, value: files });
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });

beforeEach(async () => {
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
  await act(async () => root.render(createElement(InquiryWidget)));
  await act(async () => button("문의하기").click());
  await act(async () => {
    const box = host.querySelector("textarea");
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value").set.call(box, "화면이 깨져요");
    box.dispatchEvent(new Event("input", { bubbles: true }));
  });
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.clearAllMocks();
});

it("첨부한 이미지를 빼고 더한 뒤 남은 것만 보낸다", async () => {
  const [a, b, c] = [image("a.png"), image("b.png"), image("c.png")];
  await pick(a, b);
  await act(async () => button("a.png 빼기").click());
  await pick(c);
  await act(async () => button("문의 보내기").click());

  expect(api.createInquiry).toHaveBeenCalledWith(expect.objectContaining({ text: "화면이 깨져요" }), [b, c]);
});

it("3장이나 10MB를 넘게 고르면 안내하고 더하지 않는다", async () => {
  await pick(image("1.png"), image("2.png"), image("3.png"), image("4.png"));
  expect(host.textContent).toContain("3장까지");
  await pick(image("big.png", 10 * 1024 * 1024 + 1));
  expect(host.textContent).toContain("10MB까지");
  expect(button("big.png 빼기")).toBeUndefined();
});

it("끌어다 놓은 이미지를 더하고, 이미지가 아닌 파일은 안내하고 뺀다", async () => {
  const a = image("a.png");
  const drop = new Event("drop", { bubbles: true, cancelable: true });
  Object.defineProperty(drop, "dataTransfer", { value: { files: [a, new File(["x"], "memo.txt", { type: "text/plain" })] } });
  await act(async () => host.querySelector('input[type="file"]').closest("label").dispatchEvent(drop));

  expect(drop.defaultPrevented).toBe(true); // 브라우저가 파일을 열어 화면을 떠나지 않는다
  expect(host.textContent).toContain("JPEG 또는 PNG");
  await act(async () => button("문의 보내기").click());
  expect(api.createInquiry).toHaveBeenCalledWith(expect.anything(), [a]);
});
