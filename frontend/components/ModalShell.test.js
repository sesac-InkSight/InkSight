import { act, createElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import ModalShell, { modalOpen } from "./ModalShell";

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
      { className: "backdrop", label: "시험", onClose },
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

  it("modalOpen은 창이 떠 있는 동안만 true다", () => {
    const { close } = open(() => {});
    expect(modalOpen()).toBe(true);
    close();
    expect(modalOpen()).toBe(false);
  });
});
