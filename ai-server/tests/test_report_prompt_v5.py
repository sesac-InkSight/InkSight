"""보고서 프롬프트 v5 시험.

PR #31 첫 실제 API 응답(프롬프트 v4)이 중첩 지표를 section="상단부.반응영역" + name="Zf"처럼
나눠 써서 근거 점수 검사에 걸렸다. v5는 전체 경로를 name 하나에 쓰게 하고,
해석 기준이 없는 지표를 임의로 해석하지 말라는 지침을 더했다.

주의: 여기서 프롬프트 문구를 보는 시험은 "지침이 프롬프트에 들어 있는지"만 확인한다.
실제 모델이 그 지침을 지키는지는 이 시험으로 알 수 없다(실제 API 호출 없음).
"""
import json
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app.config import ROOT
from app.llm import FakeClient
from app.report import (
    FakeReportClient,
    ReportError,
    flatten_summary,
    report_settings,
    validate_evidence_scores,
)
from app.report_main import create_app
from app.report_prompts import (
    PROMPT_VERSION,
    REPORT_PROMPT_VERSION,
    build_user_prompt,
    load_report_prompt,
)
from app.report_schemas import REPORT_OUTPUT_SCHEMA, LLMReportOutput
from tests.report_profiles import PROFILE_NAMES, make_profile
from tests.report_prompt_pin import pin_legacy_report_defaults
from tests.test_report import BACKEND_REQUEST, BACKEND_SUMMARY, DRAFT_URL, EXISTS, MISMATCH

PROMPTS = ROOT / "prompts"
V5 = load_report_prompt(PROMPTS, 5).text
V5_FINGERPRINT = "7477b93c0e48"
LIVE = Path(__file__).parent / "data" / "pr31_live_response_v4.json"


def json_blocks(text: str) -> list:
    """프롬프트 안에서 줄 맨 앞 '{'로 시작하는 JSON 덩어리를 모두 읽는다(못 읽으면 예외)."""
    decoder = json.JSONDecoder()
    blocks, i = [], 0
    while True:
        i = text.find("\n{", i)
        if i < 0:
            return blocks
        obj, end = decoder.raw_decode(text, i + 1)
        blocks.append(obj)
        i = end


def inline_example(label: str):
    """'잘못된 예:' / '올바른 예:' 줄 다음의 한 줄 JSON."""
    line = V5.split(label, 1)[1].strip().splitlines()[0].strip()
    return json.loads(line)


V5_BLOCKS = json_blocks(V5)
EXAMPLE_SUMMARY, EXAMPLE_OUTPUT = V5_BLOCKS


@pytest.fixture
def fake(monkeypatch):
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    pin_legacy_report_defaults(monkeypatch)  # 평면 요약표의 근거 이름·값 규칙은 v7 + gpt-4.1-mini에서 확인한다
    return FakeClient(report_settings(backoff=0.0), script=[])


@pytest.fixture
def client(fake):
    return TestClient(create_app(report_settings(backoff=0.0), fake))


def post_output(client, fake, output, request=BACKEND_REQUEST):
    fake.script = [output if isinstance(output, str) else json.dumps(output, ensure_ascii=False)]
    return client.post(DRAFT_URL, json=request)


# ---- 1. 기본 버전 v5 로딩과 fingerprint ----

def test_v5_loads_explicitly_with_fingerprint_while_default_is_v16():
    # v6 이후 기본 버전은 v5가 아니다(현재 기본 v16). v5는 버전을 명시해 불러온다
    assert REPORT_PROMPT_VERSION == 16 and PROMPT_VERSION == "v16"
    prompt = load_report_prompt(PROMPTS, 5)
    assert prompt.version == 5 and prompt.label == "v5"
    assert prompt.fingerprint == V5_FINGERPRINT
    assert prompt.text == V5


@pytest.mark.parametrize("name", PROFILE_NAMES)
def test_draft_response_reports_app_version(monkeypatch, name):
    """v7로 고정한 앱은 v7, 고정하지 않은 앱은 현재 기본 버전(v16)을 응답에 적는다."""
    for env in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(env, raising=False)
    profile = make_profile(name, monkeypatch, BACKEND_SUMMARY, {"R": 18})
    fake = FakeClient(report_settings(backoff=0.0), script=[])
    client = TestClient(create_app(report_settings(backoff=0.0), fake))
    r = post_output(client, fake, profile.output(content="초안", section="기본 지표"),
                    {"examId": 34, "summary": profile.summary})
    assert r.status_code == 200, r.text
    assert r.json()["promptVersion"] == {"v7": "v7", "default": "v16"}[name]


# ---- 2. v1~v4 명시적 로딩과 보존 ----

