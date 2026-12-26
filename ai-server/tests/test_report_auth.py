"""팀 앱(create_app)에 붙은 보고서 경로의 X-Internal-Token 인증.
실제 LLM은 부르지 않는다(FakeClient)."""
import logging

import pytest
from fastapi.testclient import TestClient

from app.config import load_settings
from app.llm import FakeClient
from app.main import create_app
from app.report import report_settings
from tests.report_profiles import PROFILE_NAMES, make_profile

URL = "/internal/reports/draft"
REQ = {"examId": 7, "summary": {"core": {"EB": "3:2"}}}
GOOD = ('{"content": "격리 시험 보고서", "evidenceScores": '
        '[{"section": "핵심", "scores": [{"name": "core.EB", "value": "3:2"}]}]}')
SECRET = "iso-secret-7f3a9c"
PROFILE = None


@pytest.fixture(autouse=True, params=PROFILE_NAMES)
def profile(request, monkeypatch):
    """모든 인증 시험을 이전 기본값(v7 + gpt-4.1-mini)과 현재 기본값에서 각각 돌린다."""
    global PROFILE
    PROFILE = make_profile(request.param, monkeypatch, REQ["summary"], {"core.EB": "3:2"})
    yield PROFILE
    PROFILE = None


def good():
    return GOOD if PROFILE.name == "v7" else PROFILE.output(content="격리 시험 보고서", section="핵심")


def body():
    return {"examId": REQ["examId"], "summary": PROFILE.summary}


def make(token, monkeypatch):
    for n in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL", "AI_SERVER_TOKEN"):
        monkeypatch.delenv(n, raising=False)
    cfg = report_settings(backoff=0.0)
    rep = FakeClient(cfg, script=[good()])
    app = create_app(settings=load_settings(provider="fake", backoff=0.0, prompt_version=1),
                     client=FakeClient(script=[]), token=token, report_config=cfg, report_client=rep)
    return TestClient(app), rep


@pytest.mark.parametrize("headers", [{}, {"X-Internal-Token": "wrong"}, {"X-Internal-Token": ""},
                                     {"X-Internal-Token": SECRET + "x"}, {"X-Internal-Token": SECRET.upper()}])
def test_rejected_without_valid_token_and_llm_not_called(headers, monkeypatch, caplog):
    http, rep = make(SECRET, monkeypatch)
    caplog.set_level(logging.DEBUG)
    r = http.post(URL, json=body(), headers=headers)
    assert r.status_code == 401 and r.json() == {"message": "인증이 필요합니다."}
    assert rep.calls == 0  # 인증 전에 막혀 LLM(보고서 생성)이 불리지 않는다
    assert SECRET not in caplog.text
    for v in headers.values():
        if v:
            assert v not in caplog.text


def test_valid_token_creates_draft_and_not_logged(monkeypatch, caplog):
    http, rep = make(SECRET, monkeypatch)
    caplog.set_level(logging.DEBUG)
    r = http.post(URL, json=body(), headers={"X-Internal-Token": SECRET})
    assert r.status_code == 200, r.text
    assert r.json()["content"] == PROFILE.body("격리 시험 보고서") and r.json()["promptVersion"] == {"v7": "v7", "default": "v16"}[PROFILE.name]
    assert rep.calls == 1
    assert SECRET not in caplog.text


def test_invalid_summary_with_valid_token_keeps_report_error_format(monkeypatch):
    http, rep = make(SECRET, monkeypatch)
    r = http.post(URL, json={"examId": 1, "summary": "x"}, headers={"X-Internal-Token": SECRET})
    assert r.status_code == 422
    assert r.json() == {"error": {"code": "INVALID_SUMMARY", "message": "유효하지 않은 요약표입니다."}}
    assert rep.calls == 0


def test_invalid_summary_without_token_is_401_first(monkeypatch):
    http, _ = make(SECRET, monkeypatch)
    r = http.post(URL, json={"examId": 1, "summary": "x"})
    assert r.status_code == 401


@pytest.mark.parametrize("token", ["", "   ", None])
def test_auth_disabled_when_token_empty_blank_or_env_missing(token, monkeypatch):
    http, rep = make(token, monkeypatch)  # None이면 환경 변수(삭제됨)를 읽어 빈 값
    r = http.post(URL, json=body())
    assert r.status_code == 200, r.text
    assert rep.calls == 1


def test_server_token_padded_is_stripped(monkeypatch):
    http, _ = make("  " + SECRET + "  ", monkeypatch)
    assert http.post(URL, json=body(), headers={"X-Internal-Token": SECRET}).status_code == 200


def test_env_token_used_when_param_none(monkeypatch):
    for n in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(n, raising=False)
    monkeypatch.setenv("AI_SERVER_TOKEN", SECRET)
    cfg = report_settings(backoff=0.0)
    app = create_app(settings=load_settings(provider="fake", backoff=0.0, prompt_version=1),
                     client=FakeClient(script=[]), report_config=cfg, report_client=FakeClient(cfg, script=[good()]))
    http = TestClient(app)
    assert http.post(URL, json=body()).status_code == 401
    assert http.post(URL, json=body(), headers={"X-Internal-Token": SECRET}).status_code == 200
