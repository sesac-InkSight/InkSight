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
from tests.report_prompt_pin import pin_app_report_prompt, pin_legacy_report_defaults
from tests.report_profiles import PROFILE_NAMES, make_profile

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
                            "name": "affect.FC:CF+C",
                            "value": "2:1"
                        }
                    ]
                }
            ]
        }
        """


# 공통 API 계약 시험에 붙인다: 이전 기본값(v7 + gpt-4.1-mini)과 현재 기본값에서 각각 확인한다.
both_profiles = pytest.mark.parametrize("fake", PROFILE_NAMES, indirect=True)


@pytest.fixture
def fake(request, monkeypatch):
    """표시가 없는 시험은 v7 시절 평면 요약표·근거 규칙을 보므로 v7 + gpt-4.1-mini로 고정한다."""
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    profile = make_profile(getattr(request, "param", "v7"), monkeypatch,
                           VALID_REQUEST["summary"], {"affect.FC:CF+C": "2:1"})
    client = FakeClient(report_settings(backoff=0.0))
    client.script = [GOOD_OUTPUT if profile.name == "v7" else profile.output(section="정동")]
    client.profile = profile
    client.valid_request = {"examId": VALID_REQUEST["examId"], "summary": profile.summary}
    return client


@pytest.fixture
def client(fake):
    return TestClient(create_app(report_settings(backoff=0.0), fake))


@both_profiles
def test_health_ok(client):
    response = client.get("/health")

    assert response.status_code == 200
    assert response.json()["status"] == "ok"


@both_profiles
def test_draft_valid_request_returns_200(client, fake):
    response = client.post(DRAFT_URL, json=fake.valid_request)

    assert response.status_code == 200


@both_profiles
def test_draft_returns_ai_fields_and_values(client, fake):
    response = client.post(DRAFT_URL, json=fake.valid_request)
    body = response.json()

    assert set(body.keys()) == {"content", "evidenceScores", "model", "promptVersion", "usage"}
    assert body["content"] == fake.profile.body("테스트용 AI 보고서입니다.")
    assert body["evidenceScores"] == [
        {
            "section": "정동",
            "scores": [
                {"name": name, "value": value}
                for name, value in fake.profile.evidence.items()
            ]
        }
    ]
    assert (body["model"], body["promptVersion"]) == {
        "v7": ("gpt-4.1-mini", "v7"),
        "default": ("gpt-6.1-terra", "v16"),
    }[fake.profile.name]


@both_profiles
def test_draft_exam_id_zero_returns_422(client, fake):
    payload = {**fake.valid_request, "examId": 0}

    response = client.post(DRAFT_URL, json=payload)

    assert response.status_code == 422
    assert any(err["loc"] == ["body", "examId"] for err in response.json()["detail"])


@both_profiles
def test_draft_empty_summary_returns_422(client, fake):
    payload = {**fake.valid_request, "summary": {}}

    response = client.post(DRAFT_URL, json=payload)

    assert response.status_code == 422
    assert response.json() == {
        "error": {
            "code": "INVALID_SUMMARY",
            "message": "유효하지 않은 요약표입니다."
        }
    }


@both_profiles
def test_draft_missing_exam_id_returns_422(client, fake):
    payload = {"summary": fake.valid_request["summary"]}

    response = client.post(DRAFT_URL, json=payload)

    assert response.status_code == 422
    errors = response.json()["detail"]
    assert any(err["loc"] == ["body", "examId"] and err["type"] == "missing" for err in errors)


@both_profiles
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


@both_profiles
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


@both_profiles
def test_draft_invalid_json_returns_502(client, fake):
    fake.script = ["잘못된 JSON 응답"]

    response = client.post(DRAFT_URL, json=fake.valid_request)

    assert response.status_code == 502
    assert response.json() == {
        "error": {
            "code": "OUTPUT_CHECK_FAILED",
            "message": "AI 보고서 응답이 올바른 JSON 형식이 아닙니다."
        }
    }


@both_profiles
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

    response = client.post(DRAFT_URL, json=fake.valid_request)

    assert response.status_code == 502
    assert response.json() == {
        "error": {
            "code": "OUTPUT_CHECK_FAILED",
            "message": "AI 보고서 응답의 데이터 구조가 올바르지 않습니다."
        }
    }


@both_profiles
@pytest.mark.parametrize(
    "empty_content",
    ["", "   ", "\n\n"],
)
def test_draft_empty_content_returns_502(
    client, fake, empty_content
):
    fake.script = [json.dumps({
        "content": empty_content,
        "evidenceScores": [
    {
        "section": "정동",
        "scores": [
            {
                "name": "affect.FC:CF+C",
                "value": "2:1"
            }
        ]
    }
],
    })]

    response = client.post(DRAFT_URL, json=fake.valid_request)

    assert response.status_code == 502
    assert response.json() == {
        "error": {
            "code": "OUTPUT_CHECK_FAILED",
            "message": "AI 보고서 본문이 비어 있습니다."
        }
    }


@both_profiles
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

    response = client.post(DRAFT_URL, json=fake.valid_request)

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


def evidence_output(name, value):
    """근거 점수 하나를 담은 가짜 LLM 응답."""
    return json.dumps({
        "content": "테스트용 AI 보고서입니다.",
        "evidenceScores": [
            {"section": "근거", "scores": [{"name": name, "value": value}]},
        ],
    }, ensure_ascii=False)


@pytest.mark.parametrize(
    "name, value",
    [
        ("affect.FC:CF+C", "2:1"),
        ("core.EB", "3:2"),
    ],
)
def test_draft_accepts_evidence_from_summary(client, fake, name, value):
    # 요약표에 있는 지표를 전체 경로와 원래 값 그대로 쓰면 통과한다
    fake.script = [evidence_output(name, value)]

    response = client.post(DRAFT_URL, json=VALID_REQUEST)

    assert response.status_code == 200, response.text
    assert response.json()["evidenceScores"] == [
        {"section": "근거", "scores": [{"name": name, "value": value}]},
    ]


@pytest.mark.parametrize(
    "name, value, message",
    [
        # 전체 경로가 아닌 하위 지표 이름만 쓴 경우
        ("FC:CF+C", "2:1", "AI 보고서에 요약표에 존재하지 않는 지표가 포함되어 있습니다."),
        # 요약표에 없는 지표
        ("core.Afr", "0.5", "AI 보고서에 요약표에 존재하지 않는 지표가 포함되어 있습니다."),
        # 값이 다른 경우
        ("core.EB", "2:3", "AI 보고서의 근거 점수가 요약표 원본과 일치하지 않습니다."),
        # 값은 같아 보여도 자료형이 다른 경우(문자열 → 숫자)
        ("core.R", "20", "AI 보고서의 근거 점수가 요약표 원본과 일치하지 않습니다."),
    ],
)
def test_draft_rejects_evidence_not_in_summary(client, fake, name, value, message):
    fake.script = [evidence_output(name, value)]
    request = {**VALID_REQUEST, "summary": {**VALID_REQUEST["summary"], "core": {"EB": "3:2", "R": 20}}}

    response = client.post(DRAFT_URL, json=request)

    assert response.status_code == 502
    assert response.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": message}}


# ---- 실제 백엔드 구조의 요약표(v4 프롬프트 규칙) ----
# backend StructuralSummaryCalculator + IndexEvaluator가 만드는 요약표와 키·자료형이 같은 가상 데이터.
# - 최상위: 평평한 지표. 값은 정수·실수·문자열("3:2", "-", "0", "+1", "N/A", "4 (해당)")
# - "상단부": 반응영역·발달질·형태질(2단 중첩)·혼합반응(문자열 목록)·쌍반응·반응내용·특수점수
# - 임상심리사 수정값(overrides)은 프런트가 보낸 JSON 자료형 그대로 들어올 수 있어 참거짓·null도 넣는다
# 실제 내담자 값이 아니다.
BACKEND_SUMMARY = {
    "R": 18,
    "L": 0.64,
    "EB": "3:2.5",
    "EA": "5.5",
    "EBPer": "N/A",
    "eb": "4:3",
    "es": 7,
    "D": "0",
    "Adj es": 6,
    "Adj D": "-",
    "SumC'": 1,
    "a:p": "4:3",
    "2AB+Art+Ay": 2,
    "WSum6": 10,
    "M-": 0,
    "FC:CF+C": "2:1",
    "Pure C": 0,
    "SumC':WSumC": "1:2.5",
    "Afr": 0.5,
    "XA%": 0.83,
    "X-%": 0.17,
    "Zd": "+1.5",
    "Zest": "-",
    "W:D:Dd": "6:10:2",
    "3r+(2)/R": 0.33,
    "H:(H)+Hd+(Hd)": "2:3",
    "Isol Index": "-",
    "CDI": "4 (해당)",
    "S-CON": 5,
    "HVI": "해당 없음",
    "상단부": {
        "반응영역": {"Zf": 10, "ZSum": "31.5", "Zest": "-", "W": 6, "D": 10, "W+D": 16, "Dd": 2, "S": 2},
        "발달질": {"+": 4, "o": 13, "v/+": 0, "v": 1},
        "형태질": {
            "FQx": {"+": 0, "o": 9, "u": 6, "-": 3, "none": 0},
            "W+D": {"+": 0, "o": 9, "u": 5, "-": 2, "none": 0},
        },
        "혼합반응": ["M.CF", "FM.FC'"],
        "쌍반응": 5,
        "반응내용": {"H": 2, "(H)": 1, "Hd": 1, "(Hd)": 1},
        "특수점수": {"DV1": 1, "INCOM1": 0, "COP": 1},
    },
    # overrides로 들어올 수 있는 자료형
    "임상가 확인": True,
    "비고 점수": None,
}

BACKEND_REQUEST = {"examId": 34, "summary": BACKEND_SUMMARY}

EXISTS = "AI 보고서에 요약표에 존재하지 않는 지표가 포함되어 있습니다."
MISMATCH = "AI 보고서의 근거 점수가 요약표 원본과 일치하지 않습니다."


@pytest.mark.parametrize(
    "name, value",
    [
        # 평평한 지표: 원본 이름과 원본 값 그대로
        ("R", 18),
        ("L", 0.64),
        ("EB", "3:2.5"),
        ("EA", "5.5"),
        ("D", "0"),
        ("Adj D", "-"),
        ("EBPer", "N/A"),
        ("Zd", "+1.5"),
        ("CDI", "4 (해당)"),
        ("S-CON", 5),
        ("HVI", "해당 없음"),
        ("임상가 확인", True),
        # ("비고 점수", None)은 v7부터 정책이 갈려 test_backend_summary_null_indicator_by_version으로 옮김
        # 특수문자·공백이 들어간 지표 이름
        ("FC:CF+C", "2:1"),
        ("SumC'", 1),
        ("SumC':WSumC", "1:2.5"),
        ("2AB+Art+Ay", 2),
        ("M-", 0),
        ("X-%", 0.17),
        ("XA%", 0.83),
        ("3r+(2)/R", 0.33),
        ("H:(H)+Hd+(Hd)", "2:3"),
        ("Pure C", 0),
        ("Isol Index", "-"),
        # 중첩 지표: 실제 상위 항목을 마침표로 연결
        ("상단부.반응영역.W+D", 16),
        ("상단부.반응영역.ZSum", "31.5"),
        ("상단부.반응영역.Zest", "-"),
        ("상단부.발달질.v/+", 0),
        ("상단부.형태질.FQx.-", 3),
        ("상단부.형태질.W+D.none", 0),
        ("상단부.쌍반응", 5),
        ("상단부.반응내용.(Hd)", 1),
    ],
)
def test_backend_summary_accepts_original_names_and_values(client, fake, name, value):
    fake.script = [evidence_output(name, value)]

    response = client.post(DRAFT_URL, json=BACKEND_REQUEST)

    assert response.status_code == 200, response.text
    score = response.json()["evidenceScores"][0]["scores"][0]
    assert score == {"name": name, "value": value}
    # 응답에서도 자료형이 바뀌지 않는다
    assert type(score["value"]) is type(value)


@pytest.mark.parametrize(
    "name, value",
    [
        # 원본에 없는 접두어 추가
        ("affect.FC:CF+C", "2:1"),
        ("정동.FC:CF+C", "2:1"),
        ("core.R", 18),
        ("summary.EB", "3:2.5"),
        ("상단부.R", 18),
        # 중첩 지표의 상위 항목을 빼거나 바꿈
        ("반응영역.W+D", 16),
        ("W+D", 16),
        ("상단부.형태질.-", 3),
        ("상단부.Location.W+D", 16),
        # 특수문자·대소문자·공백 변경
        ("FC:CF + C", "2:1"),
        ("FC:CF+C ", "2:1"),
        ("fc:cf+c", "2:1"),
        ("AdjD", "-"),
        ("Adj_D", "-"),
        ("SumC", 1),
        ("SumC’", 1),
        ("X-", 0.17),
        ("3r+2/R", 0.33),
        ("H:(H)+Hd+Hd", "2:3"),
        ("PureC", 0),
        ("s-con", 5),
        # 목록 값과 객체 자체는 근거 지표가 아니다
        ("상단부.혼합반응", ["M.CF", "FM.FC'"]),
        ("상단부.혼합반응", "M.CF"),
        ("상단부.반응영역", 16),
    ],
)
def test_backend_summary_rejects_changed_names(client, fake, name, value):
    fake.script = [evidence_output(name, value)]

    response = client.post(DRAFT_URL, json=BACKEND_REQUEST)

    assert response.status_code == 502
    assert response.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": EXISTS}}


@pytest.mark.parametrize(
    "name, value",
    [
        # 숫자 → 문자열
        ("R", "18"),
        ("L", "0.64"),
        ("SumC'", "1"),
        ("상단부.반응영역.W+D", "16"),
        ("상단부.형태질.FQx.-", "3"),
        # 문자열 → 숫자
        ("D", 0),
        ("EA", 5.5),
        ("상단부.반응영역.ZSum", 31.5),
        ("Zd", 1.5),
        # 문자열 "-" → null·0·빈 문자열
        ("Adj D", None),
        ("Adj D", 0),
        ("상단부.반응영역.Zest", ""),
        # 참거짓·null 바꿈
        ("임상가 확인", "true"),
        ("임상가 확인", 1),
        # ("비고 점수", "null")·("비고 점수", 0)은 test_backend_summary_null_indicator_by_version으로 옮김
        ("M-", False),
        # 값 자체를 바꿈(반올림·부호·설명 추가)
        ("L", 0.6),
        ("Zd", "1.5"),
        ("CDI", 4),
        ("CDI", "4"),
        ("EB", "3:2.50"),
    ],
)
def test_backend_summary_rejects_converted_values(client, fake, name, value):
    fake.script = [evidence_output(name, value)]

    response = client.post(DRAFT_URL, json=BACKEND_REQUEST)

    assert response.status_code == 502
    assert response.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": MISMATCH}}


# 요약표 값이 null인 지표("비고 점수")는 v7부터 근거 허용 목록에서 빠진다(운영 정책 변경).
# 위 두 목록에 있던 기존 검증 3건은 v6 앱에서 원래 기대값 그대로 확인하고,
# v7 앱에서는 허용 목록에 없는 지표이므로 EXISTS로 거부되는지 확인한다.
@pytest.mark.parametrize("version", [6, 7], ids=lambda v: f"v{v}")
@pytest.mark.parametrize(
    "value, v6_message",
    [
        (None, None),          # v6: 원본 그대로 통과(기존 accepts 목록)
        ("null", MISMATCH),    # v6: 자료형 변환 거부(기존 rejects 목록)
        (0, MISMATCH),
    ],
    ids=["null", "null-str", "zero"],
)
def test_backend_summary_null_indicator_by_version(monkeypatch, fake, version, value, v6_message):
    pin_app_report_prompt(monkeypatch, version)
    http = TestClient(create_app(report_settings(backoff=0.0), fake))
    fake.script = [evidence_output("비고 점수", value)]

    response = http.post(DRAFT_URL, json=BACKEND_REQUEST)

    assert response.json().get("promptVersion", f"v{version}") == f"v{version}"
    expected = v6_message if version == 6 else EXISTS
    if expected is None:
        assert response.status_code == 200, response.text
        score = response.json()["evidenceScores"][0]["scores"][0]
        assert score == {"name": "비고 점수", "value": None}
    else:
        assert response.status_code == 502
        assert response.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": expected}}
    assert fake.calls == 1


def test_backend_summary_number_int_and_float_are_same_json_number(client, fake):
    # JSON에서 18과 18.0은 같은 숫자다(same_score_value 기존 규칙). 문자열 "18"만 막는다
    fake.script = [evidence_output("R", 18.0)]

    response = client.post(DRAFT_URL, json=BACKEND_REQUEST)

    assert response.status_code == 200, response.text


def test_backend_summary_mixed_sections(client, fake):
    # 평평한 지표와 중첩 지표를 여러 영역에 섞어 써도 원본 그대로면 통과한다
    output = {
        "content": "테스트용 AI 보고서입니다.",
        "evidenceScores": [
            {"section": "통제", "scores": [{"name": "D", "value": "0"}, {"name": "Adj D", "value": "-"}]},
            {"section": "정동", "scores": [{"name": "FC:CF+C", "value": "2:1"}, {"name": "Afr", "value": 0.5}]},
            {"section": "처리", "scores": [{"name": "상단부.반응영역.Zf", "value": 10}, {"name": "Zest", "value": "-"}]},
        ],
    }
    fake.script = [json.dumps(output, ensure_ascii=False)]

    response = client.post(DRAFT_URL, json=BACKEND_REQUEST)

    assert response.status_code == 200, response.text
    assert response.json()["evidenceScores"] == output["evidenceScores"]
    assert response.json()["promptVersion"] == "v7"


def test_backend_summary_sent_to_llm_with_original_types(client, fake):
    # 사용자 프롬프트에 요약표가 자료형 그대로(JSON) 들어가야 모델이 따라 쓸 수 있다
    client.post(DRAFT_URL, json=BACKEND_REQUEST)

    assert '"D": "0"' in fake.last_user
    assert '"R": 18' in fake.last_user
    assert '"Adj D": "-"' in fake.last_user
    assert '"임상가 확인": true' in fake.last_user
    assert '"비고 점수": null' in fake.last_user
    assert '"SumC\'": 1' in fake.last_user


def test_fake_report_provider_with_backend_summary(monkeypatch):
    # API 키 없는 가짜 보고서 LLM도 실제 구조의 요약표로 통과한다(유료 API 호출 없음)
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    pin_legacy_report_defaults(monkeypatch)  # 첫 지표 하나를 근거로 돌려주는 것은 v1~v10용 가짜 LLM 동작이다
    http = TestClient(create_app(report_settings(provider="fake", backoff=0.0)))

    response = http.post(DRAFT_URL, json=BACKEND_REQUEST)

    assert response.status_code == 200, response.text
    assert response.json()["evidenceScores"][0]["scores"] == [{"name": "R", "value": 18}]