@pytest.mark.parametrize(
    "version, fingerprint",
    [(1, "219b7afc451f"), (2, "2d14e8800af7"), (3, "48659303843e"), (4, "4d98f9c908b7")],
)
def test_old_versions_load_explicitly_and_unchanged(version, fingerprint):
    prompt = load_report_prompt(PROMPTS, version)
    assert prompt.version == version and prompt.label == f"v{version}"
    assert prompt.fingerprint == fingerprint
    assert prompt.fingerprint != V5_FINGERPRINT


def test_v5_is_a_new_file_not_overwritten_v4():
    v4 = load_report_prompt(PROMPTS, 4).text
    assert '"value": <지표 값>' in v4 and '"value": <지표 값>' not in V5
    assert "[해석 안전 원칙]" not in v4 and "[해석 안전 원칙]" in V5


def test_v5_keeps_prohibitions_and_ending():
    for line in ("정신질환의 진단명을 부여하지 않습니다.", "단정적인 해석을 하지 않습니다.",
                 "근거 없는 임상적 판단을 하지 않습니다.", "검사 대상자는 '내담자'로 표현합니다."):
        assert line in V5
    assert V5.endswith("생성된 보고서는 임상심리사의 검토를 위한 초안입니다.")


def test_prompt_files_end_with_newline():
    # 모든 버전 파일(v1~v5)은 마지막 줄바꿈이 있어야 한다. strip() 때문에 fingerprint에는 영향이 없다.
    files = sorted(PROMPTS.glob("report-v*.md"))
    assert {f"report-v{v}.md" for v in range(1, 6)} <= {p.name for p in files}
    missing = [p.name for p in files if not p.read_bytes().endswith(b"\n")]
    assert missing == [], missing


# ---- 3. v5 JSON 예시가 읽히고, 스키마·검증기를 통과하는지 ----

def test_v5_json_examples_parse():
    assert len(V5_BLOCKS) == 2
    assert set(EXAMPLE_OUTPUT) == {"content", "evidenceScores"}
    assert EXAMPLE_SUMMARY["상단부"]["반응영역"]["Zf"] == 10
    # 한 줄 예시 두 개도 JSON으로 읽힌다
    assert inline_example("잘못된 예:")["section"] == "상단부.반응영역"
    assert inline_example("올바른 예:")["scores"][0]["name"] == "상단부.반응영역.Zf"


def test_v5_output_example_matches_schema_and_validator():
    # 건너뛰지 않는다: jsonschema가 없으면 skip이 아니라 실패로 드러나게 한다.
    # 공통 requirements.txt에는 없으므로 시험 환경에 따로 설치되어 있어야 한다.
    try:
        import jsonschema
    except ModuleNotFoundError:
        pytest.fail("jsonschema가 없어 v5 출력 예시의 스키마 검증을 할 수 없음: 시험 환경에 jsonschema 설치 필요")
    jsonschema.validate(EXAMPLE_OUTPUT, REPORT_OUTPUT_SCHEMA)
    output = LLMReportOutput.model_validate(EXAMPLE_OUTPUT)
    # 예시 출력은 예시 요약표에 대해 검증기를 그대로 통과해야 한다(이름·값·자료형)
    validate_evidence_scores(output, EXAMPLE_SUMMARY)


def test_v5_inline_wrong_example_is_rejected_and_right_one_passes():
    wrong = LLMReportOutput.model_validate({"content": "x", "evidenceScores": [inline_example("잘못된 예:")]})
    right = LLMReportOutput.model_validate({"content": "x", "evidenceScores": [inline_example("올바른 예:")]})
    with pytest.raises(ReportError) as e:
        validate_evidence_scores(wrong, EXAMPLE_SUMMARY)
    assert e.value.code == "OUTPUT_CHECK_FAILED" and e.value.message == EXISTS
    validate_evidence_scores(right, EXAMPLE_SUMMARY)


def test_v5_example_names_all_exist_in_example_summary():
    available = flatten_summary(EXAMPLE_SUMMARY)
    names = [s["name"] for sec in EXAMPLE_OUTPUT["evidenceScores"] for s in sec["scores"]]
    assert names and all(n in available for n in names)
    # section은 표시용 이름이다: 경로처럼 마침표를 쓰지 않는다
    assert all("." not in sec["section"] for sec in EXAMPLE_OUTPUT["evidenceScores"])


# ---- 4. 중첩 지표 전체 경로 규칙(문구) ----

