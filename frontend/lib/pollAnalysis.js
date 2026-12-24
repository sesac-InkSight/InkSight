// 결과지 분석은 서버가 뒤에서 돌리므로, 시작한 뒤 끝날 때까지 상태를 반복해서 확인하고 결과를 가져온다.
// 화면(React)과 상관없이 돌아서 시간과 서버 답을 바꿔 끼워 시험할 수 있다(lib/pollAnalysis.test.mjs).

export const POLL_INTERVAL_MS = 2000;
export const POLL_LIMIT_MS = 10 * 60 * 1000; // 상태 확인을 이어 가는 최대 시간(차례를 기다린 시간은 빼고 센다)
export const POLL_MISSES = 5; // 연달아 이만큼 실패하면 알린다

/**
 * start() 분석을 시작한다(이미 돌고 있으면 서버가 같은 분석을 가리킨다). status() → { status, error, total, ... }
 * fetchResult() → 끝난 검사. 분석이 끝나면 그 검사를 돌려준다. 화면이 닫혀 alive()가 false면 undefined로 조용히 끝낸다.
 * 실패하면 화면에 보일 문구가 담긴 오류를 던진다. onProgress(s)는 진행 중일 때 전체 반응 수가 있는 상태를 받는다.
 */
export async function pollAnalysis({
  start,
  status,
  fetchResult,
  onProgress = () => {},
  alive = () => true,
  sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
  now = Date.now,
}) {
  await start();
  let giveUp = now() + POLL_LIMIT_MS;
  let misses = 0; // 상태 확인이 연달아 실패한 횟수. 서버는 분석을 계속하므로 잠깐의 실패로 멈추지 않는다
  while (alive()) {
    await sleep(POLL_INTERVAL_MS);
    if (now() > giveUp) throw new Error("분석이 너무 오래 걸립니다. 잠시 후 화면을 새로 고쳐 확인해 주세요.");
    let s;
    try {
      s = await status();
      misses = 0;
    } catch (e) {
      // 연결 끊김(0)과 서버 오류(5xx)만 다시 시도한다. 로그인 풀림·없는 검사 같은 오류는 바로 알린다
      if ((e.status === 0 || e.status >= 500) && ++misses < POLL_MISSES) continue;
      throw e;
    }
    if (s.status === "FAILED") throw new Error(s.error || "분석하지 못했습니다. 잠시 후 다시 시도해 주세요.");
    if (s.status === "NONE") throw new Error("분석이 중단되었습니다. 다시 시도해 주세요.");
    if (s.status === "DONE") return fetchResult();
    if (s.ahead != null) giveUp = now() + POLL_LIMIT_MS;
    // 진행 중: 끝난 반응 수와 예상 시간을, 차례를 기다리는 중이면 대기 순서와 예상 대기 시간을 진행 창에 넘긴다
    if (s.total != null) onProgress(s);
  }
}
