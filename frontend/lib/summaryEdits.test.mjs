// 실행: npm test
import assert from "node:assert/strict";
import test from "node:test";
import { buildPayload, toType } from "./summaryEdits.js";

const summary = {
  core: { R: 14, L: 0.4, EB: { left: 7, right: 4.5 }, Style: "내향" },
  affect: { "FC:CF+C": { left: 3, right: 2 } },
};

test("원래 숫자인 칸은 숫자로, 그 밖은 입력한 글 그대로 보낸다", () => {
  assert.equal(toType("15", 14), 15);
  assert.equal(toType("0.5", 0.4), 0.5);
  assert.equal(toType("-2", 14), -2);
  assert.equal(toType("외향", "내향"), "외향");
  assert.equal(toType("15", undefined), "15"); // 원래 값이 없던 칸
});

test("숫자 칸에 숫자가 아닌 글은 그대로 보내 서버가 거절하게 한다", () => {
  assert.equal(toType("abc", 14), "abc");
  assert.equal(toType("  ", 14), "  "); // 공백만 있으면 숫자 0이 되지 않는다
  assert.equal(toType("1,5", 14), "1,5");
});

test("일반 칸을 구역별로 묶어 보낸다", () => {
  assert.deepEqual(buildPayload({ core: { R: "20", Style: "외향" } }, summary), {
    core: { R: 20, Style: "외향" },
  });
});

test("a:b 칸은 왼쪽·오른쪽 숫자로 나눈다", () => {
  assert.deepEqual(buildPayload({ core: { EB: "8:3" } }, summary), { core: { EB: { left: 8, right: 3 } } });
  assert.deepEqual(buildPayload({ core: { EB: " 8 : 3.5 " } }, summary), { core: { EB: { left: 8, right: 3.5 } } });
});

test("한쪽을 비우면 그쪽은 지금 값을 유지한다", () => {
  assert.deepEqual(buildPayload({ core: { EB: ":3" } }, summary), { core: { EB: { left: 7, right: 3 } } });
  assert.deepEqual(buildPayload({ core: { EB: "9:" } }, summary), { core: { EB: { left: 9, right: 4.5 } } });
  assert.deepEqual(buildPayload({ core: { EB: "9" } }, summary), { core: { EB: { left: 9, right: 4.5 } } }); // 콜론이 없으면 왼쪽만
  assert.deepEqual(buildPayload({ core: { EB: ":" } }, summary), { core: { EB: { left: 7, right: 4.5 } } });
});

test("세 조각 이상이면 앞의 둘만 쓴다", () => {
  assert.deepEqual(buildPayload({ core: { EB: "1:0:2" } }, summary), { core: { EB: { left: 1, right: 0 } } });
});

test("여러 구역을 한 번에 보내고, 안 고친 칸은 넣지 않는다", () => {
  const out = buildPayload({ core: { R: "15" }, affect: { "FC:CF+C": "4:1" } }, summary);
  assert.deepEqual(out, { core: { R: 15 }, affect: { "FC:CF+C": { left: 4, right: 1 } } });
  assert.deepEqual(buildPayload({}, summary), {});
});

test("요약에 없는 구역이나 항목을 고쳐도 죽지 않는다", () => {
  assert.deepEqual(buildPayload({ nope: { X: "5" } }, summary), { nope: { X: "5" } });
});
