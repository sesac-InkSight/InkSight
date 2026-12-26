"""보고서 RAG: 준비 실패를 실제 HTTP(POST /internal/reports/draft)로 확인한다.

이전 수동 검증은 ReportError 객체만 봤다. 여기서는 앱을 거쳐
- HTTP 500, {"error": {"code": "RAG_PREPARATION_FAILED", "message": 기존 문구}} 그대로
- 원인: 전문 지식·규칙 파일 누락, JSON 손상,
  준비 단계 4곳에서 RuntimeError·AttributeError·ZeroDivisionError·IndexError·InvalidOperation,
  JSON 직렬화 실패(NaN 유사도)
- LLM 호출 0회(재시도 없음), v6 등 다른 버전으로 자동 전환 없음(사용자 메시지 생성·프롬프트 재로딩 없음)
- 로그에 요약표 값·예외 메시지 원문·파일 경로가 남지 않고 예외 종류만 남음
- 실패 뒤 같은 앱에서 정상 v7 생성 유지
- 벡터 파일 문제(누락·손상·불일치)는 실패가 아니라 의미 검색만 건너뛴다

실제 report_knowledge 파일은 손대지 않는다: 손상 시험은 tmp_path에 복사본을 만들고
KNOWLEDGE_DIR만 그 복사본으로 바꾼다(monkeypatch, 시험 뒤 원래대로). 실제 API 호출 없음.
"""
import hashlib
import json
import logging
import shutil
from decimal import InvalidOperation

import pytest
from fastapi.testclient import TestClient

import app.interpretation_rules as interpretation_rules
import app.report as report
import app.report_api as report_api
import app.report_retriever as report_retriever
from app.llm import FakeClient
from app.report import report_settings
from app.report_main import create_app
from tests.report_prompt_pin import pin_legacy_report_defaults
from tests.test_report_rag_rules import DRAFT_URL, OK_OUTPUT, nested_summary

REAL_DIR = interpretation_rules.KNOWLEDGE_DIR
FILES = ["control.json", "control_context.json", "control_vectors.json", "control_query_vector.json"]
RAG_BODY = {"error": {"code": "RAG_PREPARATION_FAILED",
                      "message": "보고서 생성에 필요한 전문 지식을 준비하지 못했습니다."}}
SENSITIVE_SUMMARY = "민감한-요약표-표식-Q7X2"
SENSITIVE_ERROR = "민감한-예외-원문-ZK41"


def real_hashes():
    return {name: hashlib.sha256((REAL_DIR / name).read_bytes()).hexdigest() for name in FILES}


HASHES_AT_IMPORT = real_hashes()


def sensitive_summary() -> dict:
    s = nested_summary("0", 3)
    s["비고"] = SENSITIVE_SUMMARY
    return s


@pytest.fixture
def env(monkeypatch, caplog):
    """보고서 앱 + 가짜 LLM + 사용자 메시지 생성·프롬프트 재로딩 감시."""
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    caplog.set_level(logging.DEBUG)
    pin_legacy_report_defaults(monkeypatch)  # 규칙·검색 파일을 쓰는 RAG 준비 단계는 v7~v11 경로다(v12는 test_report_default_v12.py)
    s = report_settings(backoff=0.0)
    fake = FakeClient(s, script=[OK_OUTPUT, OK_OUTPUT])
    http = TestClient(create_app(s, fake))  # 프롬프트(v7)는 여기서 한 번 읽는다

    built, reloaded = [], []
    real_build = report.build_user_prompt

    def spy_build(*args, **kwargs):
        built.append(kwargs.get("version"))
        return real_build(*args, **kwargs)

    def spy_load(*args, **kwargs):
        reloaded.append((args, kwargs))
        raise AssertionError("요청 중 프롬프트 다시 읽기(다른 버전 전환 시도)")

    monkeypatch.setattr(report, "build_user_prompt", spy_build)
    monkeypatch.setattr(report_api, "load_report_prompt", spy_load)

    class Env:
        pass

    e = Env()
    e.http, e.fake, e.built, e.reloaded, e.caplog, e.monkeypatch = http, fake, built, reloaded, caplog, monkeypatch
    return e


def post(e, exam_id=77):
    return e.http.post(DRAFT_URL, json={"examId": exam_id, "summary": sensitive_summary()})


