import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { expect, it, vi } from "vitest";
import OcrPage from "./page";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

const confirm = vi.hoisted(() => vi.fn());
const upload = vi.hoisted(() => vi.fn(async () => ({ id: 1, status: "PENDING" })));
const read = vi.hoisted(() =>
  vi.fn(async () => ({ id: 1, status: "DONE", result: { cards: [{ cardNo: 1, responses: [{ responseText: "나비" }] }] } })),
);
vi.mock("next/navigation", () => ({ useParams: () => ({ id: "1" }), useRouter: () => ({ push: () => {} }) }));
vi.mock("@/components/TopBar", () => ({ default: () => null }));
vi.mock("@/lib/notify", () => ({ askNotifyPermission: () => {}, notify: () => {} }));
vi.mock("@/lib/shrinkImage", () => ({ shrinkImage: async (f) => f }));
vi.mock("@/lib/api", () => ({
  CARDS: ["I"],
  api: {
    getOcrStatus: async () => ({ available: true }),
    discardOpenOcr: async () => {},
    uploadOcr: (...a) => upload(...a),
    getOcr: (...a) => read(...a),
    confirmOcr: (...a) => confirm(...a),
  },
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

it("이미지 분석과 기록에 추가를 눌러도 포커스가 남는다", async () => {
  URL.createObjectURL = () => "blob:x";
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(OcrPage)));
  const input = host.querySelector('input[type="file"]');
  Object.defineProperty(input, "files", { value: [new File(["x"], "a.jpg", { type: "image/jpeg" })] });
  await act(async () => {
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });
  const press = async (text) => {
    const button = [...host.querySelectorAll("button")].find((b) => b.textContent.startsWith(text));
    button.focus();
    await act(async () => button.click());
    return button;
  };

  await press("이미지 분석");
  expect(document.activeElement.textContent).toMatch(/^AI가 읽은 초안/);

  // 저장에 실패하면 다시 누를 수 있게 그 버튼으로 돌아온다
  confirm.mockRejectedValueOnce(new Error("저장 실패"));
  const save = await press("기록에 추가");
  expect(document.activeElement).toBe(save);

  confirm.mockResolvedValueOnce({ added: 1 });
  await press("기록에 추가");
  expect(document.activeElement.textContent).toBe("기록 화면에서 영역 표시하기");
  act(() => root.unmount());
});

it("↑↓와 다시 읽기를 눌러도 포커스가 남는다", async () => {
  URL.createObjectURL = () => "blob:x";
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(OcrPage)));
  const input = host.querySelector('input[type="file"]');
  const files = ["a.jpg", "b.jpg", "c.jpg"].map((name) => new File(["x"], name, { type: "image/jpeg" }));
  Object.defineProperty(input, "files", { value: files });
  await act(async () => {
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });
  const photo = (i) => [...host.querySelectorAll("ol > li")][i];
  const press = async (button) => {
    button.focus();
    await act(async () => button.click());
  };
  const arrow = (i, dir) => photo(i).querySelector(`[aria-label="${i + 1}번 사진 ${dir}로 옮기기"]`);

  // 가운데로 옮기면 누른 버튼에 남고, 맨 끝에 닿아 버튼이 꺼지면 반대쪽 버튼으로 간다
  await press(arrow(2, "위"));
  expect(document.activeElement).toBe(arrow(1, "위"));
  await press(arrow(1, "위"));
  expect(document.activeElement).toBe(arrow(0, "아래"));
  await press(arrow(0, "아래"));
  await press(arrow(1, "아래"));
  expect(document.activeElement).toBe(arrow(2, "위"));

  upload.mockRejectedValueOnce(new Error("올리기 실패"));
  await press([...host.querySelectorAll("button")].find((b) => b.textContent.startsWith("이미지 분석")));
  await press([...host.querySelectorAll("button")].find((b) => b.textContent === "다시 읽기"));
  expect(document.activeElement.textContent).toBe("1번 사진");
  act(() => root.unmount());
});

