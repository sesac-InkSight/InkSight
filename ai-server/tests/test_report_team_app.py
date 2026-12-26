"""팀 공통 AI 서버에 통합된 보고서 API 테스트.

보고서 API의 정상 응답과 오류 응답을 검증하고,
기존 팀 API의 오류 응답 형식이 유지되는지 확인한다.
"""
import pytest
from fastapi.testclient import TestClient

from app.config import load_settings
from app.llm import FakeClient
from app.main import create_app as create_team_app
from app.report import report_settings
from tests.report_profiles import PROFILE_NAMES, make_profile

DRAFT_URL = "/internal/reports/draft"
VALID_REQUEST = {"examId": 12, "summary": {"core": {"EB": "3:2"}}}
# 근거 점수는 최소 1개이고, name은 요약표 전체 경로(core.EB), value는 원래 값과 자료형 그대로여야 한다
GOOD_OUTPUT = ('{"content": "팀 서버에서 만든 보고서", "evidenceScores": '
               '[{"section": "핵심", "scores": [{"name": "core.EB", "value": "3:2"}]}]}')


@pytest.fixture(params=PROFILE_NAMES)
def team_http(request, monkeypatch):
    # 이전 기본값(v7 + gpt-4.1-mini)과 현재 기본값에서 각각 확인한다
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)

    profile = make_profile(request.param, monkeypatch, VALID_REQUEST["summary"], {"core.EB": "3:2"})

    # [변경] 테스트용 보고서 설정 생성
    report_config = report_settings(backoff=0.0)

    # [변경] 보고서 전용 FakeClient 생성
    report_fake = FakeClient(
        report_config,
        script=[GOOD_OUTPUT if profile.name == "v7"
                else profile.output(content="팀 서버에서 만든 보고서", section="핵심")],
    )

    # [변경] 공통 서버 생성 시 보고서 설정과 FakeClient 전달
    team_app = create_team_app(
        settings=load_settings(
            provider="fake",
            backoff=0.0,
            prompt_version=1,
        ),
        client=FakeClient(script=[]),
        report_config=report_config,
        report_client=report_fake,
    )

    http = TestClient(team_app)
    http.profile = profile
    http.valid_request = {**VALID_REQUEST, "summary": profile.summary}
    http.report_fake = report_fake
    return http


def test_report_works_inside_team_app(team_http):
    r = team_http.post(DRAFT_URL, json=team_http.valid_request)
    assert r.status_code == 200, r.text
    assert r.json()["content"] == team_http.profile.body("팀 서버에서 만든 보고서")
    assert (r.json()["model"], r.json()["promptVersion"]) == {
        "v7": ("gpt-4.1-mini", "v7"), "default": ("gpt-6.1-terra", "v16")}[team_http.profile.name]
    assert r.json()["evidenceScores"] == [
        {"section": "핵심", "scores": [{"name": k, "value": v} for k, v in team_http.profile.evidence.items()]}
    ]


def test_report_keeps_its_error_format_inside_team_app(team_http):
    r = team_http.post(DRAFT_URL, json={"examId": 12, "summary": {}})
    assert r.status_code == 422
    assert r.json() == {"error": {"code": "INVALID_SUMMARY", "message": "유효하지 않은 요약표입니다."}}

    r = team_http.post(DRAFT_URL, json={**team_http.valid_request, "examId": 0})
    assert r.status_code == 422
    assert any(err["loc"] == ["body", "examId"] for err in r.json()["detail"])


def test_team_routes_keep_team_error_format(team_http):
    # 보고서 라우터를 붙여도 팀 경로의 오류 형식은 바뀌지 않는다
    r = team_http.post("/coding/suggest", json={"exam_id": 1})
    assert r.status_code == 422
    assert r.json() == {"message": "요청 형식이 올바르지 않습니다."}


def test_report_output_check_failure_inside_team_app(team_http):
    r = team_http.post(DRAFT_URL, json=team_http.valid_request)
    assert r.status_code == 200

    # 스크립트가 비면 팀 FakeClient는 부호 제안 JSON을 돌려준다
    # 보고서 형식 검사에서 걸러져야 한다
    r = team_http.post(DRAFT_URL, json=team_http.valid_request)
    assert r.status_code == 502
    assert r.json()["error"]["code"] == "OUTPUT_CHECK_FAILED"
    assert team_http.report_fake.calls == 2  # LLM 응답을 받은 뒤의 형식 검사에서 걸렸는지
