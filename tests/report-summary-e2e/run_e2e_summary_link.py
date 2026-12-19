"""ReportService 최종 요약표 연동 격리 E2E (실서버, 합성 데이터만).

구성(전부 127.0.0.1):
  감시 프록시(19999, 외부 호출 기록·차단) / OpenAI 흉내(19901) / Python AI 서버(19900, AI_REPORT_PROVIDER=openai → 흉내)
  / 캡처 프록시(19902, Spring→AI 요청 본문 저장) / Spring jar(19080, H2 임시 파일 DB·임시 저장소·랜덤 암호화 키)
운영 DB·실제 내담자 데이터·.env 는 쓰지 않는다. 유료 API 호출 없음(OpenAI 는 로컬 흉내, 외부로 나가는 요청은 감시 프록시가 403).
요약표 수정은 값 변경 수단으로만 PUT /api/exams/{id}/summary 를 쓴다(이 API·CSRF·인증 자체는 검증 범위 밖).

사용법·생성 파일은 같은 폴더 README.md 참고.
  python run_e2e_summary_link.py --repo <격리 저장소 경로> [--out <결과 폴더>] [--jar <Spring jar>] [--java <java 실행 파일>]
  (환경 변수 INKSIGHT_E2E_REPO / INKSIGHT_E2E_OUT / INKSIGHT_E2E_JAR / INKSIGHT_E2E_JAVA 로도 지정 가능)
종료 코드: 검증 31개가 모두 PASS 면 0, 하나라도 FAIL·누락이거나 사전 점검에 실패하면 1.
"""
import argparse
import base64
import io
import json
import os
import re
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

import requests

HERE = Path(__file__).resolve().parent
PY = sys.executable  # 이 스크립트를 실행한 Python 으로 하위 서버(AI 서버·흉내·프록시)도 띄운다
GUARD_PORT, STUB_PORT, AI_PORT, CAP_PORT, SPRING_PORT = 19999, 19901, 19900, 19902, 19080
PORTS = {"guard": GUARD_PORT, "stub": STUB_PORT, "ai": AI_PORT, "capture": CAP_PORT, "spring": SPRING_PORT}
GUARD = f"http://127.0.0.1:{GUARD_PORT}"
BASE = f"http://127.0.0.1:{SPRING_PORT}"
GUARD_SELFTEST_PATH = "/__inksight_e2e_guard_selftest__"  # guard_proxy.SELFTEST_PATH 와 같아야 한다
TOKEN = "e2e-link-internal-TOKEN"
API_KEY = "sk-e2e-link-fake-key-never-leaves"
SECTIONS = ["location", "fq", "determinants", "contents", "approach", "specialScores", "core", "ideation",
            "affect", "mediation", "processing", "interpersonal", "selfPerception", "specialIndices"]
# 검증 항목 31개(실행 순서). 하나라도 빠지거나 FAIL 이면 종료 코드 1.
EXPECTED_IDS = ["S1", "S2", "W1", "W2", "W3", "F1", "F2", "F3", "F4",
                "C1", "C2", "C3", "C4", "C5", "C6", "C7", "C8", "P1", "P2", "P3",
                "D1", "W4", "R1", "R2", "W5", "R3", "R4", "R5", "W6", "G2", "G1"]
# 하위 프로세스에 물려주지 않을 환경 변수(실제 API 키·운영 DB·프록시 설정이 새지 않게)
DROP_ENV_PREFIXES = ("AI_", "OPENAI_", "ANTHROPIC_", "INKSIGHT_", "SPRING_", "SERVER_", "DB_",
                     "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS",
                     "JDK_JAVA_OPTIONS")

# main() 에서 정한다
REPO = None
RUN = None
CAP = None
JAR = None
JAVA = None
results = []
procs = {}
guard_state = {"ready": False, "alive_at_end": False, "detail": "감시 프록시를 띄우기 전에 중단"}


def check(cid, name, ok, detail=""):
    results.append({"id": cid, "name": name, "pass": bool(ok), "detail": detail})
    print(("PASS " if ok else "FAIL ") + cid + " " + name + ("" if ok else "  " + str(detail)[:600]), flush=True)


