import { dirname } from "node:path";
import { fileURLToPath } from "node:url";
import { FlatCompat } from "@eslint/eslintrc";

const compat = new FlatCompat({ baseDirectory: dirname(fileURLToPath(import.meta.url)) });

// Next.js 권장 규칙(React Hooks 규칙, 이미지·링크 규칙, Core Web Vitals)
const config = [
  ...compat.extends("next/core-web-vitals"),
  { ignores: [".next/**", "node_modules/**", "out/**", "build/**", "next-env.d.ts"] },
];

export default config;
