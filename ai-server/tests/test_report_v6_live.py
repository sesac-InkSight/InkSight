"""report-v6 실제 OpenAI 성공 응답 회귀 시험(무료).

2026-12-17 report-v6로 실제 OpenAI(gpt-4.1-mini)를 1회 호출해 받은 성공 응답을
tests/data/pr31_live_response_v6.json에 보존했다. 이 파일은 그 응답을 가짜 LLM(FakeClient)과
가짜 OpenAI SDK 응답으로 다시 흘려보내기만 한다. 실제 API는 부르지 않는다.

확인하는 것:
- HTTP 200, 응답 본문이 실제 호출 때와 똑같은지
- 근거 점수 38개 전부 요약표 경로·값·자료형 일치, 배열 항목(상단부.혼합반응) 원소 제외
- 보고서 기본 최대 출력 토큰이 실제로 4096인지(상수·설정·SDK 호출 인자)
- 보존 파일에 API 키·응답 ID·요청 메타데이터가 없는지

주의: 본문(content)의 임상적 해석 품질은 보지 않는다.
"""
import asyncio
import json
import os
import re
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
from fastapi.testclient import TestClient

import app.report as report
from app.config import ROOT, load_settings
from app.llm import FakeClient
from app.main import create_app as create_team_app
from app.report import (
    REPORT_MAX_TOKENS,
    flatten_summary,
    generate_report_draft,
    report_settings,
    validate_evidence_scores,
)
from app.report_main import create_app
from app.report_prompts import PROMPT_VERSION, load_report_prompt
from app.report_schemas import REPORT_OUTPUT_SCHEMA, LLMReportOutput, ReportDraftRequest
from tests.report_prompt_pin import LEGACY_REPORT_MODEL, assert_v6_user_message, pin_app_report_prompt
from tests.test_report import BACKEND_REQUEST, BACKEND_SUMMARY, DRAFT_URL

DATA = Path(__file__).parent / "data" / "pr31_live_response_v6.json"
LIVE_V6 = json.loads(DATA.read_text(encoding="utf-8"))
LIVE_TEXT = DATA.read_text(encoding="utf-8")
PROMPTS = ROOT / "prompts"
V6_FINGERPRINT = "4d6565816faa"

EXPECTED_TOTAL = 38
EXPECTED_SECTIONS = [("기본 지표", 9), ("반응영역", 7), ("발달질", 4), ("형태질 FQx", 5),
                     ("형태질 W+D", 5), ("쌍반응 및 반응내용", 5), ("특수점수", 3)]
ARRAY_PATH = "상단부.혼합반응"
ARRAY_ITEMS = ["M.CF", "FM.FC'"]

# 비밀값 검사용: autouse 픽스처가 환경 변수를 지우기 전에 읽어 둔다(값은 출력하지 않는다)
REAL_ENV_SECRETS = [os.environ.get(n) for n in ("AI_API_KEY", "AI_API_KEY_OPENAI", "AI_API_KEY_ANTHROPIC",
                                                "OPENAI_API_KEY", "AI_SERVER_TOKEN")]

FIXTURE_KEYS = ["_note", "prompt_label", "prompt_fingerprint", "model", "status",
                "max_output_tokens", "usage", "http_status", "http_body", "output_text"]
ENV_NAMES = ["AI_PROVIDER", "AI_MODEL", "AI_API_KEY", "AI_API_KEY_OPENAI", "AI_API_KEY_ANTHROPIC",
             "AI_MODEL_OPENAI", "AI_REPORT_PROVIDER", "AI_REPORT_MODEL", "AI_MAX_TOKENS",
             "AI_LLM_TIMEOUT_SECONDS", "AI_RETRY_BACKOFF_SECONDS",
             # 공통 서버(app.main.create_app)는 token=None이면 AI_SERVER_TOKEN(.env 포함)을 읽어
             # 헤더 없는 요청을 401로 막는다. 외부 인증 설정과 무관하게 재생 결과만 보도록 지운다.
             "AI_SERVER_TOKEN"]


@pytest.fixture(autouse=True)
def clean_env(monkeypatch):
    for name in ENV_NAMES:
        monkeypatch.delenv(name, raising=False)
    return monkeypatch