def wait_http(url, secs=120):
    end = time.time() + secs
    while time.time() < end:
        try:
            requests.get(url, timeout=2, proxies={"http": None, "https": None})
            return True
        except requests.RequestException:
            time.sleep(0.5)
    return False


def port_free(port):
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        try:
            s.bind(("127.0.0.1", port))
            return True
        except OSError:
            return False


def port_open(port):
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.settimeout(1)
        return s.connect_ex(("127.0.0.1", port)) == 0


def spawn(name, args, cwd, env=None, log_name=None):
    log = open(RUN / (log_name or f"{name}.log"), "w", encoding="utf-8")
    procs[name] = subprocess.Popen(args, cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT)


def stop_all():
    for name in list(procs)[::-1]:
        p = procs.pop(name)
        p.terminate()
        try:
            p.wait(15)
        except subprocess.TimeoutExpired:
            p.kill()


def stub_mode(pick, fail=False):
    (RUN / "stub_mode.json").write_text(json.dumps({"pick": pick, "fail": fail}, ensure_ascii=False), encoding="utf-8")


def stub_count():
    return int((RUN / "stub_count.txt").read_text() or 0)


def guard_lines():
    """감시 프록시 기록 중 자체 점검 한 줄을 뺀 나머지(= 외부로 나가려던 요청)."""
    log = RUN / "guard.log"
    if not log.exists():
        return None
    return [ln for ln in log.read_text(encoding="utf-8").splitlines()
            if ln.strip() and GUARD_SELFTEST_PATH not in ln]


def start_guard():
    """감시 프록시를 띄우고, 실제로 요청을 기록하고 403을 돌려주는지 확인한다. 실패하면 예외."""
    spawn("guard", [PY, str(HERE / "guard_proxy.py"), str(GUARD_PORT), str(RUN / "guard.log")], HERE, base_env(),
          log_name="guard_stdout.log")  # guard.log 는 프록시가 직접 만드는 요청 기록 전용
    end = time.time() + 20
    while time.time() < end and not (port_open(GUARD_PORT) and (RUN / "guard.log").exists()):
        if procs["guard"].poll() is not None:
            break
        time.sleep(0.2)
    if procs["guard"].poll() is not None:
        guard_state["detail"] = f"감시 프록시 프로세스가 종료됨(코드 {procs['guard'].returncode}), guard_stdout.log 참고"
        raise AssertionError(guard_state["detail"])
    if not (RUN / "guard.log").exists():
        guard_state["detail"] = "감시 프록시 기록 파일이 만들어지지 않음(기동 실패)"
        raise AssertionError(guard_state["detail"])
    try:
        r = requests.get(GUARD + GUARD_SELFTEST_PATH, timeout=5, proxies={"http": None, "https": None})
        code = r.status_code
    except requests.RequestException as e:
        code = repr(e)
    time.sleep(0.2)
    logged = GUARD_SELFTEST_PATH in (RUN / "guard.log").read_text(encoding="utf-8")
    if code != 403 or not logged:
        guard_state["detail"] = f"감시 프록시 자체 점검 실패(응답 {code}, 기록 {logged})"
        raise AssertionError(guard_state["detail"])
    guard_state.update(ready=True, detail="자체 점검 통과")


def base_env():
    return {k: v for k, v in os.environ.items() if not k.upper().startswith(DROP_ENV_PREFIXES)}


