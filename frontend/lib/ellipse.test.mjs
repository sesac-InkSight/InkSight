// 실행: npm test
import assert from "node:assert/strict";
import test from "node:test";
import { isBigEnough, MIN_RADIUS, toEllipse, toPoint } from "./ellipse.js";

const rect = { left: 100, top: 50, width: 200, height: 400 };

test("화면 좌표를 그림 안 0~1 좌표로 바꾼다", () => {
  assert.deepEqual(toPoint(200, 250, rect), { x: 0.5, y: 0.5 });
  assert.deepEqual(toPoint(100, 50, rect), { x: 0, y: 0 });
});

test("그림 밖으로 끌면 가장자리로 모은다", () => {
  assert.deepEqual(toPoint(-500, 9999, rect), { x: 0, y: 1 });
  assert.deepEqual(toPoint(9999, -500, rect), { x: 1, y: 0 });
});

test("크기가 0인 그림(이미지 실패)은 좌표를 만들지 않는다", () => {
  assert.equal(toPoint(5, 5, { left: 0, top: 0, width: 0, height: 0 }), null);
  assert.equal(toPoint(5, 5, { left: 0, top: 0, width: 100, height: 0 }), null);
});

test("두 점을 지나는 사각형에 맞는 타원이 되고 끄는 방향과 상관없다", () => {
  const a = { x: 0.2, y: 0.4 };
  const b = { x: 0.6, y: 0.8 };
  const want = { center_x: 0.4, center_y: 0.6, radius_x: 0.2, radius_y: 0.2 };
  for (const [p, q] of [[a, b], [b, a], [{ x: 0.2, y: 0.8 }, { x: 0.6, y: 0.4 }]]) {
    const e = toEllipse(p, q);
    for (const k of Object.keys(want)) assert.ok(Math.abs(e[k] - want[k]) < 1e-9, k);
  }
});

test("누르기만 한 점은 반지름 0이라 버려진다", () => {
  const p = { x: 0.5, y: 0.5 };
  assert.equal(isBigEnough(toEllipse(p, p)), false);
});

test("문턱 바로 아래는 버리고 바로 위는 기록한다", () => {
  const size = (r) => ({ radius_x: r, radius_y: r });
  assert.equal(isBigEnough(size(MIN_RADIUS)), false); // 딱 문턱은 버린다
  assert.equal(isBigEnough(size(MIN_RADIUS - 0.001)), false);
  assert.equal(isBigEnough(size(MIN_RADIUS + 0.001)), true);
});

test("가로나 세로 한쪽만 길면 버린다", () => {
  assert.equal(isBigEnough({ radius_x: 0.4, radius_y: 0 }), false);
  assert.equal(isBigEnough({ radius_x: 0, radius_y: 0.4 }), false);
});