def assert_rag_failure(e, response, exc_type_name: str, hidden: list[str]):
    assert response.status_code == 500
    assert response.json() == RAG_BODY
    # LLM 호출·재시도 없음, 다른 버전 사용자 메시지·프롬프트로 전환 없음
    assert e.fake.calls == 0 and len(e.fake.script) == 2
    assert e.built == [] and e.reloaded == []
    # 로그: 예외 종류와 검사 번호만, 민감 정보·예외 원문·경로 없음
    errors = [r for r in e.caplog.records if r.levelno >= logging.ERROR]
    assert [r.getMessage() for r in errors] == [f"report exam=77 RAG 준비 실패: {exc_type_name}"]
    assert errors[0].exc_info is None  # traceback(예외 원문 포함)도 남기지 않는다
    text = e.caplog.text + response.text
    for secret in [SENSITIVE_SUMMARY, *hidden]:
        assert secret not in text


# ---- 1. 파일 누락·JSON 손상 / 벡터 불일치 ----

def edit_json(path, fn):
    data = json.loads(path.read_text(encoding="utf-8"))
    result = fn(data)
    path.write_text(json.dumps(data if result is None else result, ensure_ascii=False), encoding="utf-8")


def truncate(path):
    path.write_text(path.read_text(encoding="utf-8")[:200], encoding="utf-8")


def set_first_vector_element(path, text):
    data = json.loads(path.read_text(encoding="utf-8"))
    first = next(iter(data["vectors"]))
    data["vectors"][first] = "__V__"
    items = ["0.5"] * 1536
    items[3] = text
    raw = json.dumps(data, ensure_ascii=False).replace('"__V__"', "[" + ", ".join(items) + "]")
    path.write_text(raw, encoding="utf-8")


FILE_CASES = {
    "missing-rules": (lambda d: (d / "control.json").unlink(), "FileNotFoundError"),
    "missing-context": (lambda d: (d / "control_context.json").unlink(), "FileNotFoundError"),
    "broken-rules": (lambda d: truncate(d / "control.json"), "JSONDecodeError"),
    "broken-context": (lambda d: truncate(d / "control_context.json"), "JSONDecodeError"),
    "duplicate-context-id": (lambda d: edit_json(d / "control_context.json", lambda k: k["entries"].append(
        dict(k["entries"][0]))), "ValueError"),
}

# 벡터가 없거나 안 맞아도 필수 지식은 전부 들어가므로 보고서는 만든다(값은 (망가뜨리기, 로그에 남는 예외 종류))
VECTOR_CASES = {
    "missing-vectors": (lambda d: (d / "control_vectors.json").unlink(), "FileNotFoundError"),
    "missing-query": (lambda d: (d / "control_query_vector.json").unlink(), "FileNotFoundError"),
    "broken-vectors": (lambda d: truncate(d / "control_vectors.json"), "JSONDecodeError"),
    "broken-query": (lambda d: truncate(d / "control_query_vector.json"), "JSONDecodeError"),
    "knowledge-changed-hash": (lambda d: edit_json(d / "control_context.json", lambda k: k["entries"][0].update(
        description="바뀐 설명")), "ValueError"),
    "vector-model": (lambda d: edit_json(d / "control_vectors.json", lambda v: v.update(
        embedding_model="text-embedding-3-large")), "ValueError"),
    "vector-dimension": (lambda d: edit_json(d / "control_vectors.json", lambda v: v.update(dimension=3072)),
                         "ValueError"),
    "vector-id": (lambda d: edit_json(d / "control_vectors.json", lambda v: v["vectors"].update(
        CONTROL_CONTEXT_999=v["vectors"].pop("CONTROL_CONTEXT_003"))), "ValueError"),
    "vector-nan": (lambda d: set_first_vector_element(d / "control_vectors.json", "NaN"), "ValueError"),
    "vector-huge-int": (lambda d: set_first_vector_element(d / "control_vectors.json", "1" + "0" * 400),
                        "ValueError"),
    "query-text-changed": (lambda d: edit_json(d / "control_query_vector.json", lambda q: q.update(
        query_text=q["query_text"] + "\n검색 주제 추가")), "ValueError"),
    "query-zero": (lambda d: edit_json(d / "control_query_vector.json", lambda q: q.update(
        vector=[0.0] * 1536)), "ValueError"),
}


