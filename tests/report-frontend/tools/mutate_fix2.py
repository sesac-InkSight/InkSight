# isRejectedRequest 정책 변경(7개 상태) 변이 시험. 격리 테스트 패키지 app-copy/ReportSection.js 에만 변이를 넣고 원복(운영 코드 미변경).
# 실행: python mutate_fix2.py <tests/report-frontend 경로> [vitest 대상...]
import io, os, re, subprocess, sys, hashlib
base = sys.argv[1]
targets = sys.argv[2:] or ["tests/report_status_policy"]
subprocess.run(["node", os.path.join(base, "scripts", "prepare-app-copy.mjs")], cwd=base, check=True)
ENV = dict(os.environ, REPORT_FE_SKIP_COPY="1")
F = os.path.join(base, "app-copy", "app", "exams", "[id]", "analysis", "ReportSection.js")
ORIG = io.open(F, encoding="utf-8", newline="").read()
L = "[400, 401, 403, 404, 405, 409, 415].includes(error.status)"
M = {
 "M1 이전 정책(4xx 전체 거절)": (L, "error.status >= 400 && error.status < 500"),
 "M2 405 누락": (L, "[400, 401, 403, 404, 409, 415].includes(error.status)"),
 "M3 415 누락": (L, "[400, 401, 403, 404, 405, 409].includes(error.status)"),
 "M4 401 누락": (L, "[400, 403, 404, 405, 409, 415].includes(error.status)"),
 "M5 409 누락": (L, "[400, 401, 403, 404, 405, 415].includes(error.status)"),
 "M6 406 추가": (L, "[400, 401, 403, 404, 405, 406, 409, 415].includes(error.status)"),
 "M7 408 추가": (L, "[400, 401, 403, 404, 405, 408, 409, 415].includes(error.status)"),
 "M8 429 추가": (L, "[400, 401, 403, 404, 405, 409, 415, 429].includes(error.status)"),
 "M9 413·422 추가": (L, "[400, 401, 403, 404, 405, 409, 413, 415, 422].includes(error.status)"),
 "M10 거절 분류 없음(전부 불확실)": (L, "false"),
 "M11 거절 시 이전 불확실성 해제": ("if (!isRejectedRequest(error)) {\n          setSaveUncertain(true);\n        }", "setSaveUncertain(!isRejectedRequest(error));"),
 "M12 사유 표시 제거": ("return `${message} 사유: ${error.message}`;", "return message;"),
 "M13 확정 전 저장 실패해도 확정 진행": ("if (!result.success) {\n          throw new Error(\n            withErrorReason(\n              \"보고서를 저장하지 못해 확정하지", "if (false) {\n          throw new Error(\n            withErrorReason(\n              \"보고서를 저장하지 못해 확정하지"),
}
crlf = "\r\n" in ORIG
out = []
try:
  for name, (a, b) in M.items():
    if crlf: a, b = a.replace("\n", "\r\n"), b.replace("\n", "\r\n")
    n = ORIG.count(a)
    if n != 1: out.append(f"{name}: 패턴 {n}개 → 건너뜀"); continue
    io.open(F, "w", encoding="utf-8", newline="").write(ORIG.replace(a, b))
    r = subprocess.run("npx vitest run " + " ".join(targets) + " --reporter=dot", shell=True, cwd=base, env=ENV, capture_output=True, text=True, encoding="utf-8", errors="replace")
    txt = re.sub(r"\x1b\[[0-9;]*m", "", r.stdout + r.stderr)
    m = re.search(r"Tests\s+(.*)", txt)
    fails = sorted(set(re.findall(r"FAIL\s+tests/\S+ > (.+)", txt)))
    out.append(f"{name}: {m.group(1).strip() if m else '?'}  → {'검출' if fails else '미검출'}")
    out += ["    - " + f for f in fails[:4]]
finally:
  io.open(F, "w", encoding="utf-8", newline="").write(ORIG)
print("\n".join(out))
print("원복 확인 sha256:", hashlib.sha256(io.open(F, "rb").read()).hexdigest())
