# 변이 시험(일반 회귀 테스트 아님). 임시 복사본(app-copy)의 ReportSection.js 에만 변이를 넣고 vitest 실행 후 원복한다.
# 운영 frontend 코드는 건드리지 않는다. 실행: 패키지 폴더에서 `python tools/mutate.py`
import io, subprocess, sys, shutil, hashlib, os
base = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
# 최신 운영 코드로 app-copy 를 새로 만든 뒤, vitest globalSetup 의 재복사는 끈다(변이가 덮어써지지 않도록)
subprocess.run(["node", os.path.join(base, "scripts", "prepare-app-copy.mjs")], cwd=base, check=True)
ENV = dict(os.environ, REPORT_FE_SKIP_COPY="1")
F = os.path.join(base, "app-copy", "app", "exams", "[id]", "analysis", "ReportSection.js")
ORIG = io.open(F, encoding="utf-8", newline="").read()
M = {
 "M1 dirty에서 saveUncertain 제거": ("const dirty = text !== savedText || saveUncertain;", "const dirty = text !== savedText;"),
 "M2 확정 오류 시 조회 없이 확정 실패": ("const result = await reconcileConfirmation(text);\n\n        if (!active.current || result === \"inactive\") return;\n\n        if (result === \"complete\") {\n          toast(\"보고서가 확정된 것을 확인했습니다.\");\n          return;\n        }\n\n        if (result === \"report\") {\n          throw new Error(\n            \"보고서 내용은", "const result = \"report\";\n\n        if (result === \"report\") {\n          setConfirmFailed(true);\n          throw new Error(\n            \"보고서 내용은"),
 "M3 상태 확인 버튼이 확정 POST 재전송": ("if (confirmUncertain) {", "if (false) {"),
 "M4 불확실 상태 입력 허용": ("if (actionLock.current || busy || confirmUncertain) return;", "if (actionLock.current || busy) return;"),
 "M5 U+2800 제거": ("\\u2800", ""),
 "M6 _top/_parent 가드 제외": ("[\"_self\", \"_top\", \"_parent\"]", "[\"_self\"]"),
 "M7 조회 aiDraft 비교 제거": ("latest.report?.aiDraft !== report?.aiDraft", "false"),
 "M8 조회 id 비교 제거": ("latest.id !== doc.id ||\n      latest.report?.text", "latest.report?.text"),
 "M9 확정 전 저장 생략": ("if (dirty) {\n        const success", "if (false) {\n        const success"),
 "M10 초안 복원 불확실 가드 제거": ("if (blocked || actionLock.current || confirmUncertain) return;\n\n    if (!window.confirm(\"고친", "if (false) return;\n\n    if (!window.confirm(\"고친"),
 "M11 저장 응답 내용 비교 제거": ("updated.report?.text !== value\n      ) {\n        throw new Error(\"저장 응답", "false\n      ) {\n        throw new Error(\"저장 응답"),
 "M12 확정 불확실 시 이동 경고 해제": ("const needsProtection = dirty || confirmUncertain;", "const needsProtection = dirty;"),
 "M13 조회 실패를 REPORT로 간주": ("if (!active.current) return \"inactive\";\n      return \"unknown\";", "if (!active.current) return \"inactive\";\n      return \"report\";"),
 "M14 저장 실패 후 saveUncertain 미설정": ("setSaveFailed(true);\n        setSaveUncertain(true);", "setSaveFailed(true);"),
}
crlf = "\r\n" in ORIG
out = []
try:
  for name, (a, b) in M.items():
    if crlf: a, b = a.replace("\n", "\r\n"), b.replace("\n", "\r\n")
    n = ORIG.count(a)
    if n < 1: out.append(f"{name}: 패턴 없음({n})"); continue
    io.open(F, "w", encoding="utf-8", newline="").write(ORIG.replace(a, b))
    r = subprocess.run("npx vitest run tests/issue32 --reporter=dot", shell=True, cwd=base, env=ENV, capture_output=True, text=True, encoding="utf-8", errors="replace")
    import re
    txt = re.sub(r"\x1b\[[0-9;]*m", "", r.stdout + r.stderr)
    m = re.search(r"Tests\s+(.*)", txt)
    fails = sorted(set(re.findall(r"FAIL\s+tests/\S+ > (.+)", txt)))
    out.append(f"{name}: {m.group(1) if m else '?'}  {'검출' if fails else '미검출'}")
    out += ["    - " + f for f in fails[:8]]
finally:
  io.open(F, "w", encoding="utf-8", newline="").write(ORIG)
print("\n".join(out))
print("원복 sha256:", hashlib.sha256(open(F, "rb").read()).hexdigest())
