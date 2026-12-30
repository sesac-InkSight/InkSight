import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import ModalShell, { modalOpen } from "./ModalShell";
import SuggestInput from "./SuggestInput";

globalThis.IS_REACT_ACT_ENVIRONMENT = true;

// jsdom은 화면 배치를 하지 않아 offsetParent가 늘 null이다. 보이는 요소로 치도록 맞춘다.
beforeAll(() => {
  Object.defineProperty(HTMLElement.prototype, "offsetParent", {
    get() {
      return this.parentNode;
    },
  });
});

let root;
let host;

// 모달 밖 버튼(opener)을 먼저 포커스한 채 모달을 연다. 모달 안에는 버튼 a, b가 있다.
function open(onClose) {
  host = document.body.appendChild(document.createElement("div"));
  host.innerHTML = '<button id="opener">열기</button><div id="mount"></div>';
  const opener = host.querySelector("#opener");
  opener.focus();
  root = createRoot(host.querySelector("#mount"));
  const modal = () =>
    createElement(
      ModalShell,
      { label: "시험", onClose },
      createElement("button", { id: "a" }, "a"),
      createElement("button", { id: "b" }, "b"),
    );
  act(() => root.render(modal()));
  return { opener, close: () => act(() => root.render(null)) };
}

function key(k, init = {}) {
  const e = new KeyboardEvent("keydown", { key: k, bubbles: true, cancelable: true, ...init });
  act(() => {
    document.activeElement.dispatchEvent(e);
  });
  return e;
}

const $ = (id) => document.getElementById(id);

afterEach(() => {
  act(() => root?.unmount());
  host?.remove();
  root = host = undefined;
});

describe("ModalShell", () => {
  it("열면 포커스가 창 안으로 들어가고, 닫으면 열던 자리로 돌아온다", () => {
    const { opener, close } = open(() => {});
    expect($("a")).toBe(document.activeElement);

    close();
    expect(document.activeElement).toBe(opener);
  });

  it("Tab은 창 안에서만 돈다", () => {
    open(() => {});
    $("b").focus();
    key("Tab");
    expect(document.activeElement).toBe($("a"));

    key("Tab", { shiftKey: true });
    expect(document.activeElement).toBe($("b"));
  });

  it("포커스가 창 밖에 있을 때 Tab을 누르면 창 안으로 끌어온다", () => {
    const { opener } = open(() => {});
    opener.focus();
    const e = key("Tab");
    expect(e.defaultPrevented).toBe(true);
    expect(document.activeElement).toBe($("a"));
  });

  it("Esc는 onClose를 한 번 부르고 뒤 화면으로 번지지 않는다", () => {
    const onClose = vi.fn();
    const behind = vi.fn();
    window.addEventListener("keydown", behind);
    open(onClose);

    key("Escape");
    window.removeEventListener("keydown", behind);
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(behind).not.toHaveBeenCalled();
  });

  it("한글 입력 중(isComposing)의 Esc는 창을 닫지 않는다", () => {
    const onClose = vi.fn();
    open(onClose);
    key("Escape", { isComposing: true });
    expect(onClose).not.toHaveBeenCalled();
  });

  it("onClose가 없으면 Esc를 건드리지 않는다", () => {
    open(undefined);
    expect(key("Escape").defaultPrevented).toBe(false);
  });

  it("추천 목록이 떠 있을 때 Esc는 목록만 닫고, 한 번 더 누르면 창을 닫는다", async () => {
    vi.useFakeTimers();
    const onClose = vi.fn();
    host = document.body.appendChild(document.createElement("div"));
    root = createRoot(host);
    const modal = (value) =>
      createElement(
        ModalShell,
        { label: "시험", onClose },
        createElement(SuggestInput, {
          value,
          onChange: (v) => root.render(modal(v)),
          search: async () => ["서울병원"],
          toText: (h) => h,
          toNote: () => "",
          getKey: (h) => h,
        }),
      );
    act(() => root.render(modal("")));
    const input = host.querySelector("input");
    act(() => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(input, "서울");
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
    await act(() => vi.advanceTimersByTimeAsync(200));
    expect(input.getAttribute("aria-expanded")).toBe("true");

    key("Escape");
    expect(input.getAttribute("aria-expanded")).toBe("false");
    expect(onClose).not.toHaveBeenCalled();

    key("Escape");
    expect(onClose).toHaveBeenCalledTimes(1);
    vi.useRealTimers();
  });

  it("modalOpen은 창이 떠 있는 동안만 true다", () => {
    const { close } = open(() => {});
    expect(modalOpen()).toBe(true);
    close();
    expect(modalOpen()).toBe(false);
  });
});
