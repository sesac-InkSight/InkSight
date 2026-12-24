"""PR #31 리뷰 반영분 격리 시험(Python AI 서버).

- 실제 OpenAI는 부르지 않는다: FakeClient 또는 OpenAI SDK의 responses.create 자리에 가짜를 넣는다.
- 오류 코드/상태, 재요청 횟수, 응답·로그 비노출을 확인한다.
"""
import asyncio
import logging

import httpx
import openai
import pytest
from fastapi.testclient import TestClient

import app.report as report
from app.config import load_settings
from app.llm import FakeClient, FatalLLMError, QuotaExceededError, RetryableLLMError
from app.main import create_app
from app.report_prompts import load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests.report_profiles import PROFILE_NAMES, make_profile

URL = "/internal/reports/draft"
TOKEN = "pr31-internal-token-SECRET-9c1d"
API_KEY = "sk-pr31-fake-key-DO-NOT-LEAK-4f2e"
SUMMARY_MARK = "SUMMARY-RAW-MARK-77a1"
CONTENT_MARK = "REPORT-BODY-MARK-91bf"
REQ = {"examId": 31, "summary": {"core": {"EB": SUMMARY_MARK, "R": 20}}}
# 응답 자리표: 실제 글은 프로필(v7 / 현재 기본값)의 요약표에 맞춰 make_app에서 만든다
GOOD = "<<GOOD>>"
WRONG_TYPE = "<<WRONG_TYPE>>"
ENV = ["AI_PROVIDER", "AI_MODEL", "AI_API_KEY", "AI_API_KEY_OPENAI", "AI_API_KEY_ANTHROPIC", "AI_MODEL_OPENAI",
       "AI_REPORT_PROVIDER", "AI_REPORT_MODEL", "AI_OCR_PROVIDER", "AI_SERVER_TOKEN",
       "AI_LLM_TIMEOUT_SECONDS", "AI_RETRY_BACKOFF_SECONDS"]


@pytest.fixture(autouse=True, params=PROFILE_NAMES)
def profile(request, monkeypatch):
    """모든 시험을 이전 기본값(v7 + gpt-4.1-mini)과 현재 기본값에서 각각 돌린다."""
    global PROFILE
    for n in ENV:
        monkeypatch.delenv(n, raising=False)
    PROFILE = make_profile(request.param, monkeypatch, REQ["summary"], {"core.R": 20},
                           extra={"memo": {"note": SUMMARY_MARK}})
    yield PROFILE
    PROFILE = None


PROFILE = None


def resolve(item):
    if item == GOOD:
        return PROFILE.output(content=CONTENT_MARK + " 본문", section="핵심")
    if item == WRONG_TYPE:
        changed = {"core__R": "20"} if PROFILE.name == "v7" else {"core__FM": "6"}
        return PROFILE.output(content=CONTENT_MARK, section="핵심", **changed)
    return item


def make_app(script=None, client=None):
    cfg = report.report_settings(backoff=0.0)
    rep = client if client is not None else FakeClient(cfg, script=[resolve(x) for x in script or []])
    app = create_app(settings=load_settings(provider="fake", backoff=0.0, prompt_version=1),
                     client=FakeClient(script=[]), token=TOKEN, report_config=cfg, report_client=rep)
    return TestClient(app), rep


def request_body():
    return {"examId": REQ["examId"], "summary": PROFILE.summary}


def post(http):
    return http.post(URL, json=request_body(), headers={"X-Internal-Token": TOKEN})


def assert_no_secret(*texts):
    for t in texts:
        for secret in (API_KEY, TOKEN, SUMMARY_MARK, CONTENT_MARK):
            assert secret not in t, f"노출: {secret}"


# ---- 오류 코드 ----

