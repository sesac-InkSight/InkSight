import { fileURLToPath } from "node:url";
import { defineConfig } from "vitest/config";

// 화면 코드가 .js 파일 안에 JSX를 쓰므로 .js도 JSX로 읽게 한다(Next 15와 같은 자동 JSX 방식).
export default defineConfig({
  plugins: [
    {
      // Vite는 파일 확장자로 문법을 정하므로, .js도 JSX로 읽도록 확장자만 jsx로 바꿔 변환한다
      name: "js-as-jsx",
      enforce: "pre",
      async transform(code, id) {
        if (!/\/(components|app)\/.*\.js$/.test(id) || id.includes("node_modules")) return null;
        const { transformWithOxc } = await import("vite");
        return transformWithOxc(code, id.replace(/\.js$/, ".jsx"), { jsx: { runtime: "automatic" } });
      },
    },
  ],
  resolve: { alias: { "@": fileURLToPath(new URL(".", import.meta.url)) } }, // jsconfig.json의 @/ 경로
  test: { environment: "jsdom", include: ["**/*.test.js"], exclude: ["node_modules/**", ".next/**"] },
});