def start():
    start_guard()
    env0 = base_env()
    spawn("stub", [PY, str(HERE / "openai_stub.py"), str(STUB_PORT), str(RUN)], HERE, env0)
    ai_env = dict(env0)
    ai_env.update({
        "AI_PROVIDER": "fake", "AI_REPORT_PROVIDER": "openai", "AI_API_KEY_OPENAI": API_KEY,
        "OPENAI_BASE_URL": f"http://127.0.0.1:{STUB_PORT}/v1", "AI_SERVER_TOKEN": TOKEN,
        "AI_RETRY_BACKOFF_SECONDS": "0", "AI_LLM_TIMEOUT_SECONDS": "30", "NO_PROXY": "127.0.0.1,localhost",
        "HTTP_PROXY": GUARD, "HTTPS_PROXY": GUARD, "ALL_PROXY": GUARD, "ANTHROPIC_BASE_URL": GUARD,
        "PYTHONIOENCODING": "utf-8",
    })
    spawn("ai", [PY, "-m", "uvicorn", "app.main:app", "--host", "127.0.0.1", "--port", str(AI_PORT)],
          REPO / "ai-server", ai_env)
    spawn("capture", [PY, str(HERE / "capture_proxy.py"), str(CAP_PORT), str(AI_PORT), str(CAP)], HERE, env0)
    sp_env = dict(env0)
    sp_env.update({
        "SERVER_PORT": str(SPRING_PORT), "SPRING_PROFILES_ACTIVE": "h2",
        "SPRING_DATASOURCE_URL": f"jdbc:h2:file:{(RUN / 'db' / 'inksight').as_posix()};MODE=MySQL;AUTO_SERVER=TRUE",
        "INKSIGHT_STORAGEPATH": str(RUN / "store"),
        "INKSIGHT_CRYPTO_KEY": base64.b64encode(secrets.token_bytes(32)).decode(),
        "INKSIGHT_AI_PROVIDER": "dummy", "INKSIGHT_AI_OCRPROVIDER": "dummy",
        "INKSIGHT_AI_REPORTPROVIDER": "server", "INKSIGHT_AI_TIMEOUTSECONDS": "30",
        "AI_SERVER_URL": f"http://127.0.0.1:{CAP_PORT}", "AI_SERVER_TOKEN": TOKEN,
    })
    spawn("spring", [JAVA, "-Dfile.encoding=UTF-8", "-Dhttp.proxyHost=127.0.0.1", f"-Dhttp.proxyPort={GUARD_PORT}",
                     "-Dhttps.proxyHost=127.0.0.1", f"-Dhttps.proxyPort={GUARD_PORT}",
                     "-Dhttp.nonProxyHosts=127.0.0.1|localhost", "-jar", str(JAR)], REPO / "backend", sp_env)
    assert wait_http(f"http://127.0.0.1:{AI_PORT}/health", 90), "AI 서버 기동 실패"
    assert wait_http(BASE + "/api/notices", 180), "Spring 기동 실패"


class Client:
    def __init__(self):
        self.s = requests.Session()
        self.s.trust_env = False
        self.csrf = None

    def req(self, m, p, csrf=False, **kw):
        h = kw.pop("headers", {})
        if csrf:
            if not self.csrf:
                self.csrf = self.s.get(BASE + "/api/auth/csrf", timeout=10).json()
            h[self.csrf["headerName"]] = self.csrf["token"]
        return self.s.request(m, BASE + p, headers=h, timeout=90, **kw)

    def ok(self, m, p, **kw):
        r = self.req(m, p, **kw)
        if not r.ok:
            raise RuntimeError(f"{m} {p} → {r.status_code} {r.text[:300]}")
        return r.json() if "json" in r.headers.get("Content-Type", "") else r

    def login(self):
        body = {"email": "link-synth@example.test", "password": "Synth-pass-1234!", "work": "합성 테스트 병원"}
        r = self.req("POST", "/api/account/signup", csrf=True, json=body)
        self.csrf = None
        if r.status_code == 409:
            r = self.req("POST", "/api/account/login", csrf=True, json=body)
            self.csrf = None
        assert r.status_code == 200, r.text


