"""report-ai 내부 API 테스트.

실행: ai-server 폴더에서 `python -m pytest tests/test_report.py`

실제 LLM은 호출하지 않는다.
팀 FakeClient에 가짜 LLM 응답을 넣어 보고서 생성, 출력 검증 및 API 응답을 테스트한다.
"""
import json

import pytest
from fastapi.testclient import TestClient

from app.llm import FakeClient
from app.report import ReportError, report_settings
from app.report_main import create_app

DRAFT_URL = "/internal/reports/draft"

VALID_REQUEST = {
    "examId": 12,
    "summary": {
        "core": {"EB": "3:2"},
        "affect": {"FC:CF+C": "2:1"},
    },
}

GOOD_OUTPUT = """
        {
            "content": "테스트용 AI 보고서입니다.",
            "evidenceScores": [
                {
                    "section": "정동",
                    "scores": [
                        {
                            "name": "FC:CF+C",
                            "value": "2:1"
                        }
                    ]
                }
            ]
        }
        """


@pytest.fixture
def fake(monkeypatch):
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    return FakeClient(report_settings(backoff=0.0), script=[GOOD_OUTPUT])


@pytest.fixture
def client(fake):
    return TestClient(create_app(report_settings(backoff=0.0), fake))


def test_health_ok(client):
    response = client.get("/health")

    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


def test_draft_valid_request_returns_200(client):
    response = client.post(DRAFT_URL, json=VALID_REQUEST)

    assert response.status_code == 200


def test_draft_returns_ai_fields_and_values(client):
    response = client.post(DRAFT_URL, json=VALID_REQUEST)
    body = response.json()

    assert set(body.keys()) == {"content", "evidenceScores", "model", "promptVersion"}
    assert body["content"] == "테스트용 AI 보고서입니다."
    assert body["evidenceScores"] == [
        {
            "section": "정동",
            "scores": [
                {
                    "name": "FC:CF+C",
                    "value": "2:1"
                }
            ]
        }
    ]
    assert body["model"] == "gpt-4.1-mini"
    assert body["promptVersion"] == "v1"


def test_draft_exam_id_zero_returns_422(client):
    payload = {**VALID_REQUEST, "examId": 0}

    response = client.post(DRAFT_URL, json=payload)

    assert response.status_code == 422
    assert any(err["loc"] == ["body", "examId"] for err in response.json()["detail"])


def test_draft_empty_summary_returns_422(client):
    payload = {**VALID_REQUEST, "summary": {}}

    response = client.post(DRAFT_URL, json=payload)

    assert response.status_code == 422
    assert response.json() == {
        "error": {
            "code": "INVALID_SUMMARY",
            "message": "유효하지 않은 요약표입니다."
        }
    }


def test_draft_missing_exam_id_returns_422(client):
    payload = {"summary": VALID_REQUEST["summary"]}

    response = client.post(DRAFT_URL, json=payload)

    assert response.status_code == 422
    errors = response.json()["detail"]
    assert any(err["loc"] == ["body", "examId"] and err["type"] == "missing" for err in errors)


def test_draft_missing_summary_returns_422(client):
    payload = {"examId": VALID_REQUEST["examId"]}

    response = client.post(DRAFT_URL, json=payload)

    assert response.status_code == 422
    assert response.json() == {
        "error": {
            "code": "INVALID_SUMMARY",
            "message": "유효하지 않은 요약표입니다."
        }
    }


def test_report_error_handler(client):
    app = client.app

    @app.get("/test-error")
    def raise_report_error():
        raise ReportError(
            status_code=422,
            code="INVALID_SUMMARY",
            message="유효하지 않은 요약표입니다."
        )

    response = client.get("/test-error")

    assert response.status_code == 422
    assert response.json() == {
        "error": {
            "code": "INVALID_SUMMARY",
            "message": "유효하지 않은 요약표입니다."
        }
    }


