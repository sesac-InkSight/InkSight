// 코드에서 읽는 환경 변수가 .env.example에 빠지면 실패한다. 예시에 적혀 있어야 경고 모달(envCheck.js)이 알려 줄 수 있다.
import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import path from "node:path";
import { test } from "node:test";
import { describeEnv, parseEnv } from "./envCheck.js";

const ROOT = path.join(import.meta.dirname, "../..");
const NAME = "([A-Z][A-Z0-9_]*)";
const SOURCES = [
  {
    example: ".env.example",
    dirs: ["backend/src/main"],
    files: /\.(java|ya?ml|properties)$/,
    reads: [`\\$\\{${NAME}[:}]`, `getenv\\(\\s*"${NAME}"`],
  },
  {
    example: "ai-server/.env.example",
    dirs: ["ai-server/app"],
    files: /\.py$/,
    reads: [`(?:getenv|environ\\.get|_int|_float)\\(\\s*["']${NAME}["']`, `environ\\[\\s*["']${NAME}["']`],
  },
  {
    example: "frontend/.env.example",
    dirs: ["frontend/app", "frontend/components", "frontend/lib"],
    files: /(?<!\.test)\.m?js$/,
    reads: [`process\\.env\\.${NAME}`],
  },
];
const BUILT_IN = ["NODE_ENV"];

for (const s of SOURCES) {
  test(`코드에서 읽는 환경 변수는 모두 ${s.example}에 있다`, () => {
    // 꼭 채우지 않아도 되는 값은 "# 이름=" 으로 적으면 여기는 통과하고 모달에는 뜨지 않는다
    const listed = new Set(
      [...readFileSync(path.join(ROOT, s.example), "utf8").matchAll(new RegExp(`^\\s*(?:#\\s*)?${NAME}=`, "gm"))].map((m) => m[1]),
    );
    const missing = new Set();
    for (const dir of s.dirs) {
      for (const file of readdirSync(path.join(ROOT, dir), { recursive: true })) {
        if (!s.files.test(file)) continue;
        const text = readFileSync(path.join(ROOT, dir, file), "utf8");
        for (const read of s.reads) {
          for (const [, name] of text.matchAll(new RegExp(read, "g"))) {
            if (!listed.has(name) && !BUILT_IN.includes(name)) missing.add(name);
          }
        }
      }
    }
    assert.deepEqual([...missing], [], `${s.example}에 추가해 주세요: ${[...missing].join(", ")}`);
  });
}

for (const s of SOURCES) {
  test(`${s.example}의 모든 이름에 설명이 있다`, () => {
    const text = readFileSync(path.join(ROOT, s.example), "utf8");
    const bare = Object.keys(parseEnv(text)).filter((n) => !describeEnv(text)[n]);
    assert.deepEqual(bare, [], `${s.example}에서 이름 바로 윗줄에 "#? 설명"을 적어 주세요: ${bare.join(", ")}`);
  });
}