def seed_summary(c, code):
    cards = ["I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"]
    eid = c.ok("POST", "/api/exams", json={"clientCode": code, "examDate": "2026-12-17"})["id"]
    rec = c.ok("GET", f"/api/record?examId={eid}")
    responses = [{"no": i + 1, "card": cards[i % 10], "response": "합성 반응", "inquiry": "전체", "wholeW": True,
                  "marks": []} for i in range(20)]
    c.ok("POST", "/api/record/submit", json={"examId": eid, "responses": responses,
                                              "baseVersion": rec.get("recordVersion")})
    c.req("POST", f"/api/exams/{eid}/analysis")
    for _ in range(400):
        st = c.ok("GET", f"/api/exams/{eid}/analysis/status")
        if st.get("status") == "DONE":
            break
        if st.get("status") == "FAILED":
            raise RuntimeError(st)
        time.sleep(0.25)
    doc = c.ok("GET", f"/api/analysis?examId={eid}")
    for r in doc["responses"]:
        path = f"/api/exams/{eid}/responses/{r['id']}/accept"
        coding = r.get("coding") or {}
        assert coding.get("code"), "합성 반응의 제안 부호가 없음"

        # 합성 데이터 준비 전용: PR #48 부호 확정 API 계약 반영.
        payload = {
            "areaConfirmed": bool(coding.get("locationUncertain"))
        }
        accepted = c.req("POST", path, json=payload)

        if accepted.status_code == 409:
            warning = accepted.json()
            if warning.get("code") == "CODING_WARNINGS":
                message = warning.get("message")
                assert isinstance(message, str) and message.strip(), warning
                payload["reviewedWarnings"] = message
                accepted = c.req("POST", path, json=payload)

        assert accepted.status_code == 200, (
            accepted.status_code, accepted.text[:300]
        )
        doc = accepted.json()
        confirmed = next(
            item for item in doc["responses"] if item["id"] == r["id"]
        )
        assert confirmed["coding"]["confirmed"] is True
    doc = c.ok("POST", f"/api/exams/{eid}/coding/confirm")
    assert doc["state"] == "SUMMARY", doc["state"]
    return eid, doc


def latest_capture():
    files = sorted(CAP.glob("captured_*.json"))
    return json.loads(files[-1].read_text(encoding="utf-8")) if files else None


def capture_count():
    return len(list(CAP.glob("captured_*.json")))


def latest_response():
    files = sorted(CAP.glob("response_*.json"))
    return json.loads(files[-1].read_text(encoding="utf-8")) if files else None


DOCX_N = [0]


def docx_text(buf):
    DOCX_N[0] += 1
    (RUN / f"word_{DOCX_N[0]}.docx").write_bytes(buf)
    with zipfile.ZipFile(io.BytesIO(buf)) as z:
        xml = z.read("word/document.xml").decode("utf-8")
    cells = re.findall(r"<w:tc>.*?</w:tc>", xml, flags=re.S)
    # <w:t> 또는 <w:t xml:space=...> 만(<w:tcPr>·<w:tcW>와 헷갈리지 않게)
    return " | ".join("".join(re.findall(r"<w:t(?:\s[^>]*)?>(.*?)</w:t>", cl, flags=re.S)) for cl in cells)


def pair(text, label, value):
    """Word 표의 '항목 | 값' 쌍이 있는지"""
    return f"| {label} | {value} |" in f"| {text} |"


def jtype(v):
    if v is None:
        return "null"
    if isinstance(v, bool):
        return "bool"
    if isinstance(v, int):
        return "int"
    if isinstance(v, float):
        return "float"
    if isinstance(v, str):
        return "str"
    if isinstance(v, list):
        return "list"
    return "dict"


def same_with_types(a, b, path="", diffs=None):
    """값·JSON 자료형이 모든 깊이에서 같은지. 다른 곳 목록을 돌려준다."""
    diffs = [] if diffs is None else diffs
    if jtype(a) != jtype(b):
        diffs.append((path, jtype(a), jtype(b)))
    elif isinstance(a, dict):
        if list(a.keys()) != list(b.keys()):
            diffs.append((path + " keys", list(a.keys()), list(b.keys())))
        for k in a:
            if k in b:
                same_with_types(a[k], b[k], f"{path}.{k}", diffs)
    elif isinstance(a, list):
        if len(a) != len(b):
            diffs.append((path + " len", len(a), len(b)))
        for i, (x, y) in enumerate(zip(a, b)):
            same_with_types(x, y, f"{path}[{i}]", diffs)
    elif a != b:
        diffs.append((path, a, b))
    return diffs


def sections(summary):
    return {k: summary[k] for k in SECTIONS}


EDITS = {"core": {"R": 77, "EB": {"left": "8", "right": "2.5"}}, "mediation": {"XA%": 0.13}}


