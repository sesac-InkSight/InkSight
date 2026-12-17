import { defineConfig } from "vitest/config";
import { shared } from "./vitest.config.js";

// 보관용: #32 이전 "자동 저장" 동작을 검증하던 테스트 29개.
// 현재 운영 코드는 수동 저장으로 바뀌어 기대 동작이 다르므로 기본 회귀 대상이 아니다(README 참고).
export default defineConfig({
  ...shared,
  test: {
    environment: "jsdom",
    css: false,
    testTimeout: 20000,
    globalSetup: ["./scripts/global-setup.mjs"],
    include: ["legacy/autosave/**/*.test.js"],
  },
});