@pytest.fixture
def fake():
    # 보존한 응답을 받은 모델을 명시한다(현재 기본 모델은 gpt-6.1-terra)
    return FakeClient(report_settings(model=LEGACY_REPORT_MODEL, backoff=0.0), script=[])


@pytest.fixture
def client(fake, clean_env):
    pin_app_report_prompt(clean_env, 7)  # 평면 요약표의 근거 검사는 이전 기본 버전 v7을 명시해 확인한다
    return TestClient(create_app(report_settings(backoff=0.0), fake))


@pytest.fixture
def team(fake):
    """실제 호출 때와 같은 공통 서버(app.main.create_app) 경유."""
    app = create_team_app(
        settings=load_settings(provider="fake", backoff=0.0, prompt_version=1),
        client=FakeClient(script=[]),
        report_config=report_settings(backoff=0.0),
        report_client=fake,
    )
    return TestClient(app)


def replay(http, fake, output_text=None):
    fake.script = [LIVE_V6["output_text"] if output_text is None else output_text]
    return http.post(DRAFT_URL, json=BACKEND_REQUEST)


def live_output() -> dict:
    return json.loads(LIVE_V6["output_text"])


def all_scores(out: dict) -> list:
    return [s for sec in out["evidenceScores"] for s in sec["scores"]]


# ---- 1. 보존 파일 자체 ----

def test_fixture_metadata():
    assert list(LIVE_V6) == FIXTURE_KEYS
    assert LIVE_V6["prompt_label"] == "v6" == load_report_prompt(PROMPTS, 6).label
    assert PROMPT_VERSION != LIVE_V6["prompt_label"]  # 기본 버전(v12)과는 다르다 → 재생 시 v6 고정 필요
    assert LIVE_V6["prompt_fingerprint"] == V6_FINGERPRINT == load_report_prompt(PROMPTS, 6).fingerprint
    assert LIVE_V6["model"] == "gpt-4.1-mini-2025-04-14"
    assert LIVE_V6["status"] == "completed"
    assert LIVE_V6["http_status"] == 200
    assert "실제 내담자 데이터 아님" in LIVE_V6["_note"]


def test_fixture_recorded_max_output_tokens_4096_and_not_truncated():
    assert LIVE_V6["max_output_tokens"] == 4096
    u = LIVE_V6["usage"]
    assert u == {"input_tokens": 4494, "output_tokens": 967, "total_tokens": 5461}
    assert u["input_tokens"] + u["output_tokens"] == u["total_tokens"]
    assert u["output_tokens"] < LIVE_V6["max_output_tokens"]


def test_fixture_http_body_matches_output_text():
    out = live_output()
    assert list(out) == ["content", "evidenceScores"]
    body = LIVE_V6["http_body"]
    assert body == {**out, "model": "gpt-4.1-mini", "promptVersion": "v6"}


def test_fixture_has_no_secret_or_request_metadata():
    for bad in ("sk-", "resp_", "Bearer", "api_key", "apiKey", "Authorization", "base_url",
                "api.openai.com", "prompt_cache_key", "request_kwargs", "raw_response", "billing",
                "instructions", "examId", "user_prompt", "preflight", "safety_identifier"):
        assert bad not in LIVE_TEXT, bad
    assert not re.search(r"[\w.+-]+@[\w-]+\.[\w.]+", LIVE_TEXT), "이메일 형태 문자열"
    assert not re.search(r"\d{2,3}-\d{3,4}-\d{4}", LIVE_TEXT), "전화번호 형태 문자열"
    assert not re.search(r"\d{6}-\d{7}", LIVE_TEXT), "주민등록번호 형태 문자열"


def test_fixture_does_not_contain_real_env_keys():
    """실제 환경(.env 자동 로드 포함)에 키가 있으면 그 값이 보존 파일에 없어야 한다. 값은 출력하지 않는다."""
    leaked = [i for i, k in enumerate(REAL_ENV_SECRETS) if k and len(k) >= 8 and k in LIVE_TEXT]
    assert leaked == []