it("기록에 추가가 꺼지면 이유와 고칠 곳을 알려 준다", async () => {
  URL.createObjectURL = () => "blob:x";
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(OcrPage)));
  const pick = async (name) => {
    const input = host.querySelector('input[type="file"]');
    Object.defineProperty(input, "files", { configurable: true, value: [new File(["x"], name, { type: "image/jpeg" })] });
    await act(async () => {
      input.dispatchEvent(new Event("change", { bubbles: true }));
    });
  };
  const button = (text) => [...host.querySelectorAll("button")].find((b) => b.textContent.startsWith(text));
  await pick("a.jpg");
  await act(async () => button("이미지 분석").click());
  expect(button("기록에 추가").disabled).toBe(false);

  const answer = host.querySelector('input[aria-label="1번 반응"]');
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(answer, "가".repeat(201));
    answer.dispatchEvent(new Event("input", { bubbles: true }));
  });
  expect(answer.getAttribute("aria-invalid")).toBe("true");
  expect(host.textContent).toContain("200자를 넘은 곳: I번 카드 1번");

  await pick("b.jpg"); // 분석하지 않은 사진
  expect(button("기록에 추가").disabled).toBe(true);
  expect(host.textContent).toContain("아직 분석하지 않은 사진이 있습니다");
  act(() => root.unmount());
});

it("확인이 필요한 카드 탭은 색 말고도 !로 알려 준다", async () => {
  URL.createObjectURL = () => "blob:x";
  read.mockResolvedValueOnce({
    id: 1,
    status: "DONE",
    result: { cards: [{ cardNo: 1, responses: [{ responseText: "나비", needsReview: true }] }] },
  });
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(OcrPage)));
  const input = host.querySelector('input[type="file"]');
  Object.defineProperty(input, "files", { value: [new File(["x"], "a.jpg", { type: "image/jpeg" })] });
  await act(async () => {
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });
  const button = (text) => [...host.querySelectorAll("button")].find((b) => b.textContent.startsWith(text));
  await act(async () => button("이미지 분석").click());

  // 방향키로 움직이는 탭이 아니라 누름 버튼이다
  expect(host.querySelector('[role="tablist"], [role="tab"]')).toBeNull();
  const tab = () => host.querySelector('[role="group"][aria-label="카드 선택"] button');
  expect(tab().getAttribute("aria-pressed")).toBe("true");
  expect(tab().textContent).toMatch(/^! I1/);
  await act(async () => button("확인했음").click());
  expect(tab().textContent).toMatch(/^I1/);
  act(() => root.unmount());
});

it("사진과 행마다 있는 버튼은 몇 번 것인지 이름으로 알려 준다", async () => {
  URL.createObjectURL = () => "blob:x";
  read.mockResolvedValueOnce({
    id: 1,
    status: "DONE",
    result: { cards: [{ cardNo: 1, responses: [{ responseText: "나비", needsReview: true }] }] },
  });
  upload.mockResolvedValueOnce({ id: 1, status: "PENDING" }).mockRejectedValueOnce(new Error("올리기 실패"));
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(OcrPage)));
  const input = host.querySelector('input[type="file"]');
  const files = ["a.jpg", "b.jpg"].map((name) => new File(["x"], name, { type: "image/jpeg" }));
  Object.defineProperty(input, "files", { value: files });
  await act(async () => {
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });
  await act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent.startsWith("이미지 분석")).click());

  const names = [...host.querySelectorAll("ol li button")].map((b) => b.getAttribute("aria-label"));
  expect(names).toEqual(["1번 사진 삭제", "2번 사진 다시 읽기", "2번 사진 삭제", "1번 반응 확인했음", "1번 반응 삭제"]);
  act(() => root.unmount());
});

it("값을 채워도 반응과 질문 단계의 이름이 화면에 보인다", async () => {
  URL.createObjectURL = () => "blob:x";
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(OcrPage)));
  const input = host.querySelector('input[type="file"]');
  Object.defineProperty(input, "files", { value: [new File(["x"], "a.jpg", { type: "image/jpeg" })] });
  await act(async () => {
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });
  await act(async () => [...host.querySelectorAll("button")].find((b) => b.textContent.startsWith("이미지 분석")).click());

  const nameOf = (label) => host.querySelector(`input[aria-label="${label}"]`).closest("label")?.textContent;
  expect(nameOf("1번 반응")).toBe("반응");
  expect(nameOf("1번 질문 단계")).toBe("질문 단계");
  act(() => root.unmount());
});

it("사진을 누르면 원본이 새 탭에서 열린다", async () => {
  URL.createObjectURL = () => "blob:x";
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await act(async () => root.render(createElement(OcrPage)));
  const input = host.querySelector('input[type="file"]');
  Object.defineProperty(input, "files", { value: [new File(["x"], "a.jpg", { type: "image/jpeg" })] });
  await act(async () => {
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });

  const link = host.querySelector('img[alt="1번 사진"]').closest("a");
  expect(link?.getAttribute("href")).toBe("blob:x");
  expect(link.getAttribute("target")).toBe("_blank");
  expect(link.textContent).toBe("원본 크게 보기 (새 탭)");
  act(() => root.unmount());
});