def scenarios():
    c = Client()
    c.login()
    eid, doc = seed_summary(c, "SYN-LINK-A")
    calc = sections(doc["summary"])
    check("S1", "부호 확정 후 SUMMARY, 요약표 14개 영역", list(calc.keys()) == SECTIONS and all(isinstance(calc[k], dict) for k in SECTIONS))

    # 값 변경 수단(검증 대상 아님)
    r = c.req("PUT", f"/api/exams/{eid}/summary", csrf=True, json=EDITS)
    assert r.status_code == 200, (r.status_code, r.text[:300])
    expected = json.loads(json.dumps(calc))
    expected["core"]["R"] = 77
    expected["core"]["EB"] = {"left": "8", "right": "2.5"}
    expected["mediation"]["XA%"] = 0.13
    file_before = c.ok("GET", f"/api/analysis?examId={eid}")
    sync_diffs = same_with_types(expected, sections(file_before["summary"]))
    check("S2", "요약표 수정 후 검사 문서에 최신 14개 영역의 값·자료형이 반영된다",
          not sync_diffs, sync_diffs[:10])

    # 9. SUMMARY Word = DB 최신
    w = c.req("GET", f"/api/exams/{eid}/report.docx")
    t = docx_text(w.content)
    check("W1", "[9] SUMMARY 단계 Word에 DB 최신 점수(R 77, EB 8:2.5, XA% 0.13)",
          w.status_code == 200 and pair(t, "R", "77") and pair(t, "EB", "8:2.5") and pair(t, "XA%", "0.13"),
          {"status": w.status_code, "R": re.findall(r"\| R \| ([^|]*) \|", t)[:2]})
    check("W2", "[9] SUMMARY Word에 계산 당시 R 값은 없음", not pair(t, "R", str(calc["core"]["R"])), calc["core"]["R"])
    after_word = c.ok("GET", f"/api/analysis?examId={eid}")
    word_diffs = same_with_types(file_before["summary"], after_word["summary"])
    check("W3", "[9] Word 내려받기 전후 검사 문서 요약표 전체가 동일하다",
          not word_diffs, word_diffs[:10])

    # 6. AI 실패
    stub_mode(["core.R"], fail=True)
    before_fail = c.ok("GET", f"/api/analysis?examId={eid}")
    n0 = stub_count()
    r = c.req("POST", f"/api/exams/{eid}/summary/confirm")
    after_fail = c.ok("GET", f"/api/analysis?examId={eid}")
    check("F1", "[6] AI 실패 → 5xx, 상태 SUMMARY, 보고서 없음, 요약표 미확정", r.status_code >= 500 and after_fail["state"] == "SUMMARY"
          and after_fail.get("report") is None and after_fail["summary"]["confirmed"] is False,
          {"status": r.status_code, "state": after_fail["state"]})
    fail_diffs = same_with_types(before_fail["summary"], after_fail["summary"])
    check("F2", "[6] AI 실패 전후 검사 문서 요약표 전체와 note·confirmed가 동일하다",
          not fail_diffs, fail_diffs[:10])
    check("F3", "[6] 실패 때도 Spring→AI 요청은 DB 최신 값을 보냈다(요청 본문 확인)",
          not same_with_types(expected, (latest_capture() or {}).get("body", {}).get("summary", {})))
    check("F4", "OpenAI 흉내까지 요청이 갔다(실패 응답)", stub_count() > n0, stub_count() - n0)

    # 2·3·4·5. 성공
    pick = ["core.R", "core.EB.left", "mediation.XA%", "location.Zf"]
    stub_mode(pick)
    n0, c0 = stub_count(), capture_count()
    r = c.req("POST", f"/api/exams/{eid}/summary/confirm")
    check("C1", "점수 확정 → 200, REPORT", r.status_code == 200 and r.json().get("state") == "REPORT", {"status": r.status_code, "body": r.text[:300]})
    sent = (latest_capture() or {}).get("body", {}).get("summary", {})
    check("C2", "Spring→AI 요청 1건", capture_count() - c0 == 1, capture_count() - c0)
    check("C3", "[2] 수정 점수 R=77, EB=8:2.5, XA%=0.13 이 AI 서버에 전달",
          sent.get("core", {}).get("R") == 77 and sent["core"].get("EB") == {"left": "8", "right": "2.5"}
          and sent.get("mediation", {}).get("XA%") == 0.13, {"core.R": sent.get("core", {}).get("R")})
    diffs = same_with_types(expected, sent)
    check("C4", "[3·4] 수정하지 않은 지표 포함 14개 영역 전체가 값·JSON 자료형까지 계산값(+수정 3곳)과 일치", not diffs, diffs[:10])
    check("C5", "[4] 최상위 키 = 14개 영역(순서 포함), 요약표 밖 칸 없음", list(sent.keys()) == SECTIONS, list(sent.keys()))
    resp = latest_response()
    check("C6", "Python AI 서버 200(근거 검증 통과)", resp and resp["status"] == 200, resp and resp["body"][:300])
    prompt = (RUN / "stub_last_prompt.txt").read_text(encoding="utf-8")
    _, _, rest = prompt.partition("[구조적 요약표]\n")
    try:
        prompt_summary, _ = json.JSONDecoder().raw_decode(rest.lstrip())
    except ValueError:
        prompt_summary = None
    check("C7", "Python이 LLM(흉내)에 넘긴 요약표 = Spring이 보낸 DB 최신 요약표", prompt_summary == sent)
    check("C8", "OpenAI 흉내 호출 1회", stub_count() - n0 == 1, stub_count() - n0)
    rep_doc = c.ok("GET", f"/api/analysis?examId={eid}")
    check("P1", "[5] 성공 후 검사 파일 요약표 = AI에 보낸 최종 요약표(값·자료형)", not same_with_types(sent, sections(rep_doc["summary"])))
    check("P2", "[8] 검사 파일 summary.confirmed=true, note 유지", rep_doc["summary"]["confirmed"] is True
          and rep_doc["summary"].get("note") == file_before["summary"].get("note"),
          {"note": rep_doc["summary"].get("note"), "before": file_before["summary"].get("note")})
    check("P3", "보고서 basis에 AI 생성 당시 R=77", (rep_doc["report"].get("basis") or {}).get("합성 근거 / core.R") == "77",
          rep_doc["report"].get("basis"))

    # 10. REPORT Word = AI 생성 당시. (DB 변경은 SUMMARY에서만 허용되므로, 다른 검사 B로 '생성 뒤 DB가 바뀐' 상황은 Spring 통합 시험에서 검증)
    r_put = c.req("PUT", f"/api/exams/{eid}/summary", csrf=True, json={"core": {"R": 55}})
    check("D1", "REPORT 단계에서는 요약표 DB 수정이 막힌다(409) → DB는 생성 당시 값 유지", r_put.status_code == 409, r_put.status_code)
    t = docx_text(c.req("GET", f"/api/exams/{eid}/report.docx").content)
    check("W4", "[10] REPORT 단계 Word = AI 생성 당시 점수(R 77, EB 8:2.5, XA% 0.13)",
          pair(t, "R", "77") and pair(t, "EB", "8:2.5") and pair(t, "XA%", "0.13"))

    # 11. 저장·확정·재개
    r = c.req("PUT", f"/api/exams/{eid}/report", json={"text": "합성 수정 보고서"})
    check("R1", "[11] 보고서 저장 200, 본문 반영", r.status_code == 200 and r.json()["report"]["text"] == "합성 수정 보고서", r.status_code)
    r = c.req("POST", f"/api/exams/{eid}/report/confirm")
    check("R2", "[11] 보고서 확정 200 → COMPLETE", r.status_code == 200 and r.json()["state"] == "COMPLETE", r.status_code)
    w = c.req("GET", f"/api/exams/{eid}/report.docx")
    t = docx_text(w.content)
    check("W5", "[10] COMPLETE Word = AI 생성 당시 점수 + 수정 본문",
          w.status_code == 200 and pair(t, "R", "77") and pair(t, "EB", "8:2.5") and "합성 수정 보고서" in
          zipfile.ZipFile(io.BytesIO(w.content)).read("word/document.xml").decode("utf-8"))
    r = c.req("POST", f"/api/exams/{eid}/report/reopen")
    check("R3", "[11] 확정 취소 200 → REPORT, 본문 유지", r.status_code == 200 and r.json()["state"] == "REPORT"
          and r.json()["report"]["text"] == "합성 수정 보고서", r.status_code)
    r = c.req("PUT", f"/api/exams/{eid}/report", json={"text": "다시 고친 보고서"})
    after = c.ok("GET", f"/api/analysis?examId={eid}")
    check("R4", "[11] 재개 후 저장 200, 요약표(생성 당시)·confirmed 유지", r.status_code == 200
          and after["report"]["text"] == "다시 고친 보고서" and not same_with_types(sent, sections(after["summary"]))
          and after["summary"]["confirmed"] is True)
    check("R5", "[11] 저장·확정·재개·내려받기 동안 AI 호출 없음", capture_count() - c0 == 1, capture_count() - c0)

    # 요약표로 돌아가기 → DB 수정 → Word·재생성은 DB 최신
    c.ok("POST", f"/api/exams/{eid}/summary/reopen")
    r = c.req("PUT", f"/api/exams/{eid}/summary", csrf=True, json={"core": {"R": 55}})
    assert r.status_code == 200, r.status_code
    t = docx_text(c.req("GET", f"/api/exams/{eid}/report.docx").content)
    check("W6", "[9] 요약표로 돌아간 뒤 Word = DB 최신(R 55)", pair(t, "R", "55") and not pair(t, "R", "77"))
    stub_mode(["core.R"])
    r = c.req("POST", f"/api/exams/{eid}/summary/confirm")
    sent2 = (latest_capture() or {}).get("body", {}).get("summary", {})
    check("G2", "[2] 재생성 시 DB 최신 R=55 전달, 나머지 수정값(EB·XA%) 유지", r.status_code == 200
          and sent2["core"]["R"] == 55 and sent2["core"]["EB"] == {"left": "8", "right": "2.5"} and sent2["mediation"]["XA%"] == 0.13)
    return eid