@pytest.mark.parametrize("name", list(FILE_CASES))
def test_rag_file_problems_return_500_over_http(env, tmp_path, name):
    copy = tmp_path / "report_knowledge"
    copy.mkdir()
    for f in FILES:
        shutil.copyfile(REAL_DIR / f, copy / f)
    mutate, exc_name = FILE_CASES[name]
    mutate(copy)
    env.monkeypatch.setattr(report_retriever, "KNOWLEDGE_DIR", copy)
    env.monkeypatch.setattr(interpretation_rules, "KNOWLEDGE_DIR", copy)
    r = post(env)
    assert_rag_failure(env, r, exc_name, hidden=[str(tmp_path), "report_knowledge", "control_"])


@pytest.mark.parametrize("name", list(VECTOR_CASES))
def test_stale_vectors_still_generate_report(env, tmp_path, name):
    copy = tmp_path / "report_knowledge"
    copy.mkdir()
    for f in FILES:
        shutil.copyfile(REAL_DIR / f, copy / f)
    mutate, exc_name = VECTOR_CASES[name]
    mutate(copy)
    env.monkeypatch.setattr(report_retriever, "KNOWLEDGE_DIR", copy)
    env.monkeypatch.setattr(interpretation_rules, "KNOWLEDGE_DIR", copy)
    r = post(env)
    assert r.status_code == 200, r.text
    assert env.fake.calls == 1
    contexts, _ = json.JSONDecoder().raw_decode(env.fake.last_user.partition("[전문 지식 검색 결과]\n")[2])
    assert [c["knowledge_id"] for c in contexts] == ["CONTROL_CONTEXT_001", "CONTROL_CONTEXT_002",
                                                     "CONTROL_CONTEXT_003"]
    assert {c["retrieval_method"] for c in contexts} == {"required_context"}
    warnings = [r.getMessage() for r in env.caplog.records if r.name == "inksight.report" and r.levelno == logging.WARNING]
    assert warnings == [f"전문 지식 의미 검색을 건너뜀: {exc_name}"]
    assert str(tmp_path) not in env.caplog.text


# ---- 2. 준비 단계 예외 ----

EXCEPTIONS = [RuntimeError, AttributeError, ZeroDivisionError, IndexError, InvalidOperation]
STAGES = ["evaluate_control", "retrieve_control_context", "prepare_rule_results", "prepare_context_results"]


@pytest.mark.parametrize("stage", STAGES)
@pytest.mark.parametrize("exc_type", EXCEPTIONS, ids=lambda t: t.__name__)
def test_rag_stage_exceptions_return_500_over_http(env, stage, exc_type):
    def raise_it(*args, **kwargs):
        raise exc_type(f"{SENSITIVE_ERROR} {SENSITIVE_SUMMARY}")

    env.monkeypatch.setattr(report, stage, raise_it)
    r = post(env)
    assert_rag_failure(env, r, exc_type.__name__, hidden=[SENSITIVE_ERROR])


def test_rag_result_not_json_serializable_returns_500(env):
    """검색 결과에 NaN 유사도가 섞이면 JSON 직렬화(allow_nan=False)에서 막힌다."""
    real = report.retrieve_control_context

    def with_nan(summary, *args, **kwargs):
        results = real(summary, *args, **kwargs)
        results[0]["similarity"] = float("nan")
        return results

    env.monkeypatch.setattr(report, "retrieve_control_context", with_nan)
    assert_rag_failure(env, post(env), "ValueError", hidden=[])


# ---- 3. 실패 뒤 정상 v7 생성 유지 ----

def test_v7_still_generates_after_rag_failure_on_same_app(env):
    real = report.retrieve_control_context
    state = {"fail": True}

    def flaky(*args, **kwargs):
        if state["fail"]:
            raise RuntimeError(SENSITIVE_ERROR)
        return real(*args, **kwargs)

    env.monkeypatch.setattr(report, "retrieve_control_context", flaky)
    assert_rag_failure(env, post(env), "RuntimeError", hidden=[SENSITIVE_ERROR])

    state["fail"] = False
    ok = post(env)
    assert ok.status_code == 200, ok.text
    assert ok.json()["promptVersion"] == "v7"
    assert env.fake.calls == 1 and env.built == [7] and env.reloaded == []
    assert "[전문 지식 검색 결과]" in env.fake.last_user


def test_real_knowledge_files_untouched():
    assert real_hashes() == HASHES_AT_IMPORT
