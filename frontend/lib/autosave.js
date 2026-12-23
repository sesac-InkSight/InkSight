// 검사 기록 자동 저장의 상태 전환. 화면(React)과 상관없이 돌아서 타이머를 바꿔 끼워 시험할 수 있다(lib/autosave.test.mjs).
//
// 규칙
// - 내용이 바뀌면 5초 뒤에 한 번 보낸다(계속 쓰는 중에도 미뤄지지 않는다).
// - 연결 끊김(0), 로그인 풀림(401), 너무 잦은 요청(429), 서버 오류(5xx)는 4초마다 다시 보낸다.
// - 그 밖의 4xx(분석이 시작된 검사, 지워진 검사, 권한 없음 등)는 몇 번을 보내도 같은 답이라 저장을 멈추고(halted) 이유를 알린다.
// - 다른 탭이 먼저 저장했다는 답(RECORD_CONFLICT)이면 저장을 멈추고(conflict) 어느 쪽을 쓸지 사용자가 정할 때까지 보내지 않는다.
// - 화면을 떠날 때 보내기를 기다리던 내용은 한 번 보내 두고, 그 뒤에는 다시 시도하지 않는다.

export const AUTOSAVE_MS = 5000;
export const RETRY_MS = 4000;

export const initialAutosave = { status: "saved", loggedOut: false, conflict: false, halted: false, haltedMessage: "" };

// 다시 보내면 성공할 수 있는 오류
export const retryable = (e) => e.status === 0 || e.status === 401 || e.status === 429 || e.status >= 500;

/**
 * save(items, version) → { recordVersion }  서버에 보낸다. 실패하면 status·code·message가 있는 오류를 던진다.
 * getItems() → 보낼 반응 목록, onState(state) → 상태가 바뀔 때, onFailure(error) → 연달아 실패하는 동안 처음 한 번만.
 * status: saved | dirty | saving | error | conflict | halted
 */
export function createAutosave({
  save,
  getItems,
  onState,
  onFailure = () => {},
  setTimer = setTimeout,
  clearTimer = clearTimeout,
  delay = AUTOSAVE_MS,
  retryDelay = RETRY_MS,
}) {
  let state = initialAutosave;
  let version = 0; // 마지막으로 받은 기록 번호. 보낼 때 함께 보내 두 탭의 덮어쓰기를 막는다
  let timer = null;
  let chain = Promise.resolve(); // 보내기를 한 번에 하나씩 차례로 한다
  let alive = true;
  let notified = false; // 실패 알림은 연달아 실패하는 동안 한 번만 띄운다(그다음은 상태 표시가 알려 준다)

  const set = (patch) => {
    state = { ...state, ...patch };
    onState(state);
  };
  const stopTimer = () => {
    clearTimer(timer);
    timer = null;
  };
  const blocked = () => state.conflict || state.halted;

  const conflicted = () => {
    stopTimer();
    set({ status: "conflict", conflict: true });
  };
  const halt = (message) => {
    stopTimer();
    set({ status: "halted", halted: true, haltedMessage: message });
  };

  const run = async () => {
    if (blocked()) return false; // 어느 쪽을 쓸지 정하기 전이나 멈춘 뒤에는 보내지 않는다
    set({ status: "saving" });
    try {
      const res = await save(getItems(), version);
      version = res?.recordVersion ?? version;
      notified = false;
      set({ status: "saved", loggedOut: false });
      return true;
    } catch (e) {
      if (e.code === "RECORD_CONFLICT") {
        conflicted();
        return false;
      }
      if (!retryable(e)) {
        halt(e.message);
        return false;
      }
      set({ status: "error", loggedOut: e.status === 401 });
      if (e.status !== 401 && !notified) onFailure(e); // 로그인이 풀린 것은 안내 띠가 알려 주므로 알림은 띄우지 않는다
      notified = true;
      if (alive) timer = setTimer(flush, retryDelay); // 화면을 떠난 뒤에는 다시 보내지 않는다
      return false;
    }
  };

  const flush = () => {
    stopTimer();
    chain = chain.then(run);
    return chain;
  };

  return {
    get state() {
      return state;
    },
    get version() {
      return version;
    },
    setVersion(v) {
      version = v ?? 0;
    },
    /** 내용이 바뀌었다. 멈춘 동안은 화면에서만 고치고, 어느 쪽을 쓸지 정한 뒤에 보낸다 */
    touch() {
      if (blocked()) return;
      set({ status: "dirty" });
      if (!timer) timer = setTimer(flush, delay);
    },
    flush,
    /** 이미 나간 보내기가 끝날 때까지 기다린다(검사 완료처럼 저장을 직접 보내기 전에 쓴다) */
    settle() {
      stopTimer();
      return chain;
    },
    /** 검사 완료처럼 반응 전체를 직접 보낼 때. send(items, version) → { recordVersion }. { ok, result?, error?, blocked? } */
    async submit(send) {
      await this.settle();
      if (state.conflict) return { ok: false, blocked: true };
      set({ status: "saving" });
      try {
        const result = await send(getItems(), version);
        version = result?.recordVersion ?? version;
        notified = false;
        set({ status: "saved" });
        return { ok: true, result };
      } catch (error) {
        if (error.code === "RECORD_CONFLICT") conflicted();
        else set({ status: "error" });
        return { ok: false, error };
      }
    },
    /** 서버의 최신 기록을 받아 화면을 바꿨다(충돌·저장 중단을 풀고 처음 상태로) */
    reset(v) {
      version = v ?? 0;
      set({ ...initialAutosave });
    },
    /** 충돌에서 "이 화면 내용으로 덮어쓰기"를 골랐다. 받은 기록 번호로 바로 다시 보낸다 */
    overwrite(v) {
      version = v ?? 0;
      set({ status: "dirty", conflict: false });
      return flush();
    },
    /** 화면이 열렸다(개발 모드는 효과를 한 번 지웠다 다시 켠다) */
    activate() {
      alive = true;
    },
    /** 화면을 떠났다. 기다리던 내용은 한 번 보내 두고 그 뒤에는 다시 시도하지 않는다 */
    dispose() {
      alive = false;
      if (timer) flush();
      stopTimer();
    },
  };
}
