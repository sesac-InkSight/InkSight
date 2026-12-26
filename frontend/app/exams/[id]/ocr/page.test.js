import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import OcrPage from "./page";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

vi.mock("next/navigation", () => ({ useParams: () => ({ id: "1" }), useRouter: () => ({ push: () => {} }) }));
vi.mock("next/link", async () => {
  const { createElement } = await import("react");
  return { default: (props) => createElement("a", props) };
});
vi.mock("@/components/TopBar", async () => {
  const { createElement } = await import("react");
  return {
    default: ({ logoutWarning }) =>
      createElement("div", { id: "top", "data-logout": logoutWarning }, createElement("a", { href: "/notices" }, "처음 화면")),
  };
});
vi.mock("@/lib/shrinkImage", () => ({ shrinkImage: async (f) => f }));
vi.mock("@/lib/notify", () => ({ askNotifyPermission: () => {}, notify: () => {} }));
// 서버 상태. quotaOut이면 사진 읽기 AI 사용량이 바닥난 것이고, 그때 올린 사진은 읽지 못한다
const server = vi.hoisted(() => ({ quotaOut: false, jobs: 0, batches: [] }));
vi.mock("@/lib/api", () => ({
  CARDS: ["I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"],
  api: {
    getOcrStatus: async () =>
      server.quotaOut ? { available: false, reason: "AI_QUOTA_EXHAUSTED", limit: 0, used: 0 } : { available: true, limit: 0, used: 0 },
    discardOpenOcr: async () => {},
    deleteOcr: async () => {},
    uploadOcr: async (_, __, batch) => (server.batches.push(batch), { id: ++server.jobs, status: "PENDING" }),
    getOcr: async (id) =>
      server.quotaOut
        ? { id, status: "FAILED", error: "AI 사용량을 모두 썼습니다" }
        : { id, status: "DONE", result: { cards: [{ cardNo: 1, responses: [{ responseText: "나비" }] }] } },
  },
}));

let root;
let host;
let confirm;

const button = (text) => [...host.querySelectorAll("button")].find((b) => b.textContent.startsWith(text));
const click = async (el) => {
  const e = new MouseEvent("click", { bubbles: true, cancelable: true, button: 0 });
  await act(async () => {
    el.dispatchEvent(e);
  });
  return e;
};
// 사진을 올리고 읽기가 끝날 때까지 간다
const readPhoto = async () => {
  const input = host.querySelector('input[type="file"]');
  Object.defineProperty(input, "files", { value: [new File(["x"], "a.jpg", { type: "image/jpeg" })], configurable: true });
  await act(async () => {
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });
  await click(button("이미지 분석"));
};
const logoutWarning = () => host.querySelector("#top").dataset.logout;
const leaveByLink = () => click(host.querySelector('a[href="/notices"]'));

const open = async () => {
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
  await act(async () => root.render(createElement(OcrPage)));
};

beforeEach(async () => {
  server.quotaOut = false;
  URL.createObjectURL = () => "blob:x";
  URL.revokeObjectURL = () => {};
  window.history.replaceState({}, "", "/exams/1/ocr");
  confirm = vi.spyOn(window, "confirm").mockReturnValue(false);
  await open();
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  confirm.mockRestore();
});

describe("사진 판독 화면을 떠날 때", () => {
  it("읽은 결과가 없으면 묻지 않는다", async () => {
    await leaveByLink();
    expect(confirm).not.toHaveBeenCalled();
    expect(logoutWarning()).toBeUndefined();
    expect(window.history.state.leaveGuard).toBeUndefined();
  });

  it("읽은 결과가 있으면 링크, 뒤로 가기, 로그아웃에서 묻는다", async () => {
    await readPhoto();

    expect((await leaveByLink()).defaultPrevented).toBe(true);
    expect(confirm).toHaveBeenCalledTimes(1);

    expect(window.history.state.leaveGuard).toBe(true);
    await act(async () => {
      window.history.replaceState({}, "", "/exams/1/ocr"); // 뒤로 가기로 쌓아 둔 칸이 빠진 상태
      window.dispatchEvent(new PopStateEvent("popstate"));
    });
    expect(confirm).toHaveBeenCalledTimes(2);

    expect(logoutWarning()).toContain("사라집니다");
  });

  it('"기록 화면으로"는 확인 창을 겹쳐 띄우지 않고 화면의 안내 창만 띄운다', async () => {
    await readPhoto();
    await click(host.querySelector('a[href="/exams/1/record"]'));
    expect(confirm).not.toHaveBeenCalled();
    expect(host.textContent).toContain("읽은 결과가 사라집니다");
  });
});

describe("AI 사용량이 바닥날 때", () => {
  const answer = () => host.querySelector('input[aria-label="1번 반응"]');

  it("읽어 둔 결과는 그대로 두고, 더 읽는 것만 막는다", async () => {
    await readPhoto();
    server.quotaOut = true;
    await readPhoto(); // 두 번째 사진은 읽지 못한다

    expect(answer()?.value).toBe("나비");
    expect(host.querySelector('[role="alert"]').textContent).toContain("더는 사진을 읽을 수 없습니다");
    expect(host.querySelector('input[type="file"]').disabled).toBe(true);
    expect(button("다시 읽기").disabled).toBe(true);

    // 읽지 못한 사진을 지우면 읽은 결과를 기록에 추가할 수 있다
    const second = [...host.querySelectorAll("li")].find((li) => li.textContent.startsWith("2번 사진"));
    await click(second.querySelector("button.danger"));
    expect(button("기록에 추가").disabled).toBe(false);
  });

  it("들어올 때부터 바닥이면 안내 창만 띄운다", async () => {
    act(() => root.unmount());
    host.remove();
    server.quotaOut = true;
    await open();
    expect(host.textContent).toContain("AI 사용량을 모두 써서 사진을 읽을 수 없습니다");
    expect(host.querySelector('input[type="file"]')).toBeNull();
  });
});

it("한 번 누른 [이미지 분석]의 사진들은 같은 번호로 올려 1회로 센다", async () => {
  server.batches.length = 0;
  const pickAndRead = async (...names) => {
    const input = host.querySelector('input[type="file"]');
    Object.defineProperty(input, "files", { value: names.map((n) => new File(["x"], n, { type: "image/jpeg" })), configurable: true });
    await act(async () => {
      input.dispatchEvent(new Event("change", { bubbles: true }));
    });
    await click(button("이미지 분석"));
  };

  await pickAndRead("a.jpg", "b.jpg");
  await pickAndRead("c.jpg");

  const [first, second, third] = server.batches;
  expect(first).toBeTruthy();
  expect(second).toBe(first);
  expect(third).not.toBe(first);
});
