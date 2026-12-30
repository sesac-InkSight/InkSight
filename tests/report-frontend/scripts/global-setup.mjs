// vitest 시작 시 한 번 실행: app-copy/ 를 최신 frontend 코드로 새로 만든다.
// `npm test` 든 `npx vitest run ...` 이든 항상 거치므로 오래된 복사본으로 테스트가 돌지 않는다.
// 예외: tools/mutate.py 처럼 app-copy 에 의도적으로 변이를 넣은 경우에만 REPORT_FE_SKIP_COPY=1 로 건너뛴다.
import fs from "node:fs";
import path from "node:path";
import { prepareAppCopy, APP_COPY } from "./prepare-app-copy.mjs";

export default function setup() {
  if (process.env.REPORT_FE_SKIP_COPY === "1") {
    if (!fs.existsSync(path.join(APP_COPY, ".app-copy.json"))) {
      throw new Error("[app-copy] REPORT_FE_SKIP_COPY=1 이지만 app-copy/ 가 없습니다. 먼저 `npm run copy-app` 을 실행하세요.");
    }
    console.warn("[app-copy] REPORT_FE_SKIP_COPY=1 → 복사를 건너뜁니다(변이 시험 전용). 일반 회귀 테스트에서는 쓰지 마세요.");
    return;
  }
  prepareAppCopy();
}
