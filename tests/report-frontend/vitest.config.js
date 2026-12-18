import { defineConfig } from "vitest/config";
import react from "@vitejs/plugin-react";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));

// 기본 실행 대상: tests/ 아래 #32(154) + PR #31(17) + PR #36(24) + PR #40(172) + PR #45(25) = 392개. 정상 통과 391개 + it.fails 예상 실패 1개.
// legacy/autosave(구 자동 저장 테스트)는 tests/ 밖에 있어 기본 실행에서 빠진다 → vitest.legacy.config.js
export const shared = {
  plugins: [react({ include: /\.(js|jsx)$/ })],
  esbuild: { loader: "jsx", include: /\.js$/, exclude: /node_modules/, jsx: "automatic" },
  resolve: {
    alias: {
      "@": path.resolve(here, "app-copy"),
      "next/link": path.resolve(here, "stubs/next-link.js"),
      "next/navigation": path.resolve(here, "stubs/next-navigation.js"),
    },
  },
};

export default defineConfig({
  ...shared,
  test: {
    environment: "jsdom",
    css: false,
    testTimeout: 20000,
    globalSetup: ["./scripts/global-setup.mjs"],
    include: ["tests/**/*.test.js"],
  },
});
