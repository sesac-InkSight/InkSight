"""보고서 LLM 호출 시험. (기존 tests/test_llm_client.py)

LLM 호출은 팀 app/llm.py(OpenAIClient 등)를 쓰고, 재요청·사용량·비용·빈 출력 검사는 app/report.py가 한다.
실제 LLM은 부르지 않는다. OpenAI SDK 클라이언트 자리에 가짜를 넣거나 팀 FakeClient를 쓴다.
"""
import asyncio
from types import SimpleNamespace
from unittest.mock import AsyncMock

import httpx
import pytest
from openai import APIConnectionError

import app.report as report
from app.llm import FakeClient, FatalLLMError, LLMClient, LLMResult, OpenAIClient, QuotaExceededError, \
    RetryableLLMError
from app.report import ReportError
from app.report_schemas import REPORT_OUTPUT_SCHEMA

ENV_NAMES = ["AI_PROVIDER", "AI_MODEL", "AI_API_KEY", "AI_API_KEY_OPENAI", "AI_API_KEY_ANTHROPIC",
             "AI_MODEL_OPENAI", "AI_REPORT_PROVIDER", "AI_REPORT_MODEL", "AI_OCR_PROVIDER",
             "AI_LLM_TIMEOUT_SECONDS", "AI_RETRY_BACKOFF_SECONDS"]


@pytest.fixture(autouse=True)
def clean_env(monkeypatch):
    for name in ENV_NAMES:
        monkeypatch.delenv(name, raising=False)
    return monkeypatch


def settings(**override):
    return report.report_settings(**{"backoff": 0.0, **override})


def openai_response(output_text, input_tokens=3000, output_tokens=1000, cached_tokens=1000):
    """OpenAI Responses API 응답 모양(팀 OpenAIClient가 읽는 칸만)."""
    details = SimpleNamespace(cached_tokens=cached_tokens) if cached_tokens is not None else None
    return SimpleNamespace(
        output_text=output_text,
        output=[],
        status="completed",
        usage=SimpleNamespace(
            input_tokens=input_tokens,
            output_tokens=output_tokens,
            total_tokens=input_tokens + output_tokens,
            input_tokens_details=details,
        ),
    )


def openai_client_with(monkeypatch, create, model=None):
    """팀 OpenAIClient를 만들고 SDK 호출만 가짜로 바꾼다(네트워크·비용 없음)."""
    monkeypatch.setenv("AI_API_KEY_OPENAI", "test-key")
    client = report.make_report_client(settings(model=model))
    client._client.responses.create = create
    return client


class UsageClient(LLMClient):
    """정해진 글·사용량을 돌려주는 시험용 LLM."""

    def __init__(self, text, usage, model="test-model"):
        self.text, self.usage, self.model = text, usage, model

    async def complete(self, system, user, schema=REPORT_OUTPUT_SCHEMA):
        return LLMResult(self.text, dict(self.usage))


def call(client, s=None):
    return asyncio.run(report.call_llm(
        client,
        s or settings(),
        system_prompt="시스템 프롬프트",
        user_prompt="사용자 프롬프트",
    ))


def test_get_client_without_api_key():
    # 기존: ValueError. 팀 make_client는 비어 있는 키 변수 이름을 담아 FatalLLMError를 던진다
    with pytest.raises(FatalLLMError, match="AI_API_KEY_OPENAI"):
        report.make_report_client(settings())


@pytest.mark.parametrize("model", ["gpt-4.1-mini", None], ids=["gpt-4.1-mini", "default"])
def test_get_client_with_api_key(clean_env, model):
    # 모델을 명시하면 그 모델, 명시하지 않으면 현재 기본 모델
    clean_env.setenv("AI_API_KEY_OPENAI", "test-key")

    client = report.make_report_client(settings(model=model))

    assert isinstance(client, OpenAIClient)
    assert client.model == (model or "gpt-6.1-terra")


