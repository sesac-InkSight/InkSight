"""팀 서버(app/main.py create_app)에 보고서 라우터를 붙였을 때의 시험. 팀 main.py는 고치지 않는다.

팀 서버는 요청 형식 오류를 {"message": ...}로 바꾸는 앱 전체 처리기를 가진다.
보고서 경로는 그 처리기와 상관없이 기존 Spring 계약 형식을 지켜야 한다.
"""
import pytest
from fastapi.testclient import TestClient

from app.config import load_settings
from app.llm import FakeClient
from app.main import create_app as create_team_app
from app.report import report_settings
from app.report_api import create_report_router

DRAFT_URL = "/internal/reports/draft"
VALID_REQUEST = {"examId": 12, "summary": {"core": {"EB": "3:2"}}}
GOOD_OUTPUT = '{"content": "팀 서버에서 만든 보고서", "evidenceScores": []}'


@pytest.fixture
def team_http(monkeypatch):
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    # 팀 시험(tests/test_server.py)과 같은 방식으로 팀 앱을 만든다
    team_app = create_team_app(load_settings(provider="fake", backoff=0.0, prompt_version=1),
                               FakeClient(script=[]))
    report_fake = FakeClient(report_settings(backoff=0.0), script=[GOOD_OUTPUT])
    team_app.include_router(create_report_router(report_settings(backoff=0.0), report_fake))
    return TestClient(team_app)


def test_report_works_inside_team_app(team_http):
    r = team_http.post(DRAFT_URL, json=VALID_REQUEST)
    assert r.status_code == 200, r.text
    assert r.json()["content"] == "팀 서버에서 만든 보고서"
    assert r.json()["model"] == "gpt-4.1-mini" and r.json()["promptVersion"] == "v1"


def test_report_keeps_its_error_format_inside_team_app(team_http):
    r = team_http.post(DRAFT_URL, json={"examId": 12, "summary": {}})
    assert r.status_code == 422
    assert r.json() == {"error": {"code": "INVALID_SUMMARY", "message": "유효하지 않은 요약표입니다."}}

    r = team_http.post(DRAFT_URL, json={**VALID_REQUEST, "examId": 0})
    assert r.status_code == 422
    assert any(err["loc"] == ["body", "examId"] for err in r.json()["detail"])


def test_team_routes_keep_team_error_format(team_http):
    # 보고서 라우터를 붙여도 팀 경로의 오류 형식은 바뀌지 않는다
    r = team_http.post("/coding/suggest", json={"exam_id": 1})
    assert r.status_code == 422
    assert r.json() == {"message": "요청 형식이 올바르지 않습니다."}


def test_report_output_check_failure_inside_team_app(team_http):
    r = team_http.post(DRAFT_URL, json=VALID_REQUEST)  # 첫 응답은 GOOD_OUTPUT
    assert r.status_code == 200
    # 스크립트가 비면 팀 FakeClient는 부호 제안 JSON을 돌려준다 → 보고서 형식 검사에서 걸러져야 한다
    r = team_http.post(DRAFT_URL, json=VALID_REQUEST)
    assert r.status_code == 502
    assert r.json()["error"]["code"] == "OUTPUT_CHECK_FAILED"
