// 실행: npm test. React·DOM 시험 도구가 없어서, react의 훅 4개만 흉내 낸 가짜로 훅의 연결 부분만 확인한다.
import assert from "node:assert/strict";
import test, { mock } from "node:test";

// 호출 순서로 칸을 찾는 최소한의 훅 구현
let slots, idx, rerender, effects;
const fakeReact = {
  useState(init) {
    const i = idx++;
    if (!(i in slots)) slots[i] = init;
    return [slots[i], (v) => { slots[i] = v; rerender(); }];
  },
  useRef(init) {
    const i = idx++;
    if (!(i in slots)) slots[i] = { current: init };
    return slots[i];
  },
  useEffect(fn, deps) {
    const i = idx++;
    const prev = slots[i];
    if (!prev || !deps || deps.some((d, k) => d !== prev.deps[k])) {
      prev?.cleanup?.();
      effects.push(() => { slots[i] = { deps, cleanup: fn() }; });
      slots[i] = { deps, cleanup: prev?.cleanup };
    }
  },
};
mock.module("react", { namedExports: fakeReact });
const { useAutosave } = await import("./useAutosave.js");

function mount(initialProps) {
  slots = {}; effects = [];
  let props = initialProps;
  const out = { calls: 0, results: [] };
  const run = () => {
    idx = 0; out.calls++;
    out.results.push(useAutosave(props)); // eslint-disable-line react-hooks/rules-of-hooks -- 가짜 훅 실행기
    out.last = out.results.at(-1);
    effects.splice(0).forEach((f) => f());
  };
  rerender = run;
  run();
  return {
    out,
    update(p) { props = p; run(); },
    unmount() { Object.values(slots).forEach((s) => s?.cleanup?.()); },
  };
}

const ok = { recordVersion: 1 };

test("제어 객체는 다시 그려도 그대로이고, 상태는 바뀐 값으로 돌아온다", async () => {
  mock.timers.enable({ apis: ["setTimeout"] });
  const sent = [];
  const h = mount({ save: async (it) => (sent.push(it), ok), getItems: () => ["a"] });
  const first = h.out.last[0];
  assert.equal(h.out.last[1].status, "saved");
  first.touch();
  assert.equal(h.out.last[1].status, "dirty");
  assert.equal(h.out.last[0], first);
  mock.timers.tick(5000);
  await first.settle();
  assert.equal(sent.length, 1);
  assert.equal(h.out.last[1].status, "saved");
  h.unmount();
  mock.timers.reset();
});

test("다시 그린 뒤에는 새 save·getItems를 쓴다(옛 클로저로 보내지 않는다)", async () => {
  mock.timers.enable({ apis: ["setTimeout"] });
  const sent = [];
  const h = mount({ save: async () => ok, getItems: () => ["옛"] });
  h.out.last[0].touch();
  h.update({ save: async (it) => (sent.push(it), ok), getItems: () => ["새"] });
  mock.timers.tick(5000);
  await h.out.last[0].settle();
  assert.deepEqual(sent, [["새"]]);
  h.unmount();
  mock.timers.reset();
});

test("실패 알림은 최신 onFailure로 간다", async () => {
  mock.timers.enable({ apis: ["setTimeout"] });
  const seen = [];
  const boom = Object.assign(new Error("끊김"), { status: 0 });
  const h = mount({ save: async () => { throw boom; }, getItems: () => [], onFailure: () => seen.push("옛") });
  h.update({ save: async () => { throw boom; }, getItems: () => [], onFailure: (e) => seen.push(e.message) });
  h.out.last[0].touch();
  mock.timers.tick(5000);
  await h.out.last[0].settle();
  assert.deepEqual(seen, ["끊김"]);
  assert.equal(h.out.last[1].status, "error");
  h.unmount();
  mock.timers.reset();
});

test("화면을 떠나면 대기 중인 내용을 한 번 보내고 재시도 타이머를 남기지 않는다", async () => {
  mock.timers.enable({ apis: ["setTimeout"] });
  let n = 0;
  const h = mount({ save: async () => { n++; throw Object.assign(new Error("x"), { status: 500 }); }, getItems: () => [] });
  const a = h.out.last[0];
  const idle = () => new Promise((r) => setImmediate(r));
  a.touch();
  h.unmount();
  await idle();
  assert.equal(n, 1); // 떠날 때 한 번 보냈다
  mock.timers.tick(60000);
  await idle();
  assert.equal(n, 1); // 실패했어도 재시도 타이머가 없다
  mock.timers.reset();
});
