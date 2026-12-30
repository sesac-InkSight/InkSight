// 실행: npm test
import assert from "node:assert/strict";
import test from "node:test";
import { POLL_INTERVAL_MS, POLL_LIMIT_MS, POLL_MISSES, pollAnalysis } from "./pollAnalysis.js";

const err = (status, message = `e${status}`) => Object.assign(new Error(message), { status });

// 가짜 시간: sleep이 시계를 그만큼 앞으로 보낸다. 답은 순서대로 꺼내 쓰고, Error면 던진다
function setup(replies, opts = {}) {
  let t = 0;
  const queue = [...replies];
  const log = { started: 0, statusCalls: 0, fetched: 0, progress: [], sleeps: [] };
  const run = () =>
    pollAnalysis({
      start: async () => void log.started++,
      status: async () => {
        log.statusCalls++;
        const r = queue.shift();
        if (r instanceof Error) throw r;
        return r;
      },
      fetchResult: async () => (log.fetched++, { id: 1, state: "ENCODING" }),
      onProgress: (s) => log.progress.push(s),
      sleep: async (ms) => {
        log.sleeps.push(ms);
        t += opts.stepMs ?? ms;
      },
      now: () => t,
      alive: opts.alive,
    });
  return { run, log };
}

const RUNNING = { status: "RUNNING" };
const DONE = { status: "DONE" };

test("DONE이 오면 결과를 한 번 가져와 돌려준다", async () => {
  const { run, log } = setup([RUNNING, RUNNING, DONE]);
  assert.deepEqual(await run(), { id: 1, state: "ENCODING" });
  assert.equal(log.started, 1);
  assert.equal(log.statusCalls, 3);
  assert.equal(log.fetched, 1);
  assert.deepEqual(log.sleeps, [POLL_INTERVAL_MS, POLL_INTERVAL_MS, POLL_INTERVAL_MS]);
});

test("진행 중에는 전체 반응 수가 있을 때만 진행 상태를 넘긴다", async () => {
  const { run, log } = setup([RUNNING, { status: "RUNNING", done: 3, total: 14 }, DONE]);
  await run();
  assert.deepEqual(log.progress, [{ status: "RUNNING", done: 3, total: 14 }]);
});

test("FAILED는 서버가 준 이유로, 이유가 없으면 기본 문구로 알린다", async () => {
  await assert.rejects(setup([{ status: "FAILED", error: "AI 사용 한도를 넘었습니다." }]).run(), /한도를 넘었습니다/);
  await assert.rejects(setup([{ status: "FAILED" }]).run(), /분석하지 못했습니다/);
});

test("NONE(서버를 다시 켜서 기록이 없음)은 중단으로 알리고 결과를 가져오지 않는다", async () => {
  const { run, log } = setup([RUNNING, { status: "NONE" }]);
  await assert.rejects(run(), /분석이 중단되었습니다/);
  assert.equal(log.fetched, 0);
});

test("연결 끊김(0)과 서버 오류(5xx)는 다시 확인하고, 성공하면 계속한다", async () => {
  const { run, log } = setup([err(0), err(503), err(500), err(502), DONE]); // 연달아 4번 실패 뒤 성공
  assert.ok(await run());
  assert.equal(log.statusCalls, 5);
});

test("연달아 실패가 한도에 닿으면 마지막 오류를 알린다", async () => {
  const { run, log } = setup(Array.from({ length: POLL_MISSES }, () => err(503, "서버 오류")));
  await assert.rejects(run(), /서버 오류/);
  assert.equal(log.statusCalls, POLL_MISSES);
});

test("성공이 끼면 실패 횟수를 처음부터 센다", async () => {
  const fails = (n) => Array.from({ length: n }, () => err(0));
  const { run } = setup([...fails(POLL_MISSES - 1), RUNNING, ...fails(POLL_MISSES - 1), DONE]);
  assert.ok(await run());
});

test("로그인 풀림·없는 검사·권한 없음은 다시 확인하지 않고 바로 알린다", async () => {
  for (const s of [401, 403, 404, 409]) {
    const { run, log } = setup([err(s), DONE]);
    await assert.rejects(run(), new RegExp(`e${s}`), String(s));
    assert.equal(log.statusCalls, 1, String(s));
  }
});

test("10분이 지나도 안 끝나면 포기하고 오래 걸린다고 알린다", async () => {
  const { run, log } = setup(Array.from({ length: 1000 }, () => RUNNING));
  await assert.rejects(run(), /너무 오래 걸립니다/);
  assert.ok(log.statusCalls <= POLL_LIMIT_MS / POLL_INTERVAL_MS);
  assert.equal(log.fetched, 0);
});

test("화면이 닫혀 alive가 false가 되면 조용히 끝나고 결과를 가져오지 않는다", async () => {
  let open = true;
  const { run, log } = setup([RUNNING, RUNNING, RUNNING], { alive: () => open });
  const p = run();
  open = false; // 첫 확인 전에 닫는다
  assert.equal(await p, undefined);
  assert.equal(log.fetched, 0);
  assert.equal(log.statusCalls, 0);
});