@pytest.mark.parametrize("model", ["gpt-4.1-mini", None], ids=["gpt-4.1-mini", "default"])
def test_call_llm(monkeypatch, model):
    create = AsyncMock(return_value=openai_response("테스트 보고서"))
    client = openai_client_with(monkeypatch, create, model)

    result = call(client)

    assert result == "테스트 보고서"

    create.assert_called_once()
    kwargs = create.call_args.kwargs
    assert kwargs["model"] == (model or "gpt-6.1-terra")
    assert kwargs["instructions"] == "시스템 프롬프트"
    assert kwargs["input"] == "사용자 프롬프트"
    assert kwargs["store"] is False
    # 팀 호출 규격: 구조화 출력(JSON Schema)으로 보고서 형식을 강제한다
    assert kwargs["text"]["format"]["schema"] == REPORT_OUTPUT_SCHEMA
    # gpt-4.1-mini는 reasoning 옵션을 받지 않으므로 보내지 않는다. 보고서 설정(effort="")은 기본 모델에서도 같다
    assert "reasoning" not in kwargs


def test_client_timeout(monkeypatch):
    client = openai_client_with(monkeypatch, AsyncMock())

    assert client._client.timeout == 60.0


def test_client_max_retries(monkeypatch):
    # 기존: SDK max_retries=1. 팀 규칙대로 SDK 자동 재시도는 끄고(0), report.call_llm이 1번 다시 요청한다
    create = AsyncMock(side_effect=[
        APIConnectionError(request=httpx.Request("POST", "https://api.openai.com/v1/responses")),
        openai_response("테스트 보고서"),
    ])
    client = openai_client_with(monkeypatch, create)

    assert client._client.max_retries == 0
    assert settings().max_attempts == 2
    assert call(client) == "테스트 보고서"
    assert create.call_count == 2


def test_call_llm_api_error(monkeypatch):
    create = AsyncMock(side_effect=APIConnectionError(
        request=httpx.Request("POST", "https://api.openai.com/v1/responses")
    ))
    client = openai_client_with(monkeypatch, create)

    with pytest.raises(ReportError) as exc_info:
        call(client)

    assert exc_info.value.status_code == 502
    assert exc_info.value.code == "LLM_CALL_FAILED"
    assert exc_info.value.message == "AI 보고서 생성 요청에 실패했습니다."
    assert create.call_count == 2  # 처음 + 다시 요청 1번


def test_call_llm_usage_logging(caplog):
    client = UsageClient("테스트 보고서", {"input": 3000, "output": 1000})

    with caplog.at_level("INFO"):
        call(client)

    assert "model=test-model" in caplog.text
    assert "input_tokens=3000" in caplog.text
    assert "output_tokens=1000" in caplog.text
    assert "total_tokens=4000" in caplog.text
    assert "elapsed_time=" in caplog.text


@pytest.mark.parametrize("model, expected", [("gpt-4.1-mini", 0.0025), ("gpt-6.1-terra", 0.00705)])
def test_calculate_cost(model, expected):
    cost = report.calculate_cost(
        model=model,
        input_tokens=3000,
        output_tokens=1000,
        cached_tokens=1000,
    )

    assert cost == pytest.approx(expected)


def test_calculate_cost_unknown_model():
    cost = report.calculate_cost(
        model="unknown-model",
        input_tokens=3000,
        output_tokens=1000,
    )

    assert cost is None


@pytest.mark.parametrize("model, cost", [("gpt-4.1-mini", 0.0025), (None, 0.00705)], ids=["gpt-4.1-mini", "default"])
def test_call_llm_cost_logging(monkeypatch, caplog, model, cost):
    # OpenAI 응답(입력 3000 중 캐시 1000) → 팀 OpenAIClient 사용량 → report 로그까지 한 번에 본다
    create = AsyncMock(return_value=openai_response(
        "테스트 보고서", input_tokens=3000, output_tokens=1000, cached_tokens=1000))
    client = openai_client_with(monkeypatch, create, model)

    with caplog.at_level("INFO"):
        call(client)

    assert "input_tokens=3000" in caplog.text
    assert "total_tokens=4000" in caplog.text
    assert "cached_tokens=1000" in caplog.text
    assert f"cost_usd={cost}" in caplog.text


