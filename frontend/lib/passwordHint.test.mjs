import assert from "node:assert/strict";
import test from "node:test";
import { PASSWORD_HINT, PASSWORD_RULE } from "./api.js";

test("비밀번호 안내는 규칙이 거절하는 최대 길이를 알려 준다", () => {
  assert.equal(PASSWORD_RULE.test("a1".repeat(36)), true);
  assert.equal(PASSWORD_RULE.test("a1".repeat(36) + "a"), false);
  assert.match(PASSWORD_HINT, /8~72자/);
});
