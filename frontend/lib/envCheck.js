// 빠진 환경 변수의 "이름"만 고른다. 값(비밀)은 밖으로 내보내지 않는다. 개발 서버에서만 쓴다(components/EnvWarning.js).

export function parseEnv(text) {
  const vars = {};
  for (const line of (text || "").split(/\r?\n/)) {
    const m = line.match(/^\s*(?:export\s+)?([A-Za-z_]\w*)\s*=\s*(.*?)\s*$/);
    if (m) vars[m[1]] = m[2].replace(/^(["'])(.*)\1$/, "$2");
  }
  return vars;
}

// 예시 파일에서 이름 바로 윗줄의 "#? 설명"
export function describeEnv(text) {
  return Object.fromEntries([...(text || "").matchAll(/^#\? *(.+?)\r?\n([A-Za-z_]\w*)=/gm)].map((m) => [m[2], m[1]]));
}

export const PLACES = [
  { key: "root", example: ".env.example", file: ".env" },
  { key: "ai", example: "ai-server/.env.example", file: "ai-server/.env" },
  { key: "front", example: "frontend/.env.example", file: "frontend/.env.local" },
];

// texts: { 파일 경로: 내용 }, env: 셸 환경 변수
export function checkEnv(texts, env) {
  const files = Object.fromEntries(PLACES.map((p) => [p.key, parseEnv(texts[p.file])]));
  // 지금 설정으로 켠 기능이 실제로 쓰는 값. 셸 환경 변수가 파일보다 먼저다
  const get = (place, name) => env[name] || files[place][name] || "";
  const desc = Object.fromEntries(PLACES.map((p) => [p.key, describeEnv(texts[p.example])]));
  const required = [];
  const need = (place, name, why) => {
    if (!get(place, name) && !required.some((r) => r.name === name)) {
      required.push({ name, file: PLACES.find((p) => p.key === place).file, why, desc: desc[place][name] || "" });
    }
  };

  const profile = get("root", "SPRING_PROFILES_ACTIVE");
  if (profile === "local" || profile === "mysql") need("root", "DB_PASSWORD", "MySQL 접속");
  if (profile === "mysql") {
    need("root", "DB_USERNAME", "MySQL 접속");
    need("root", "INKSIGHT_CRYPTO_KEY", "검사 기록 암호화");
  }

  // ai-server/.env가 없으면 dev.sh가 가짜 AI로 켜 준다
  if (texts["ai-server/.env"] !== undefined) need("ai", "AI_PROVIDER", "없으면 AI 서버가 켜지지 않음");
  const main = get("ai", "AI_PROVIDER").toLowerCase();
  const needKey = (provider, why) => {
    if (!provider || provider === "fake") return;
    if (provider === main && get("ai", "AI_API_KEY")) return; // 예전 이름
    need("ai", `AI_API_KEY_${provider.toUpperCase()}`, why);
  };
  needKey(get("ai", "AI_OCR_PROVIDER").toLowerCase() || main, "사진 읽기·불러오기");
  if (get("root", "INKSIGHT_AI_PROVIDER") === "server") needKey(main, "AI 부호 제안");
  if (get("root", "INKSIGHT_AI_REPORT_PROVIDER") === "server") {
    needKey(get("ai", "AI_REPORT_PROVIDER").toLowerCase() || "openai", "AI 보고서 초안");
  }
  // AI 서버만 비밀 값을 알면 백엔드의 요청이 모두 거절된다
  if (get("ai", "AI_SERVER_TOKEN")) need("root", "AI_SERVER_TOKEN", "AI 서버와 같은 값이 필요함");

  // 예시 파일에는 있는데 내 파일에 이름이 없는 것(값이 비어 있어도 이름이 있으면 통과)
  const added = PLACES.map((p) => ({
    file: p.file,
    vars: Object.keys(parseEnv(texts[p.example]))
      .filter((n) => !(n in files[p.key]) && !env[n] && !required.some((r) => r.name === n))
      .map((name) => ({ name, desc: desc[p.key][name] || "" })),
  })).filter((g) => g.vars.length);

  return { required, added };
}