@pytest.mark.parametrize("output_text", ["", "   ", "\n\n"])
def test_call_llm_empty_output(output_text):
    client = FakeClient(settings(), script=[output_text])

    with pytest.raises(ReportError) as exc_info:
        call(client)

    assert exc_info.value.status_code == 502
    assert exc_info.value.code == "OUTPUT_CHECK_FAILED"
    assert exc_info.value.message == "AI가 빈 보고서를 생성했습니다."
    assert client.calls == 1  # 출력 검사 실패는 다시 요청하지 않는다(기존과 같다)


def test_call_llm_without_usage(caplog):
    client = UsageClient("테스트 보고서", {}, model="gpt-4.1-mini")

    with caplog.at_level("INFO"):
        result = call(client)

    assert result == "테스트 보고서"
    assert "input_tokens=" not in caplog.text
    assert "cost_usd=" not in caplog.text


def test_call_llm_without_cached_tokens(caplog):
    # 캐시 정보(cache_read)가 없는 사용량이면 기존처럼 cached_tokens·cost_usd를 None으로 남긴다
    client = UsageClient("테스트 보고서", {"input": 3000, "output": 1000}, model="gpt-4.1-mini")

    with caplog.at_level("INFO"):
        result = call(client)

    assert result == "테스트 보고서"
    assert "input_tokens=3000" in caplog.text
    assert "output_tokens=1000" in caplog.text
    assert "total_tokens=4000" in caplog.text
    assert "cached_tokens=None" in caplog.text
    assert "cost_usd=None" in caplog.text


# ---- 추가: 팀 오류 분류에 따른 재요청 규칙 ----

def test_retryable_error_gives_up_after_two_attempts():
    client = FakeClient(settings(), script=[RetryableLLMError("429")] * 2 + ["테스트 보고서"])

    with pytest.raises(ReportError) as exc_info:
        call(client)

    assert exc_info.value.code == "LLM_CALL_FAILED"
    assert client.calls == 2


@pytest.mark.parametrize("error, status, code", [
    (FatalLLMError("답변 거절"), 502, "LLM_CALL_FAILED"),
    (QuotaExceededError("HTTP 429 사용 한도 초과"), 503, "QUOTA_EXCEEDED"),  # PR #31 리뷰 반영: 한도 초과는 503
])
def test_fatal_and_quota_errors_are_not_retried(error, status, code):
    client = FakeClient(settings(), script=[error, "테스트 보고서"])

    with pytest.raises(ReportError) as exc_info:
        call(client)

    assert exc_info.value.status_code == status
    assert exc_info.value.code == code
    assert client.calls == 1


def test_report_settings_defaults():
    s = settings()
    assert (s.provider, s.model, s.effort, s.max_attempts) == ("openai", "gpt-6.1-terra", "", 2)
    assert s.llm_timeout == 60.0
    assert s.max_tokens == report.REPORT_MAX_TOKENS


def test_fake_report_provider_returns_valid_report():
    # 가짜 LLM(AI_REPORT_PROVIDER=fake)은 실제 흐름처럼 build_user_prompt로 만든 요청에서 요약표를 읽어
    # 그 안의 지표로 근거 점수를 만든다. 출력 형식 검사와 근거 점수 검사를 모두 통과해야 한다
    from app.report_prompts import load_report_prompt
    from app.report_schemas import ReportDraftRequest

    s = settings(provider="fake")
    client = report.make_report_client(s)
    assert client.model == "fake-report"
    request = ReportDraftRequest(examId=1, summary={"core": {"EB": "3:2", "R": 20}})

    # 첫 지표 하나를 근거로 돌려주는 것은 v7까지의 가짜 LLM 동작이라 v7을 명시한다(v12는 test_report_v12_generation.py)
    draft = asyncio.run(report.generate_report_draft(request, client, load_report_prompt(s.prompts_dir, 7), s))

    assert draft.content
    assert draft.model == "fake-report"
    assert draft.evidenceScores[0].scores[0].name == "core.EB"
    assert draft.evidenceScores[0].scores[0].value == "3:2"


def test_fake_report_provider_needs_summary_in_prompt():
    # 요약표가 없는 요청에는 근거 점수를 만들 수 없으므로 아무 지표나 지어내지 않고 실패한다
    s = settings(provider="fake")
    client = report.make_report_client(s)

    with pytest.raises(ReportError) as exc_info:
        call(client, s)

    assert exc_info.value.code == "OUTPUT_CHECK_FAILED"