@pytest.mark.parametrize("script, status, code, calls", [
    ([QuotaExceededError("HTTP 429 사용 한도 초과"), GOOD], 503, "QUOTA_EXCEEDED", 1),
    ([FatalLLMError("HTTP 400"), GOOD], 502, "LLM_CALL_FAILED", 1),
    ([RetryableLLMError("HTTP 500"), RetryableLLMError("HTTP 500"), GOOD], 502, "LLM_CALL_FAILED", 2),
    (['{"content": "x"}'], 502, "OUTPUT_CHECK_FAILED", 1),           # 근거 점수 누락
    (["JSON 아님"], 502, "OUTPUT_CHECK_FAILED", 1),
    ([WRONG_TYPE], 502, "OUTPUT_CHECK_FAILED", 1),  # 자료형 다름
])
def test_error_mapping_and_no_leak(script, status, code, calls, caplog):
    caplog.set_level(logging.DEBUG)
    http, rep = make_app(script)
    r = post(http)
    assert r.status_code == status, r.text
    assert r.json()["error"]["code"] == code
    assert rep.calls == calls
    assert_no_secret(r.text, caplog.text)


def test_retryable_then_success_is_retried_once():
    http, rep = make_app([RetryableLLMError("HTTP 500"), GOOD])
    r = post(http)
    assert r.status_code == 200 and rep.calls == 2


def test_quota_from_openai_sdk_is_503_and_not_retried(monkeypatch, caplog):
    """OpenAI SDK가 429 insufficient_quota를 던지면 팀 OpenAIClient → QuotaExceededError → 503(재요청 없음)."""
    caplog.set_level(logging.DEBUG)
    monkeypatch.setenv("AI_API_KEY_OPENAI", API_KEY)
    s = report.report_settings(backoff=0.0)
    client = report.make_report_client(s)
    calls = {"n": 0}

    async def create(**kwargs):
        calls["n"] += 1
        resp = httpx.Response(429, request=httpx.Request("POST", "https://invalid.local/v1/responses"))
        raise openai.RateLimitError("quota", response=resp,
                                    body={"error": {"code": "insufficient_quota", "type": "insufficient_quota",
                                                    "message": "You exceeded your current quota"}})

    client._client.responses.create = create
    http, _ = make_app(client=client)
    r = post(http)
    assert r.status_code == 503 and r.json()["error"]["code"] == "QUOTA_EXCEEDED"
    assert calls["n"] == 1
    assert_no_secret(r.text, caplog.text)


def test_rate_limit_without_quota_is_retried(monkeypatch):
    """일반 429(한도 아님)는 재요청 대상(최대 2번) → 502."""
    monkeypatch.setenv("AI_API_KEY_OPENAI", API_KEY)
    client = report.make_report_client(report.report_settings(backoff=0.0))
    calls = {"n": 0}

    async def create(**kwargs):
        calls["n"] += 1
        resp = httpx.Response(429, request=httpx.Request("POST", "https://invalid.local/v1/responses"))
        raise openai.RateLimitError("rate", response=resp,
                                    body={"error": {"code": "rate_limit_exceeded", "message": "slow down"}})

    client._client.responses.create = create
    http, _ = make_app(client=client)
    r = post(http)
    assert r.status_code == 502 and r.json()["error"]["code"] == "LLM_CALL_FAILED"
    assert calls["n"] == 2


def test_auth_failure_from_openai_is_502_without_key(monkeypatch, caplog):
    """OpenAI 401(키 잘못됨)은 재요청하지 않고 502. 키 값은 응답·로그에 없다."""
    caplog.set_level(logging.DEBUG)
    monkeypatch.setenv("AI_API_KEY_OPENAI", API_KEY)
    client = report.make_report_client(report.report_settings(backoff=0.0))
    calls = {"n": 0}

    async def create(**kwargs):
        calls["n"] += 1
        resp = httpx.Response(401, request=httpx.Request("POST", "https://invalid.local/v1/responses"))
        raise openai.AuthenticationError(f"Incorrect API key provided: {API_KEY}", response=resp,
                                         body={"error": {"code": "invalid_api_key",
                                                         "message": f"Incorrect API key provided: {API_KEY}"}})

    client._client.responses.create = create
    http, _ = make_app(client=client)
    r = post(http)
    assert r.status_code == 502 and r.json()["error"]["code"] == "LLM_CALL_FAILED"
    assert calls["n"] == 1
    assert_no_secret(r.text, caplog.text)


def test_missing_api_key_is_502_and_server_still_up(caplog):
    caplog.set_level(logging.DEBUG)
    cfg = report.report_settings(backoff=0.0)  # openai, 키 없음
    app = create_app(settings=load_settings(provider="fake", backoff=0.0, prompt_version=1),
                     client=FakeClient(script=[]), token=TOKEN, report_config=cfg)
    r = post(TestClient(app))
    assert r.status_code == 502 and r.json()["error"]["code"] == "LLM_CALL_FAILED"
    assert_no_secret(r.text, caplog.text)