def parse_args(argv):
    ap = argparse.ArgumentParser(description="ReportService 최종 요약표 연동 격리 E2E(검증 31개)")
    ap.add_argument("--repo", default=os.environ.get("INKSIGHT_E2E_REPO"),
                    help="격리 저장소(InkSight 복제본) 경로. 환경 변수 INKSIGHT_E2E_REPO 로도 지정")
    ap.add_argument("--out", default=os.environ.get("INKSIGHT_E2E_OUT"),
                    help="실행 결과를 둘 폴더(기본: 시스템 임시 폴더/inksight-e2e). 환경 변수 INKSIGHT_E2E_OUT")
    ap.add_argument("--jar", default=os.environ.get("INKSIGHT_E2E_JAR"),
                    help="Spring jar(기본: <repo>/backend/build/libs/inksight-0.0.1-SNAPSHOT.jar). 환경 변수 INKSIGHT_E2E_JAR")
    ap.add_argument("--java", default=os.environ.get("INKSIGHT_E2E_JAVA"),
                    help="java 실행 파일(기본: JAVA_HOME/bin/java, 없으면 PATH 의 java). 환경 변수 INKSIGHT_E2E_JAVA")
    return ap.parse_args(argv)


def preflight(args):
    """실행 전 점검. 문제 목록을 돌려준다(비어 있으면 통과)."""
    errs = []
    if not args.repo:
        return ["격리 저장소 경로가 없음: --repo 또는 INKSIGHT_E2E_REPO 로 지정"]
    repo = Path(args.repo).resolve()
    if not (repo / "ai-server" / "app" / "main.py").is_file() or not (repo / "backend").is_dir():
        errs.append(f"InkSight 저장소가 아님(ai-server/app/main.py·backend 없음): {repo}")
    if not (repo / "private-data").is_dir():
        errs.append(f"참조표 폴더 없음: {repo / 'private-data'} (Spring 이 backend 기준 ../private-data 를 읽는다)")
    for rel in (".env", "ai-server/.env", "backend/.env"):
        if (repo / rel).exists():
            errs.append(f".env 가 있는 저장소에서는 실행하지 않음(실제 키가 섞일 수 있음): {repo / rel}")
    if (repo / "backend" / "data").exists():
        errs.append(f"backend/data 가 있는 저장소에서는 실행하지 않음(실제 검사 파일·로컬 DB일 수 있음): {repo / 'backend' / 'data'}"
                    " → .env·data 가 없는 깨끗한 복제본을 쓸 것")
    jar = Path(args.jar).resolve() if args.jar else repo / "backend" / "build" / "libs" / "inksight-0.0.1-SNAPSHOT.jar"
    if not jar.is_file():
        errs.append(f"Spring jar 없음: {jar} (backend 에서 gradlew bootJar -x test 로 만들거나 --jar 로 지정)")
    java = args.java
    if not java and os.environ.get("JAVA_HOME"):
        cand = Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java")
        java = str(cand) if cand.is_file() else None
    java = java or shutil.which("java")
    if not java:
        errs.append("java 실행 파일을 찾지 못함: --java 또는 JAVA_HOME 지정")
    busy = [f"{n}={p}" for n, p in PORTS.items() if not port_free(p)]
    if busy:
        errs.append("이미 쓰이는 포트가 있음(이전 실행이 남았는지 확인): " + ", ".join(busy))
    return errs, repo, jar, java


