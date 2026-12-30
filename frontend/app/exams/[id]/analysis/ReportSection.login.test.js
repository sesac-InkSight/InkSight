// 고친 글을 잃지 않게: 확정하지 않고도 저장할 수 있어야 하고, 로그인이 풀리면 새 탭에서 로그인하라고 알려 줘야 한다.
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
  const type = (value) => {
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value").set.call(box, value);
    return act(async () => box.dispatchEvent(new Event("input", { bubbles: true })));
  };
  if (edit) await type(edit);
  return {
    errors,
    box,
    type,
    login: () => host.querySelector('a[href="/login"]'),
    status: () => host.querySelector('[role="status"]').textContent,
    saveButton: () => [...host.querySelectorAll("button")].find((b) => b.textContent === "임시 저장"),
    save() {
      return act(async () => this.saveButton().click());
    },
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

it("임시 저장은 확정하지 않고 고친 글만 저장한다", async () => {
  const screen = await open();
  expect(screen.saveButton().disabled).toBe(true); // 고친 것이 없다
  screen.close();

  const edited = await open("고친 글");
  await edited.save();
  expect(api.saveReport).toHaveBeenCalledWith(1, "고친 글", "초안"); // 고치기 시작한 글을 함께 보낸다
  expect(api.confirmReport).not.toHaveBeenCalled();
  expect(edited.status()).toBe("✓ 저장 완료");
  expect(edited.saveButton().disabled).toBe(true);
  edited.close();
});

it.each([
  [new ApiError(500, "저장소 오류"), "저장하지 못했습니다"],
  [new ApiError(401, "로그인이 필요합니다."), "새 탭에서 로그인"],
])("임시 저장에 실패하면 글을 그대로 두고 알려 준다", async (error, message) => {
  api.saveReport = vi.fn(() => Promise.reject(error));
  const screen = await open("고친 글");
  await screen.save();

  expect(screen.errors.at(-1)).toContain(message);
  expect(screen.status()).toBe("저장 실패");
  expect(screen.box.value).toBe("고친 글");
  expect(screen.saveButton().disabled).toBe(false);
  screen.close();
});

it("저장 응답만 못 받았으면, 다음 저장은 서버에 들어간 글을 기준으로 보낸다", async () => {
  api.saveReport = vi.fn(() => Promise.reject(new ApiError(0, "연결 끊김")));
  const screen = await open("고친 글");
  await screen.save();

  api.getAnalysis = vi.fn(async () => doc("REPORT", "고친 글")); // 사실은 저장돼 있었다
  api.saveReport = vi.fn(async (_, text) => doc("REPORT", text));
  await screen.type("더 고친 글");
  await screen.save();

  expect(api.saveReport).toHaveBeenCalledWith(1, "더 고친 글", "고친 글");
  expect(screen.status()).toBe("✓ 저장 완료");
  screen.close();
});