def test_wrong_internal_token_401_no_llm_call():
    http, rep = make_app([GOOD])
    r = http.post(URL, json=request_body(), headers={"X-Internal-Token": "wrong"})
    assert r.status_code == 401 and rep.calls == 0
    assert SUMMARY_MARK not in r.text


def test_success_log_has_no_summary_or_body(caplog):
    caplog.set_level(logging.DEBUG)
    http, _ = make_app([GOOD])
    r = post(http)
    assert r.status_code == 200
    assert r.json()["promptVersion"] == {"v7": "v7", "default": "v16"}[PROFILE.name]
    assert r.json()["model"] == {"v7": "gpt-4.1-mini", "default": "gpt-6.1-terra"}[PROFILE.name]
    for secret in (API_KEY, TOKEN, SUMMARY_MARK, CONTENT_MARK):
        assert secret not in caplog.text


def test_prompt_version_label_kept():
    s = report.report_settings(provider="fake", backoff=0.0)
    # v7은 버전을 명시해 읽고, 현재 기본값은 버전 없이 읽는다
    p = load_report_prompt(s.prompts_dir, 7) if PROFILE.name == "v7" else load_report_prompt(s.prompts_dir)
    label = {"v7": "v7", "default": "v16"}[PROFILE.name]
    summary = {"core": {"R": 20}} if PROFILE.name == "v7" else PROFILE.summary
    assert p.label == label and len(p.fingerprint) == 12
    draft = asyncio.run(report.generate_report_draft(
        ReportDraftRequest(examId=1, summary=summary), report.make_report_client(s), p, s))
    assert draft.promptVersion == label


# ---- PR #31 추가 수정: Spring이 읽는 503 QUOTA_EXCEEDED 본문 계약 ----

def test_quota_503_body_contract_for_spring(caplog):
    """Spring ServerReportAi.isQuotaExceeded는 503 본문의 error.code만 본다: 그 형식을 고정한다."""
    caplog.set_level(logging.DEBUG)
    http, rep = make_app([QuotaExceededError("HTTP 429 사용 한도 초과 " + API_KEY)])
    r = post(http)
    assert r.status_code == 503
    assert r.headers["content-type"].startswith("application/json")
    body = r.json()
    assert set(body) == {"error"}
    assert body["error"]["code"] == "QUOTA_EXCEEDED"          # 대문자 그대로(Spring은 정확히 비교)
    assert body["error"]["message"] == "AI 사용 한도를 초과했습니다. 관리자에게 문의해 주세요."
    assert rep.calls == 1
    assert_no_secret(r.text, caplog.text)


def test_quota_exceeded_error_object():
    e = report.quota_exceeded()
    assert (e.status_code, e.code) == (503, "QUOTA_EXCEEDED")


@pytest.mark.parametrize("script", [
    [FatalLLMError("HTTP 400")],
    [RetryableLLMError("HTTP 500"), RetryableLLMError("HTTP 500")],
    ["JSON 아님"],
])
def test_non_quota_failures_never_use_quota_code(script):
    """한도 초과가 아닌 실패는 503 QUOTA_EXCEEDED로 보이면 안 된다(Spring이 한도 안내를 잘못 띄움)."""
    http, rep = make_app(script)
    r = post(http)
    assert rep.calls == len(script)  # LLM 실패까지 갔는지 확인(그 전에 멈춘 502로 통과하지 않게)
    assert r.status_code == 502
    assert r.json()["error"]["code"] != "QUOTA_EXCEEDED"


def test_wrong_token_401_body_has_no_quota_code_and_no_secret():
    """401은 Spring에서 AI_SERVER_AUTH_FAILED로 바뀐다. 본문엔 토큰·요약 원문이 없어야 한다."""
    http, rep = make_app([GOOD])
    r = http.post(URL, json=request_body(), headers={"X-Internal-Token": "wrong-" + TOKEN})
    assert r.status_code == 401 and rep.calls == 0
    assert "QUOTA_EXCEEDED" not in r.text
    assert_no_secret(r.text)
    assert "wrong-" not in r.text