def test_fixture_matches_report_schema():
    # 건너뛰지 않는다: jsonschema가 없으면 skip이 아니라 실패로 드러나게 한다.
    try:
        import jsonschema
    except ImportError:
        pytest.fail("jsonschema 없음: pip install -r requirements-report-test.txt 필요")
    jsonschema.validate(live_output(), REPORT_OUTPUT_SCHEMA)
    LLMReportOutput.model_validate(live_output())


# ---- 2. 실제 응답 재생: HTTP 200, 본문 그대로 ----

def test_live_v6_replay_is_200(fake, clean_env):
    # 실제 호출 당시와 같은 v6 프롬프트로 앱을 고정해 재생한다(운영 기본은 v12)
    pin_app_report_prompt(clean_env, 6)
    client = TestClient(create_app(report_settings(backoff=0.0), fake))
    r = replay(client, fake)
    assert r.status_code == 200, r.text
    assert r.json() == {**LIVE_V6["http_body"], "usage": None}
    assert fake.calls == 1
    assert_v6_user_message(fake.last_user)


def test_live_v6_replay_through_team_app_is_200(fake, clean_env):
    """실제 호출과 같은 경로(공통 app.main.create_app)로도 200, 본문 그대로. 프롬프트는 v6 고정."""
    pin_app_report_prompt(clean_env, 6)
    team = TestClient(create_team_app(
        settings=load_settings(provider="fake", backoff=0.0, prompt_version=1),
        client=FakeClient(script=[]),
        report_config=report_settings(backoff=0.0),
        report_client=fake,
    ))
    r = replay(team, fake)
    assert r.status_code == 200, r.text
    assert r.json() == {**LIVE_V6["http_body"], "usage": None}
    assert fake.calls == 1
    assert_v6_user_message(fake.last_user)


def test_live_v6_replay_keeps_value_types_over_http(client, fake):
    flat = flatten_summary(BACKEND_SUMMARY)
    got = all_scores(replay(client, fake).json())
    assert [type(s["value"]) for s in got] == [type(flat[s["name"]]) for s in got]


# ---- 3. 근거 점수 38개: 경로·값·자료형 전부 일치 ----

def test_live_v6_has_38_evidence_scores_in_expected_sections():
    out = live_output()
    assert [(sec["section"], len(sec["scores"])) for sec in out["evidenceScores"]] == EXPECTED_SECTIONS
    assert len(all_scores(out)) == EXPECTED_TOTAL
    assert len(all_scores(LIVE_V6["http_body"])) == EXPECTED_TOTAL


def test_live_v6_every_score_path_value_type_matches_summary():
    flat = flatten_summary(BACKEND_SUMMARY)
    scores = all_scores(live_output())
    names = [s["name"] for s in scores]
    assert len(set(names)) == EXPECTED_TOTAL, "중복 지표"
    path_ok = [s for s in scores if s["name"] in flat]
    value_ok = [s for s in path_ok if s["value"] == flat[s["name"]]]
    type_ok = [s for s in value_ok if type(s["value"]) is type(flat[s["name"]])]
    assert (len(path_ok), len(value_ok), len(type_ok)) == (38, 38, 38)


def test_live_v6_uses_full_paths_not_split_section_names():
    """v4 실패 유형(section="상단부.반응영역" + name="Zf")이 없어야 한다."""
    flat = flatten_summary(BACKEND_SUMMARY)
    for s in all_scores(live_output()):
        assert s["name"] in flat
    nested = [s["name"] for s in all_scores(live_output()) if s["name"].startswith("상단부.")]
    assert len(nested) == 29
    # 경로를 section에 나눠 쓰지 않았다(section에 요약표 경로 조각이 없음)
    assert all("." not in sec["section"] for sec in live_output()["evidenceScores"])
    # 상단부 아래 지표를 잎 이름만으로 쓰지 않았다(예: "Zf", "DV1")
    leaves = {k.rsplit(".", 1)[1] for k in flat if k.startswith("상단부.")} - set(flat)
    assert not leaves & {s["name"] for s in all_scores(live_output())}


def test_live_v6_passes_validate_evidence_scores_directly():
    validate_evidence_scores(LLMReportOutput.model_validate(live_output()), BACKEND_SUMMARY)


# ---- 4. 배열 항목 원소 제외 ----

