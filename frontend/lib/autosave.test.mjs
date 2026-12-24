// 실행: node --test lib/
import assert from "node:assert/strict";
import test from "node:test";
import { createAutosave, retryable } from "./autosave.js";

const err = (status, extra = {}) => Object.assign(new Error(`e${status}`), { status, ...extra });

// 가짜 타이머: 예약만 받아 두고 tick()으로 가장 이른 것을 실행한다
function setup(results) {
  const timers = [];
  const calls = [];
  const states = [];
  const failures = [];
  let items = ["a"];
  const queue = [...results];
  const a = createAutosave({
    save: async (it, v) => {
      calls.push({ it, v });
      const r = queue.shift();
      if (r instanceof Error) throw r;
      return r ?? { recordVersion: v + 1 };
    },
    getItems: () => items,
    onState: (s) => states.push(s.status),
    onFailure: (e) => failures.push(e.message),
    setTimer: (fn, ms) => {
      const t = { fn, ms, off: false };
      timers.push(t);
      return t;
    },
    clearTimer: (t) => t && (t.off = true),
  });
  const pending = () => timers.filter((t) => !t.off);
  const tick = async () => {
    const t = pending()[0];
    t.off = true;
    await t.fn(); // flush는 보내기가 끝나면 풀린다
  };
  return { a, calls, states, failures, pending, tick, setItems: (x) => (items = x) };
}

test("재시도할 오류: 연결 끊김·로그인 풀림·429·5xx만", () => {
  for (const s of [0, 401, 429, 500, 503]) assert.equal(retryable(err(s)), true, String(s));
  for (const s of [400, 403, 404, 409, 422]) assert.equal(retryable(err(s)), false, String(s));
});

test("바뀌면 5초 뒤 한 번 보내고 saved가 된다", async () => {
  const t = setup([]);
  t.a.touch();
  t.a.touch(); // 계속 써도 타이머는 하나
  assert.equal(t.pending().length, 1);
  assert.equal(t.pending()[0].ms, 5000);
  await t.tick();
  assert.equal(t.calls.length, 1);
  assert.equal(t.a.state.status, "saved");
  assert.equal(t.a.version, 1);
});

test("5xx는 4초마다 다시 보내고 알림은 처음 한 번만, 성공하면 알림이 다시 켜진다", async () => {
  const t = setup([err(500), err(500), { recordVersion: 3 }, err(0)]);
  t.a.touch();
  await t.tick();
  assert.equal(t.a.state.status, "error");
  assert.equal(t.pending()[0].ms, 4000);
  await t.tick();
  assert.equal(t.failures.length, 1);
  await t.tick(); // 성공
  assert.equal(t.a.state.status, "saved");
  assert.equal(t.pending().length, 0);
  t.a.touch();
  await t.tick(); // 다시 실패 → 새 알림
  assert.equal(t.failures.length, 2);
});

test("401은 loggedOut 표시, 알림 없이 재시도, 성공하면 풀린다", async () => {
  const t = setup([err(401), {}]);
  t.a.touch();
  await t.tick();
  assert.equal(t.a.state.loggedOut, true);
  assert.equal(t.failures.length, 0);
  await t.tick();
  assert.equal(t.a.state.loggedOut, false);
});

test("그 밖의 4xx는 재시도 없이 멈추고 이유를 남기며, 이후 변경은 보내지 않는다", async () => {
  const t = setup([err(409)]);
  t.a.touch();
  await t.tick();
  assert.equal(t.a.state.status, "halted");
  assert.equal(t.a.state.haltedMessage, "e409");
  assert.equal(t.pending().length, 0);
  t.a.touch();
  assert.equal(t.pending().length, 0);
  assert.equal(t.calls.length, 1);
});

test("RECORD_CONFLICT는 멈추고, 덮어쓰기를 고르면 받은 번호로 다시 보낸다", async () => {
  const t = setup([err(409, { code: "RECORD_CONFLICT" }), {}]);
  t.a.touch();
  await t.tick();
  assert.equal(t.a.state.status, "conflict");
  assert.equal(t.pending().length, 0);
  t.a.touch();
  assert.equal(t.pending().length, 0);
  await t.a.overwrite(7);
  assert.equal(t.calls[1].v, 7);
  assert.equal(t.a.state.status, "saved");
  assert.equal(t.a.state.conflict, false);
});

test("최신 기록을 불러오면(reset) 멈춤이 풀리고 다시 저장된다", async () => {
  const t = setup([err(404)]);
  t.a.touch();
  await t.tick();
  t.a.reset(4);
  assert.equal(t.a.state.status, "saved");
  assert.equal(t.a.state.halted, false);
  t.a.touch();
  assert.equal(t.pending().length, 1);
});

test("화면을 떠나면 기다리던 내용은 한 번 보내고, 실패해도 다시 시도하지 않는다", async () => {
  const t = setup([err(500)]);
  t.a.touch();
  t.a.dispose();
  await t.a.settle();
  assert.equal(t.calls.length, 1);
  assert.equal(t.pending().length, 0);
});

test("바뀐 게 없이 떠나면 보내지 않는다", () => {
  const t = setup([]);
  t.a.dispose();
  assert.equal(t.calls.length, 0);
});

test("submit: 충돌 중이면 보내지 않고, 실패하면 error, 성공하면 번호를 받는다", async () => {
  const t = setup([err(409, { code: "RECORD_CONFLICT" })]);
  t.a.touch();
  await t.tick();
  assert.deepEqual(await t.a.submit(async () => ({})), { ok: false, blocked: true });
  const u = setup([]);
  assert.equal((await u.a.submit(async () => { throw err(500); })).ok, false);
  assert.equal(u.a.state.status, "error");
  const r = await u.a.submit(async () => ({ recordVersion: 9 }));
  assert.equal(r.ok, true);
  assert.equal(u.a.version, 9);
  assert.equal(u.a.state.status, "saved");
});
