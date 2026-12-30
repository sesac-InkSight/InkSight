import { readFileSync } from "node:fs";
import path from "node:path";
import EnvWarningModal from "@/components/EnvWarningModal";
import { checkEnv, PLACES } from "@/lib/envCheck";

// 개발 서버(npm run dev)에서만 화면을 그릴 때마다 env 파일을 읽어 빠진 이름을 알려 준다. 빌드한 서비스에서는 아무것도 하지 않는다.
export default function EnvWarning() {
  if (process.env.NODE_ENV !== "development") return null;
  const root = path.join(process.cwd(), "..");
  const texts = {};
  for (const name of PLACES.flatMap((p) => [p.example, p.file])) {
    try {
      texts[name] = readFileSync(path.join(root, name), "utf8");
    } catch {
      // 파일이 없으면 빈 것으로 본다
    }
  }
  const result = checkEnv(texts, process.env);
  return result.required.length || result.added.length ? <EnvWarningModal {...result} /> : null;
}
