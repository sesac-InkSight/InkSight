// 최신 frontend 운영 코드를 app-copy/ 로 새로 복사한다(운영 코드는 읽기만 함).
// - 매번 app-copy/ 를 지우고 다시 만든다 → 오래된 복사본이 남지 않는다.
// - 복사 범위: 테스트가 렌더링하는 app/, components/, lib/ 와 jsconfig.json
// - frontend 위치: 환경 변수 FRONTEND_DIR, 없으면 이 패키지 기준 ../../frontend (저장소 루트/tests/report-frontend)
// 직접 실행: node scripts/prepare-app-copy.mjs   /  vitest 실행 시 globalSetup 에서 자동 호출
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { fileURLToPath } from "node:url";

export const PKG_DIR = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
export const APP_COPY = path.join(PKG_DIR, "app-copy");
const COPY_DIRS = ["app", "components", "lib"];
const COPY_FILES = ["jsconfig.json"];

export function resolveFrontendDir() {
  const dir = process.env.FRONTEND_DIR
    ? path.resolve(process.env.FRONTEND_DIR)
    : path.resolve(PKG_DIR, "..", "..", "frontend");
  const probe = path.join(dir, "app", "exams", "[id]", "analysis", "page.js");
  if (!fs.existsSync(probe)) {
    throw new Error(
      `[app-copy] frontend 폴더를 찾지 못했습니다: ${dir}\n` +
        "  저장소 루트/tests/report-frontend 위치에서 실행하거나 FRONTEND_DIR 환경 변수로 frontend 경로를 지정하세요.",
    );
  }
  return dir;
}

function listFiles(root, rel = "") {
  const out = [];
  for (const ent of fs.readdirSync(path.join(root, rel), { withFileTypes: true })) {
    const r = path.join(rel, ent.name);
    if (ent.isDirectory()) out.push(...listFiles(root, r));
    else if (ent.isFile()) out.push(r);
  }
  return out;
}

function checkReactVersion(frontendDir) {
  try {
    const fe = JSON.parse(fs.readFileSync(path.join(frontendDir, "package.json"), "utf-8"));
    const me = JSON.parse(fs.readFileSync(path.join(PKG_DIR, "package.json"), "utf-8"));
    const want = fe.dependencies?.react;
    const have = me.devDependencies?.react;
    if (want && have && want.replace(/^[\^~]/, "") !== have.replace(/^[\^~]/, "")) {
      console.warn(`[app-copy] 경고: frontend react(${want})와 테스트 패키지 react(${have}) 버전이 다릅니다.`);
    }
  } catch {
    /* 버전 비교는 참고용 */
  }
}

export function prepareAppCopy({ quiet = false } = {}) {
  const frontendDir = resolveFrontendDir();
  fs.rmSync(APP_COPY, { recursive: true, force: true });
  fs.mkdirSync(APP_COPY, { recursive: true });

  const hash = crypto.createHash("sha256");
  const files = [];
  for (const d of COPY_DIRS) {
    const src = path.join(frontendDir, d);
    if (!fs.existsSync(src)) throw new Error(`[app-copy] 복사할 폴더가 없습니다: ${src}`);
    for (const r of listFiles(src).sort()) files.push(path.join(d, r));
  }
  for (const f of COPY_FILES) if (fs.existsSync(path.join(frontendDir, f))) files.push(f);

  for (const rel of files) {
    const from = path.join(frontendDir, rel);
    const to = path.join(APP_COPY, rel);
    fs.mkdirSync(path.dirname(to), { recursive: true });
    fs.copyFileSync(from, to);
    hash.update(rel.split(path.sep).join("/")).update("\0").update(fs.readFileSync(from)).update("\0");
  }

  const manifest = {
    copiedAt: new Date().toISOString(),
    frontendDir: path.relative(PKG_DIR, frontendDir).split(path.sep).join("/") || ".",
    fileCount: files.length,
    treeSha256: hash.digest("hex"),
  };
  fs.writeFileSync(path.join(APP_COPY, ".app-copy.json"), JSON.stringify(manifest, null, 2));
  checkReactVersion(frontendDir);
  if (!quiet) {
    console.log(
      `[app-copy] ${manifest.frontendDir} → app-copy/ 파일 ${manifest.fileCount}개 새로 복사 (tree sha256 ${manifest.treeSha256.slice(0, 12)}…)`,
    );
  }
  return manifest;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    prepareAppCopy();
  } catch (e) {
    console.error(e.message);
    process.exit(1);
  }
}