def main(argv=None):
    global REPO, RUN, CAP, JAR, JAVA
    args = parse_args(sys.argv[1:] if argv is None else argv)
    pf = preflight(args)
    if isinstance(pf, list) or pf[0]:
        for e in (pf if isinstance(pf, list) else pf[0]):
            print("사전 점검 실패: " + e, file=sys.stderr, flush=True)
        return 1
    _, REPO, JAR, JAVA = pf
    out = Path(args.out).resolve() if args.out else Path(tempfile.gettempdir()) / "inksight-e2e"
    RUN = out / ("e2e_" + time.strftime("%Y%m%d_%H%M%S"))
    RUN.mkdir(parents=True, exist_ok=False)
    CAP = RUN / "captured"
    print(f"격리 저장소: {REPO}\nSpring jar: {JAR}\nPython: {PY}\njava: {JAVA}\n결과 폴더: {RUN}\n", flush=True)

    try:
        start()
        scenarios()
    except Exception as e:
        check("X", "시나리오 중단 없이 끝까지 실행", False, repr(e))
    finally:
        g = procs.get("guard")
        guard_state["alive_at_end"] = g is not None and g.poll() is None
        stop_all()
    lines = guard_lines()
    g1_ok = guard_state["ready"] and guard_state["alive_at_end"] and lines == []
    check("G1", "외부(실제 OpenAI 등) 호출 0건(감시 프록시 기동·자체 점검 통과, 끝까지 살아 있었고 기록 없음)", g1_ok,
          {"guard_ready": guard_state["ready"], "guard_alive_at_end": guard_state["alive_at_end"],
           "guard_detail": guard_state["detail"], "external_lines": None if lines is None else lines[:5]})
    stub_calls = stub_count() if (RUN / "stub_count.txt").exists() else 0

    seen = [r["id"] for r in results]
    missing = [i for i in EXPECTED_IDS if i not in seen]
    dup = sorted({i for i in seen if seen.count(i) > 1})
    failed = [r["id"] for r in results if not r["pass"]]
    passed = sum(r["pass"] for r in results if r["id"] in EXPECTED_IDS)
    all_ok = not failed and not missing and not dup
    (RUN / "e2e_result.json").write_text(json.dumps({
        "results": results, "stub_calls": stub_calls, "expected": len(EXPECTED_IDS), "passed": passed,
        "failed": failed, "missing": missing, "duplicated": dup, "exit_code": 0 if all_ok else 1,
        "repo": str(REPO), "python": PY,
    }, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\n합계: {passed}/{len(EXPECTED_IDS)} PASS, FAIL {failed or '없음'}, 누락 {missing or '없음'}"
          f", OpenAI 흉내 호출 {stub_calls}회(로컬) → {RUN}")
    return 0 if all_ok else 1


if __name__ == "__main__":
    sys.exit(main())