def test_draft_invalid_json_returns_502(client, fake):
    fake.script = ["잘못된 JSON 응답"]

    response = client.post(DRAFT_URL, json=VALID_REQUEST)

    assert response.status_code == 502
    assert response.json() == {
        "error": {
            "code": "OUTPUT_CHECK_FAILED",
            "message": "AI 보고서 응답이 올바른 JSON 형식이 아닙니다."
        }
    }


@pytest.mark.parametrize(
    "invalid_output",
    [
        '{}',
        '{"content": 123, "evidenceScores": []}',
        '{"content": "보고서 초안", "evidenceScores": "잘못된 자료형"}',
    ],
)
def test_draft_invalid_structure_returns_502(
    client, fake, invalid_output
):
    fake.script = [invalid_output]

    response = client.post(DRAFT_URL, json=VALID_REQUEST)

    assert response.status_code == 502
    assert response.json() == {
        "error": {
            "code": "OUTPUT_CHECK_FAILED",
            "message": "AI 보고서 응답의 데이터 구조가 올바르지 않습니다."
        }
    }


@pytest.mark.parametrize(
    "empty_content",
    ["", "   ", "\n\n"],
)
def test_draft_empty_content_returns_502(
    client, fake, empty_content
):
    fake.script = [json.dumps({
        "content": empty_content,
        "evidenceScores": [],
    })]

    response = client.post(DRAFT_URL, json=VALID_REQUEST)

    assert response.status_code == 502
    assert response.json() == {
        "error": {
            "code": "OUTPUT_CHECK_FAILED",
            "message": "AI 보고서 본문이 비어 있습니다."
        }
    }


@pytest.mark.parametrize(
    "invalid_output",
    [
        '{"content": "보고서 초안", "evidenceScores": [{"scores": []}]}',
        '{"content": "보고서 초안", "evidenceScores": [{"section": "정동", "scores": "잘못된 자료형"}]}',
        '{"content": "보고서 초안", "evidenceScores": [{"section": "정동", "scores": [{"name": "Afr"}]}]}',
    ],
)
def test_draft_invalid_evidence_returns_502(
    client, fake, invalid_output
):
    fake.script = [invalid_output]

    response = client.post(DRAFT_URL, json=VALID_REQUEST)

    assert response.status_code == 502
    assert response.json() == {
        "error": {
            "code": "OUTPUT_CHECK_FAILED",
            "message": "AI 보고서 응답의 데이터 구조가 올바르지 않습니다."
        }
    }


# ---- 추가 ----

def test_draft_sends_summary_to_llm_once(client, fake):
    client.post(DRAFT_URL, json=VALID_REQUEST)

    assert fake.calls == 1
    assert '"FC:CF+C": "2:1"' in fake.last_user


def test_draft_missing_api_key_returns_502(monkeypatch):
    # 키가 없으면 첫 요청 때 502 LLM_CALL_FAILED. 서버(앱 만들기)는 키 없이도 켜진다
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL", "AI_PROVIDER", "AI_API_KEY", "AI_API_KEY_OPENAI"):
        monkeypatch.delenv(name, raising=False)
    http = TestClient(create_app(report_settings(backoff=0.0)))

    response = http.post(DRAFT_URL, json=VALID_REQUEST)

    assert response.status_code == 502
    assert response.json()["error"]["code"] == "LLM_CALL_FAILED"


def test_output_schema_matches_pydantic_model():
    from app.report_schemas import REPORT_OUTPUT_SCHEMA, EvidenceScore, EvidenceSection, LLMReportOutput

    section = REPORT_OUTPUT_SCHEMA["properties"]["evidenceScores"]["items"]
    score = section["properties"]["scores"]["items"]
    assert set(REPORT_OUTPUT_SCHEMA["required"]) == set(LLMReportOutput.model_fields)
    assert set(section["required"]) == set(EvidenceSection.model_fields)
    assert set(score["required"]) == set(EvidenceScore.model_fields)
