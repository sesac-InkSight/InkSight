// 로그인이 30분 만에 풀려도 고친 글을 잃지 않게, 새 탭에서 로그인하라고 알려 줘야 한다.
import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { beforeEach, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api";
import ReportSection from "./ReportSection";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const doc = (state, text) => ({ id: 1, state, report: { aiDraft: "초안", text, basis: {} } });
const loggedOut = () => Promise.reject(new ApiError(401, "로그인이 필요합니다."));
const { api } = vi.hoisted(() => ({ api: {} }));
vi.mock("@/lib/api", async (original) => ({ ...(await original()), api }));

beforeEach(() => {
  Object.assign(api, {
    saveReport: vi.fn(async (_, text) => doc("REPORT", text)),
    confirmReport: vi.fn(async () => doc("COMPLETE", "초안")),
    getAnalysis: vi.fn(async () => doc("REPORT", "초안")),
  });
});

async function open(edit) {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  const errors = [];
  const run = (task) => task().catch((e) => errors.push(e.message));
  await act(async () => root.render(createElement(ReportSection, { doc: doc("REPORT", "초안"), setDoc() {}, busy: false, run })));
  const box = host.querySelector("textarea");
  if (edit) {
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value").set.call(box, edit);
    await act(async () => box.dispatchEvent(new Event("input", { bubbles: true })));
  }
  return {
    errors,
    box,
    login: () => host.querySelector('a[href="/login"]'),
    confirm: () => act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent === "보고서 확정").click()),
    close: () => act(() => root.unmount()),
  };
}

it.each([
  ["고친 글을 저장할 때", "고친 글", "saveReport"],
  ["고친 것 없이 확정할 때", "", "confirmReport"],
])("%s 로그인이 풀려 있으면 새 탭 로그인을 안내하고, 로그인 뒤 다시 확정할 수 있다", async (_, edit, request) => {
  const working = api[request];
  api[request] = vi.fn(loggedOut);
  api.getAnalysis = vi.fn(loggedOut);
  const screen = await open(edit);
  expect(screen.login()).toBeNull();

  await screen.confirm();
  expect(screen.errors.at(-1)).toContain("새 탭에서 로그인");
  expect(screen.login().target).toBe("_blank");
  expect(screen.box.value).toBe(edit || "초안");
  expect(screen.box.disabled).toBe(false);

  api[request] = working;
  api.confirmReport = vi.fn(async () => doc("COMPLETE", edit || "초안"));
  await screen.confirm();
  expect(screen.errors).toHaveLength(1);
  expect(screen.login()).toBeNull();
  screen.close();
});
