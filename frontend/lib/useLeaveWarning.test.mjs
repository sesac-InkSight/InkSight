// 실행: node --test --experimental-test-module-mocks lib/useLeaveWarning.test.mjs
import assert from "node:assert/strict";
import test, { mock } from "node:test";

mock.module("react", { namedExports: { useEffect: (fn) => fn() } });
const { useLeaveWarning } = await import("./useLeaveWarning.js");

test("다른 화면으로 가는 링크는 확인 창을 띄우고, 예외로 준 경로는 띄우지 않는다", () => {
  let click;
  let asked = 0;
  globalThis.Element = class {};
  globalThis.window = { location: { href: "http://x/exams/1/record" }, addEventListener() {}, confirm: () => (asked++, false) };
  globalThis.document = { addEventListener: (_, fn) => (click = fn) };
  useLeaveWarning(true, "m", "/exams/1/analysis");

  const press = (href) => {
    const link = { href, hasAttribute: () => false, getAttribute: () => null };
    const target = Object.assign(new Element(), { closest: () => link });
    let blocked = false;
    click({ target, button: 0, preventDefault: () => (blocked = true), stopPropagation() {} });
    return blocked;
  };

  assert.equal(press("http://x/notices"), true);
  assert.equal(press("http://x/exams/1/analysis#coding"), false);
  assert.equal(asked, 1);
});

test("뒤로 가기: 취소하면 방문 기록을 다시 쌓고, 확인하면 한 칸 더 뒤로 간다", () => {
  let pop;
  let answer = false;
  let backs = 0;
  const stack = [{}];
  const history = {
    get state() { return stack.at(-1); },
    pushState: (s) => stack.push(s),
    back: () => backs++,
  };
  globalThis.window = {
    location: { pathname: "/exams/1/record", href: "http://x/exams/1/record" },
    history,
    confirm: () => answer,
    addEventListener: (type, fn) => type === "popstate" && (pop = fn),
    removeEventListener() {},
  };
  globalThis.document = { addEventListener() {} };
  useLeaveWarning(true, "m", undefined, true);
  assert.equal(stack.length, 2);

  stack.pop();
  pop();
  assert.equal(stack.length, 2);
  assert.equal(backs, 0);

  stack.pop();
  answer = true;
  pop();
  assert.equal(backs, 1);
});
