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
vi.mock("@/lib/api", () => ({
  CARDS: ["I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"],
  api: {
    getOcrStatus: async () => ({ available: true, limit: 0, used: 0 }),
    discardOpenOcr: async () => {},
    uploadOcr: async () => ({ id: 7, status: "PENDING" }),
    getOcr: async () => ({ id: 7, status: "DONE", result: { cards: [{ cardNo: 1, responses: [{ responseText: "나비" }] }] } }),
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
  Object.defineProperty(input, "files", { value: [new File(["x"], "a.jpg", { type: "image/jpeg" })] });
  await act(async () => {
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });
  await click(button("이미지 분석"));
};
const logoutWarning = () => host.querySelector("#top").dataset.logout;
const leaveByLink = () => click(host.querySelector('a[href="/notices"]'));

beforeEach(async () => {
  URL.createObjectURL = () => "blob:x";
  URL.revokeObjectURL = () => {};
  window.history.replaceState({}, "", "/exams/1/ocr");
  confirm = vi.spyOn(window, "confirm").mockReturnValue(false);
  host = document.body.appendChild(document.createElement("div"));
  root = createRoot(host);
  await act(async () => root.render(createElement(OcrPage)));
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