def test_v5_full_path_rule_text():
    assert "지표의 전체 경로는 반드시 name 하나에 작성합니다." in V5
    assert "section과 name에 경로를 나누어 작성하지 않습니다." in V5
    assert "section은 표시용 이름이며 지표의 전체 경로를" in V5
    assert '예: "상단부.반응영역.Zf"' in V5
    assert '예: "상단부.형태질.FQx.+"' in V5
    assert "요약표에 없는 상위 항목이나 접두어를 덧붙이지 않습니다." in V5
    assert "모든 name이 실제 요약표의" in V5


# ---- 5. section/name에 경로를 나눈 응답 거부, 전체 경로 응답 통과 ----

@pytest.mark.parametrize(
    "section, name, value",
    [
        ("상단부.반응영역", "Zf", 10),
        ("상단부.반응영역", "W+D", 16),
        ("상단부.형태질.FQx", "-", 3),
        ("상단부.형태질.W+D", "o", 9),
        ("상단부.발달질", "+", 4),
        ("상단부.반응내용", "(Hd)", 1),
        ("상단부", "반응영역.Zf", 10),
        ("상단부.특수점수", "COP", 1),
    ],
)
def test_split_path_between_section_and_name_is_rejected(client, fake, section, name, value):
    r = post_output(client, fake, {"content": "초안", "evidenceScores": [
        {"section": section, "scores": [{"name": name, "value": value}]}]})
    assert r.status_code == 502
    assert r.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": EXISTS}}


@pytest.mark.parametrize(
    "section, name, value",
    [
        ("반응영역", "상단부.반응영역.Zf", 10),
        ("반응영역", "상단부.반응영역.W+D", 16),
        ("형태질", "상단부.형태질.FQx.-", 3),
        ("형태질", "상단부.형태질.W+D.o", 9),
        ("발달질", "상단부.발달질.+", 4),
        ("반응내용", "상단부.반응내용.(Hd)", 1),
        ("특수점수", "상단부.특수점수.COP", 1),
        # section이 경로처럼 생겨도 name이 전체 경로면 통과한다(section은 검증 대상이 아님)
        ("상단부.반응영역", "상단부.반응영역.Zf", 10),
    ],
)
def test_full_path_in_name_passes(client, fake, section, name, value):
    r = post_output(client, fake, {"content": "초안", "evidenceScores": [
        {"section": section, "scores": [{"name": name, "value": value}]}]})
    assert r.status_code == 200, r.text
    assert r.json()["evidenceScores"][0]["scores"][0] == {"name": name, "value": value}


# ---- 6. 값·자료형 검증 유지 ----

@pytest.mark.parametrize(
    "name, value",
    [
        ("상단부.반응영역.Zf", "10"),
        ("상단부.반응영역.Zf", 11),
        ("상단부.반응영역.ZSum", 31.5),
        ("상단부.형태질.FQx.-", "3"),
        ("상단부.발달질.v", True),
        ("상단부.반응내용.(Hd)", None),
        ("R", "18"),
        ("FC:CF+C", "2 : 1"),
    ],
)
def test_full_path_with_wrong_value_or_type_still_rejected(client, fake, name, value):
    r = post_output(client, fake, {"content": "초안", "evidenceScores": [
        {"section": "영역", "scores": [{"name": name, "value": value}]}]})
    assert r.status_code == 502
    assert r.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": MISMATCH}}


def test_v5_value_type_rules_text():
    assert "value에는 요약표의 값을 자료형까지 그대로 옮깁니다." in V5
    assert "숫자를 문자열로, 문자열을 숫자로 바꾸지 않습니다." in V5
    assert "모든 value가 실제 요약표의 값 및 자료형과" in V5


# ---- 7. 해석 기준 없는 지표의 임의 해석 금지 지침(문구) ----

def test_v5_interpretation_safety_text():
    assert "지표의 이름, 기호, 약어만으로 임상적 의미를 추측하지 않습니다." in V5
    assert "해석 기준이 제공되지 않은 지표는 관찰된 점수와" in V5
    assert "지표의 정의나 해석 기준을 임의로 생성하지 않습니다." in V5
    assert "입력에 없는 점수, 규준, 임계값을 사용하지 않습니다." in V5
    # 첫 실제 응답의 오해석(+를 '긍정적', v를 '부정적')을 막는 규칙
    assert "+, -, o, u, v 등의 기호를 일반적인 긍정," in V5
    assert "임상심리사의 추가 검토가 필요함을 명시합니다." in V5


def test_user_prompt_interpretation_and_evidence_guidance():
    user = build_user_prompt("{}", "{}")
    assert "[해석 기준 제공 상태]" in user
    assert "현재 별도로 제공된 검증된 임상적 해석 기준은 없습니다." in user
    assert "지표의 의미나 임상적 판단 기준을 임의로 추측하지 마세요." in user
    assert "임상심리사의 추가 검토가 필요함을 명시하세요." in user
    assert "[근거 점수 작성 지침]" in user
    # v6에서 문구가 바뀜: 허용 목록의 키를 전체 경로 그대로 쓰게 한다
    assert "name에는 사용 가능한 근거 지표 목록의 키를\n전체 경로 그대로 작성하세요." in user
    assert "section과 name에 지표 경로를 나누어 작성하지 마세요." in user


