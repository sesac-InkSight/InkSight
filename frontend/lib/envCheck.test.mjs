import assert from "node:assert/strict";
import { test } from "node:test";
import { checkEnv } from "./envCheck.js";

const names = (r) => r.required.map((x) => x.name);

test("켠 기능에 필요한 값만 '꼭 필요'로 고른다", () => {
  const r = checkEnv({ "ai-server/.env": "", ".env": "SPRING_PROFILES_ACTIVE=local\nDB_PASSWORD=\nINKSIGHT_AI_REPORT_PROVIDER=server\n" }, {});
  assert.deepEqual(names(r), ["DB_PASSWORD", "AI_PROVIDER", "AI_API_KEY_OPENAI"]);
});

test("가짜 AI면 키가 필요 없고, 셸 환경 변수와 예전 이름도 인정한다", () => {
  assert.deepEqual(names(checkEnv({ "ai-server/.env": "AI_PROVIDER=fake" }, {})), []);
  assert.deepEqual(names(checkEnv({ "ai-server/.env": "AI_PROVIDER=openai\nAI_API_KEY=k" }, {})), []);
  assert.deepEqual(names(checkEnv({ "ai-server/.env": "" }, { AI_PROVIDER: "openai", AI_API_KEY_OPENAI: "k" })), []);
});

test("예시에만 있는 이름을 알려 주고, 값은 결과에 담지 않는다", () => {
  const r = checkEnv({ ".env.example": "# X=1\nA=\nB=\nC=", ".env": "A=\n", "ai-server/.env": "AI_PROVIDER=fake\nAI_SERVER_TOKEN=secret" }, { C: "1" });
  assert.deepEqual(r.added, [{ file: ".env", vars: [{ name: "B", desc: "" }] }]);
  assert.deepEqual(names(r), ["AI_SERVER_TOKEN"]);
  assert.ok(!JSON.stringify(r).includes("secret"));
});

test("이름 윗줄의 설명을 함께 알려 준다", () => {
  const r = checkEnv({ ".env.example": "# 긴 설명\n#? 비 값\r\nB=\n", "ai-server/.env.example": "#? AI 회사\nAI_PROVIDER=fake", "ai-server/.env": "" }, {});
  assert.equal(r.added[0].vars[0].desc, "비 값");
  assert.equal(r.required[0].desc, "AI 회사");
});
