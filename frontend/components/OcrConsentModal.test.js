import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import { allowOcrOnce, OcrConsentGate } from "./OcrConsentModal";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const replace = vi.hoisted(() => vi.fn());
vi.mock("next/navigation", () => ({ useRouter: () => ({ replace }) }));

let root;
let host;
const open = async () => {
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
  await act(async () => root.render(createElement(OcrConsentGate, null, createElement("p", null, "OCR 화면"))));
};
const close = () => {
  act(() => root.unmount());
  host.remove();
};
const button = (text) => [...host.querySelectorAll("button")].find((b) => b.textContent === text);
const click = (el) => act(async () => el.click());

afterEach(() => {
  close();
  replace.mockClear();
});

it("체크하고 동의해야 화면이 보인다", async () => {
  await open();
  expect(host.textContent).not.toContain("OCR 화면");
  expect(button("동의하고 계속").disabled).toBe(true);
  await click(host.querySelector('input[type="checkbox"]'));
  await click(button("동의하고 계속"));
  expect(host.textContent).toBe("OCR 화면");
});

it("거부하면 처음 화면으로 보낸다", async () => {
  await open();
  await click(button("거부"));
  expect(replace).toHaveBeenCalledWith("/");
  expect(host.textContent).not.toContain("OCR 화면");
});

it("기록 화면에서 받은 동의는 한 번만 통한다", async () => {
  allowOcrOnce();
  await open();
  expect(host.textContent).toBe("OCR 화면");
  close();
  await open();
  expect(host.textContent).not.toContain("OCR 화면");
});