# ---- 8. 사용자 프롬프트의 요약표 전달 유지(FakeReportClient 호환) ----

def test_user_prompt_still_carries_summary_first():
    summary_json = json.dumps(BACKEND_SUMMARY, ensure_ascii=False, indent=2)
    allowed_json = json.dumps(flatten_summary(BACKEND_SUMMARY), ensure_ascii=False, indent=2)
    user = build_user_prompt(summary_json, allowed_json)
    assert summary_json in user
    _, marker, rest = user.partition("[구조적 요약표]\n")
    assert marker
    decoded, _ = json.JSONDecoder().raw_decode(rest.lstrip())
    assert decoded == BACKEND_SUMMARY
    # 요약표가 새 지침 앞에 온다
    assert user.index("[구조적 요약표]") < user.index(summary_json) < user.index("[해석 기준 제공 상태]")


def test_fake_report_client_parses_default_user_prompt(monkeypatch):
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    pin_legacy_report_defaults(monkeypatch)
    s = report_settings(provider="fake", backoff=0.0)
    fake = FakeReportClient(s)
    http = TestClient(create_app(s, fake))
    r = http.post(DRAFT_URL, json=BACKEND_REQUEST)
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["promptVersion"] == "v7"
    # 요약표 첫 지표를 근거로 돌려준다 = 요약표를 제대로 읽었다
    assert body["evidenceScores"][0]["scores"][0] == {"name": "R", "value": 18}
    assert fake.calls == 1 and "[근거 점수 작성 지침]" in fake.last_user


def test_fake_report_client_with_summary_value_that_looks_like_heading(monkeypatch):
    # 요약표 값에 새 지침 제목과 같은 글자가 있어도 raw_decode가 JSON 끝에서 멈춘다
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    pin_legacy_report_defaults(monkeypatch)
    s = report_settings(provider="fake", backoff=0.0)
    http = TestClient(create_app(s, FakeReportClient(s)))
    req = {"examId": 1, "summary": {"비고": "[해석 기준 제공 상태]\n[근거 점수 작성 지침]", "R": 3}}
    r = http.post(DRAFT_URL, json=req)
    assert r.status_code == 200, r.text
    assert r.json()["evidenceScores"][0]["scores"][0]["name"] == "비고"


# ---- 9. 첫 실제 API 응답 재사용(호출 없음, 저장된 응답 문자열) ----

LIVE_DATA = json.loads(LIVE.read_text(encoding="utf-8"))


def test_live_v4_response_is_still_rejected(client, fake):
    assert LIVE_DATA["prompt_fingerprint"] == "4d98f9c908b7"
    r = post_output(client, fake, LIVE_DATA["output_text"])
    assert r.status_code == 502
    assert r.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": EXISTS}}


def test_live_v4_evidence_score_check_fails_only_by_split_path():
    """근거 점수(evidenceScores) 검사에 한정한 시험.

    경로를 name으로 합치면 25개 전부 이름·값·자료형이 맞는다 = 근거 점수 검사 실패 원인은 경로 분리뿐.
    본문(content)의 임상적 해석 오류(지표 뜻 오해석 등)는 이 시험이 보지 않으며, 해결됐다는 뜻이 아니다.
    """
    out = json.loads(LIVE_DATA["output_text"])
    available = flatten_summary(BACKEND_SUMMARY)
    total = split = 0
    for sec in out["evidenceScores"]:
        nested = sec["section"].startswith("상단부")
        for s in sec["scores"]:
            total += 1
            if nested:
                split += 1
                assert s["name"] not in available or sec["section"] == "기본 지표"
                s["name"] = f'{sec["section"]}.{s["name"]}'
    assert (total, split) == (25, 20)
    validate_evidence_scores(LLMReportOutput.model_validate(out), BACKEND_SUMMARY)


def test_live_v4_response_matches_v5_wrong_example_shape():
    # v5가 '잘못된 예'로 든 형태가 실제 응답과 같은 형태다(section에 경로, name에 끝 이름)
    out = json.loads(LIVE_DATA["output_text"])
    wrong = inline_example("잘못된 예:")
    live_sec = next(s for s in out["evidenceScores"] if s["section"] == wrong["section"])
    assert {"name": "Zf", "value": 10} in live_sec["scores"]
    assert wrong["scores"] == [{"name": "Zf", "value": 10}]