def test_live_v6_excludes_array_entries():
    assert BACKEND_SUMMARY["상단부"]["혼합반응"] == ARRAY_ITEMS  # 입력에는 배열이 있다
    flat = flatten_summary(BACKEND_SUMMARY)
    assert ARRAY_PATH not in flat
    scores = all_scores(live_output())
    assert all(not s["name"].startswith(ARRAY_PATH) for s in scores)
    assert all(s["value"] not in ARRAY_ITEMS for s in scores)
    assert all(not isinstance(s["value"], (list, dict)) for s in scores)


def test_array_entry_added_to_live_v6_is_rejected_502(client, fake):
    """v5 실패 유형을 되살리면 여전히 막혀야 한다(시험이 실제로 걸러내는지 확인)."""
    out = live_output()
    out["evidenceScores"][-1]["scores"].append({"name": ARRAY_PATH, "value": ARRAY_ITEMS[0]})
    r = replay(client, fake, json.dumps(out, ensure_ascii=False))
    assert r.status_code == 502
    assert r.json()["error"]["code"] == "OUTPUT_CHECK_FAILED"
    assert fake.calls == 1  # LLM 응답을 받은 뒤의 근거 검사에서 걸렸는지


@pytest.mark.parametrize("mutate", [
    lambda s: s.update(value=str(s["value"])),       # 18 -> "18": 자료형만 다름
    lambda s: s.update(name="반응영역.Zf"),            # 경로 잘림
    lambda s: s.update(value=s["value"] + 1),        # 값 다름
], ids=["type", "path", "value"])
def test_tampered_live_v6_is_rejected_502(client, fake, mutate):
    out = live_output()
    target = next(s for s in all_scores(out) if s["name"] == "상단부.반응영역.Zf")
    mutate(target)
    r = replay(client, fake, json.dumps(out, ensure_ascii=False))
    assert r.status_code == 502
    assert r.json()["error"]["code"] == "OUTPUT_CHECK_FAILED"
    assert fake.calls == 1  # LLM 응답을 받은 뒤의 근거 검사에서 걸렸는지


# ---- 5. 보고서 기본 최대 출력 토큰 = 4096 ----

def test_report_max_tokens_constant_is_4096():
    assert REPORT_MAX_TOKENS == 4096
    assert type(REPORT_MAX_TOKENS) is int


def test_report_settings_default_max_tokens_is_4096():
    s = report_settings()
    assert s.max_tokens == 4096
    assert s.max_tokens == REPORT_MAX_TOKENS
    assert report_settings(provider="fake").max_tokens == 4096


def test_report_max_tokens_ignores_team_ai_max_tokens_env(clean_env):
    """팀 공통 AI_MAX_TOKENS를 바꿔도 보고서 기본값은 4096 그대로."""
    clean_env.setenv("AI_MAX_TOKENS", "32768")
    assert report_settings().max_tokens == 4096


def test_openai_sdk_receives_max_output_tokens_4096_and_replays_live_v6(clean_env):
    """팀 OpenAIClient 경로: SDK에 실제로 max_output_tokens=4096이 넘어가고,
    보존한 실제 응답을 SDK 응답 자리에 넣으면 실제 HTTP 본문과 같은 결과가 나온다."""
    clean_env.setenv("AI_API_KEY_OPENAI", "test-key")
    s = report_settings(model=LEGACY_REPORT_MODEL, backoff=0.0)
    c = report.make_report_client(s)
    u = LIVE_V6["usage"]
    create = AsyncMock(return_value=SimpleNamespace(
        output_text=LIVE_V6["output_text"], output=[], status="completed",
        usage=SimpleNamespace(input_tokens=u["input_tokens"], output_tokens=u["output_tokens"],
                              total_tokens=u["total_tokens"],
                              input_tokens_details=SimpleNamespace(cached_tokens=0))))
    c._client.responses.create = create

    draft = asyncio.run(generate_report_draft(
        ReportDraftRequest(**BACKEND_REQUEST), c, load_report_prompt(PROMPTS, 6), s))

    assert create.await_count == 1
    kwargs = create.await_args.kwargs
    assert kwargs["max_output_tokens"] == 4096
    assert kwargs["model"] == "gpt-4.1-mini"
    assert kwargs["store"] is False
    assert draft.model_dump() == {**LIVE_V6["http_body"], "usage": None}
