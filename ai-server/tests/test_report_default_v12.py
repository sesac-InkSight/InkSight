"""운영 기본값(보고서 v16 + gpt-6.1-terra)을 고정하지 않은 앱에서 확인한다. 실제 LLM 호출 없음.

버전 고정(report_prompt_pin)을 쓰지 않는다. 기본값이 바뀌면 이 파일이 먼저 실패해야 한다.
파일 이름의 v12는 처음 만들 때의 기본값이다(2026-12-23 기본값이 v16으로 바뀜).
"""
import json
import logging

import pytest
from fastapi.testclient import TestClient

import app.report_interpretation_v2 as engine
from app.llm import FakeClient
from app.report import FakeReportClient, report_settings
from app.report_main import create_app
from tests.report_profiles import DEFAULT_EVIDENCE, make_profile
from tests.v12_support import section_json

URL = "/internal/reports/draft"
MARK = "민감한-요약표-표식-V12"


@pytest.fixture
def profile(monkeypatch):
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    return make_profile("default", monkeypatch, {}, {}, extra={"memo": {"note": MARK}})


def app_with(profile, *script):
    s = report_settings(backoff=0.0)
    fake = FakeClient(s, script=list(script))
    return TestClient(create_app(s, fake)), fake


def post(http, summary, exam_id=77):
    return http.post(URL, json={"examId": exam_id, "summary": summary})


def test_default_app_uses_v16_prompt_and_terra(profile):
    http, fake = app_with(profile, profile.output())
    r = post(http, profile.summary)
    assert r.status_code == 200, r.text
    assert (r.json()["promptVersion"], r.json()["model"]) == ("v16", "gpt-6.1-terra")
    assert fake.calls == 1
    assert section_json(fake.last_user, "[사용 가능한 근거 지표]") == DEFAULT_EVIDENCE
    # v12 이상은 해석 결과만 보낸다: 요약표 원문과 v7 RAG 구간은 없다
    for absent in (MARK, "[구조적 요약표]", "[해석 규칙 판단 결과]", "[전문 지식 검색 결과]"):
        assert absent not in fake.last_user


def test_default_app_with_builtin_fake_provider(profile):
    s = report_settings(provider="fake", backoff=0.0)
    r = post(TestClient(create_app(s, FakeReportClient(s))), profile.summary)
    assert r.status_code == 200, r.text
    assert (r.json()["promptVersion"], r.json()["model"]) == ("v16", "fake-report")
    assert {x["name"]: x["value"] for x in r.json()["evidenceScores"][0]["scores"]} == DEFAULT_EVIDENCE


@pytest.mark.parametrize("content, error", [(None, "FileNotFoundError"), ("{", "JSONDecodeError"), ("{}", "ValueError")],
                         ids=["missing", "broken", "wrong-schema"])
def test_default_app_knowledge_file_problem_is_500(profile, monkeypatch, tmp_path, caplog, content, error):
    path = tmp_path / "control_v2.json"
    if content is not None:
        path.write_text(content, encoding="utf-8")
    monkeypatch.setattr(engine, "KNOWLEDGE_PATH", path)
    caplog.set_level(logging.DEBUG)
    http, fake = app_with(profile, profile.output())
    r = post(http, profile.summary)
    assert r.status_code == 500
    assert r.json() == {"error": {"code": "RAG_PREPARATION_FAILED",
                                  "message": "보고서 생성에 필요한 전문 지식을 준비하지 못했습니다."}}
    assert fake.calls == 0
    errors = [x for x in caplog.records if x.levelno >= logging.ERROR]
    assert len(errors) == 1 and error in errors[0].getMessage() and errors[0].exc_info is None
    assert MARK not in caplog.text + r.text and str(tmp_path) not in caplog.text + r.text


@pytest.mark.parametrize("change", [
    {"core__FM": 7},          # 값 다름
    {"core__EA": 6.5},        # 문자열 → 숫자
    {"core__R": 22},          # 요약표에는 있지만 허용되지 않은 지표
], ids=["value", "type", "not-allowed"])
def test_default_app_rejects_wrong_evidence_after_one_call(profile, change):
    http, fake = app_with(profile, profile.output(**change), profile.output())
    r = post(http, profile.summary)
    assert r.status_code == 502 and r.json()["error"]["code"] == "OUTPUT_CHECK_FAILED"
    assert fake.calls == 1  # 출력 검사 실패는 다시 요청하지 않는다


def test_default_app_rejects_missing_required_evidence(profile):
    out = json.loads(profile.output())
    out["evidenceScores"][0]["scores"].pop()
    http, fake = app_with(profile, json.dumps(out, ensure_ascii=False))
    r = post(http, profile.summary)
    assert r.status_code == 502 and r.json()["error"]["code"] == "OUTPUT_CHECK_FAILED" and fake.calls == 1
