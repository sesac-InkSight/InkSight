// 서버는 초안을 만들었는데 응답을 못 받으면, 상태를 다시 불러와 다음 단계로 갈 수 있어야 한다.
import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { beforeEach, expect, it, vi } from "vitest";
import { ApiError } from "@/lib/api";
import SummarySection from "./SummarySection";
import { notify } from "@/lib/notify";

vi.mock("@/lib/notify", () => ({ askNotifyPermission: vi.fn(), notify: vi.fn() }));

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const doc = (state) => ({ id: 1, state, summary: {} });
const lost = () => Promise.reject(new ApiError(0, "서버에 연결하지 못했습니다."));
const { api, toast } = vi.hoisted(() => ({ api: {}, toast: vi.fn() }));
vi.mock("@/lib/api", async (original) => ({ ...(await original()), api }));
vi.mock("@/components/Toast", () => ({ useToast: () => toast }));

beforeEach(() => {
  toast.mockClear();
  vi.mocked(notify).mockClear();
  Object.assign(api, {
    aiLimit: vi.fn(async () => null), confirmSummary: vi.fn(lost), getAnalysis: vi.fn(async () => doc("REPORT")) });
});

async function pressConfirm() {
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  const errors = [];
  const setDoc = vi.fn();
  const run = (task) => task().catch((e) => errors.push(e.message));
  await act(async () => root.render(createElement(SummarySection, { doc: doc("SUMMARY"), setDoc, busy: false, run })));
  await act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent === "점수 확정 (보고서 AI 작성)").click());
  act(() => root.unmount());
  return { errors, setDoc };
}

it("초안이 이미 만들어졌으면 불러와서 보여 준다", async () => {
  const { errors, setDoc } = await pressConfirm();
  expect(setDoc).toHaveBeenCalledWith(doc("REPORT"));
  expect(errors).toEqual([]);
  expect(toast).toHaveBeenCalledWith(expect.stringContaining("불러왔습니다"));
  expect(notify).toHaveBeenCalledWith("보고서 초안이 만들어졌습니다", expect.any(String));
});

it.each([
  ["아직 만들어지지 않았으면", async () => doc("SUMMARY")],
  ["상태도 불러오지 못하면", lost],
])("%s 원래 오류를 알리고 화면의 고친 값을 건드리지 않는다", async (_, getAnalysis) => {
  api.getAnalysis = vi.fn(getAnalysis);
  const { errors, setDoc } = await pressConfirm();
  expect(errors).toEqual(["서버에 연결하지 못했습니다."]);
  expect(setDoc).not.toHaveBeenCalled();
  expect(notify).toHaveBeenCalledWith("보고서 초안을 만들지 못했습니다", expect.any(String));
});
