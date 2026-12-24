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
