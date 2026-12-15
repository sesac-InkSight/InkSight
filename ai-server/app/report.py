"""보고서 초안 생성: 요약표 → 프롬프트 → LLM 호출(팀 app/llm.py) → 출력 형식 검사.

팀 공통 모듈을 그대로 쓴다.
- 설정: app/config.py load_settings (API 키·시간 제한·재요청 간격 등 환경 변수)
- LLM 호출: app/llm.py make_client / LLMClient.complete (회사별 호출, 오류 분류, 토큰 사용량)
- 재요청: app/coding.py·app/ocr.py처럼 SDK 자동 재시도는 끄고 이 모듈에서 한 곳에서 한다.

보고서만의 값(기존 동작 유지):
- 모델 gpt-4.1-mini, 생각하는 정도(reasoning effort) 없음(gpt-4.1-mini는 reasoning 옵션을 받지 않는다)
- 처음 포함 최대 2번 요청(기존 OpenAI SDK max_retries=1과 같다)
- 출력 형식이 틀리면 다시 요청하지 않고 바로 실패(기존과 같다)
- 오류 응답 형식 {"error": {"code", "message"}}과 코드(LLM_CALL_FAILED, OUTPUT_CHECK_FAILED)
- 토큰 사용량·캐시 토큰·비용·걸린 시간을 로그로 남긴다. 요약표 원문과 보고서 본문은 남기지 않는다.
"""
import asyncio
import json
import logging
import os
import time

from pydantic import ValidationError

from .config import Settings, load_settings
from .llm import FakeClient, FatalLLMError, LLMClient, LLMResult, QuotaExceededError, RetryableLLMError, make_client
from .report_prompts import ReportPrompt, build_user_prompt
from .report_schemas import REPORT_OUTPUT_SCHEMA, LLMReportOutput, ReportDraftRequest, ReportDraftResponse

log = logging.getLogger("inksight.report")

REPORT_PROVIDER = "openai"
REPORT_MODEL = "gpt-4.1-mini"
# 처음 요청 포함 최대 횟수. 기존 SDK max_retries=1(다시 요청 1번)과 같게 2번
REPORT_MAX_ATTEMPTS = 2
# 팀 기본 AI_MAX_TOKENS(4000)는 부호 제안 한 건 기준이라 보고서에는 짧다.
# 기존에는 출력 상한을 주지 않았으므로(모델 최대) gpt-4.1-mini의 최대 출력 토큰으로 둔다
REPORT_MAX_TOKENS = 32768
FAKE_REPORT_MODEL = "fake-report"

# 모델별 100만 토큰당 가격(USD)
MODEL_PRICES = {
    "gpt-4.1-mini": {
        "input": 0.40,
        "cached_input": 0.10,
        "output": 1.60,
    },
}

LLM_CALL_FAILED_MESSAGE = "AI 보고서 생성 요청에 실패했습니다."


class ReportError(Exception):
    def __init__(
        self,
        status_code: int,
        code: str,
        message: str
    ):
        self.status_code = status_code
        self.code = code
        self.message = message
        super().__init__(message)


def llm_call_failed() -> ReportError:
    return ReportError(status_code=502, code="LLM_CALL_FAILED", message=LLM_CALL_FAILED_MESSAGE)


def report_settings(**override) -> Settings:
    """보고서용 설정. 팀 load_settings를 쓰고 보고서만의 값만 덮어쓴다.

    - AI_REPORT_PROVIDER: 보고서에 쓰는 회사(openai | anthropic | fake). 비우면 openai
    - AI_REPORT_MODEL: 보고서 모델. 비우면 gpt-4.1-mini(openai일 때)
    - API 키·시간 제한·재요청 간격은 팀 변수(AI_API_KEY_OPENAI, AI_LLM_TIMEOUT_SECONDS,
      AI_RETRY_BACKOFF_SECONDS)를 같이 쓴다.
    """
    provider = (override.pop("provider", None) or os.getenv("AI_REPORT_PROVIDER") or REPORT_PROVIDER).lower()
    model = override.pop("model", None) or os.getenv("AI_REPORT_MODEL")
    if not model:
        model = {"openai": REPORT_MODEL, "fake": FAKE_REPORT_MODEL}.get(provider)
    values = dict(effort="", max_attempts=REPORT_MAX_ATTEMPTS, max_tokens=REPORT_MAX_TOKENS)
    values.update(override)
    return load_settings(provider=provider, model=model, **values)


class FakeReportClient(FakeClient):
    """API 키 없이 보고서 흐름을 시험하는 가짜 LLM(AI_REPORT_PROVIDER=fake).
    팀 FakeClient는 script가 비면 부호 제안 JSON을 돌려주므로, 보고서 형식의 예시만 바꿔 준다."""

    SAMPLE = {
        "content": "가짜 LLM: 요약표를 보지 않은 예시 보고서입니다.",
        "evidenceScores": [],
    }

    async def complete(self, system: str, user: str, schema: dict = REPORT_OUTPUT_SCHEMA) -> LLMResult:
        if self.script:
            return await super().complete(system, user, schema)
        self.calls += 1
        self.last_user = user
        return LLMResult(json.dumps(self.SAMPLE, ensure_ascii=False), {"input": len(system) + len(user), "output": 30})


def make_report_client(s: Settings) -> LLMClient:
    """키가 없으면 팀 make_client가 FatalLLMError(변수 이름 포함)를 던진다."""
    if s.provider == "fake":
        return FakeReportClient(s)
    return make_client(s)


def calculate_cost(
    model: str,
    input_tokens: int,
    output_tokens: int,
    cached_tokens: int = 0,
) -> float | None:
    prices = MODEL_PRICES.get(model)

    if prices is None:
        return None

    normal_tokens = input_tokens - cached_tokens

    input_cost = normal_tokens / 1_000_000 * prices["input"]
    cached_cost = cached_tokens / 1_000_000 * prices["cached_input"]
    output_cost = output_tokens / 1_000_000 * prices["output"]

    return input_cost + cached_cost + output_cost


def _log_usage(model: str, usage: dict, elapsed_time: float, attempts: int, exam_id: int | None) -> None:
    """팀 LLMResult.usage(input=캐시 제외 입력, output, cache_read, cache_write)를 기존 로그 항목으로 바꿔 남긴다.
    cache_read가 없으면(캐시 정보를 주지 않은 호출) 기존처럼 cached_tokens·cost_usd를 None으로 둔다."""
    if not usage:
        log.info("report exam=%s model=%s, usage=None, elapsed_time=%.2f, attempts=%s",
                 exam_id, model, elapsed_time, attempts)
        return

    cached_tokens = usage.get("cache_read")
    input_tokens = usage.get("input", 0) + (cached_tokens or 0) + usage.get("cache_write", 0)
    output_tokens = usage.get("output", 0)
    total_tokens = input_tokens + output_tokens

    cost = None
    if cached_tokens is not None:
        cost = calculate_cost(
            model=model,
            input_tokens=input_tokens,
            output_tokens=output_tokens,
            cached_tokens=cached_tokens,
        )

    log.info(
        "report exam=%s model=%s, input_tokens=%s, output_tokens=%s, "
        "total_tokens=%s, cached_tokens=%s, "
        "elapsed_time=%.2f, cost_usd=%s, attempts=%s",
        exam_id,
        model,
        input_tokens,
        output_tokens,
        total_tokens,
        cached_tokens,
        elapsed_time,
        cost,
        attempts,
    )


async def call_llm(
    client: LLMClient,
    s: Settings,
    system_prompt: str,
    user_prompt: str,
    exam_id: int | None = None,
) -> str:
    """LLM에 보고서를 요청하고 본문 글을 돌려준다.

    재요청 규칙(팀 app/llm.py 오류 분류를 따름):
    - RetryableLLMError(429, 5xx, 시간 초과, 연결 오류, 출력 잘림): 최대 s.max_attempts번까지 다시 요청
    - FatalLLMError(400, 401·403, 404, 답변 거절), QuotaExceededError(사용 한도): 다시 요청하지 않음
    모두 502 LLM_CALL_FAILED로 바꿔 던진다(기존 응답 코드 유지).
    """
    start_time = time.perf_counter()
    delay = s.backoff
    errors = []
    result = None

    for attempt in range(1, s.max_attempts + 1):
        try:
            result = await client.complete(system_prompt, user_prompt, REPORT_OUTPUT_SCHEMA)
            break
        except QuotaExceededError as e:
            log.error("report exam=%s LLM 사용 한도 초과: 관리자가 API 키 한도를 올려야 합니다 (%s)", exam_id, e)
            raise llm_call_failed() from None
        except FatalLLMError as e:
            log.warning("report exam=%s LLM 호출 실패(다시 요청 안 함): %s", exam_id, e)
            raise llm_call_failed() from None
        except RetryableLLMError as e:
            errors.append(f"{type(e).__name__}: {e}")
            log.warning("report exam=%s LLM 다시 요청 %s/%s: %s", exam_id, attempt, s.max_attempts, e)
            if attempt == s.max_attempts:
                raise llm_call_failed() from None
            await asyncio.sleep(delay)
            delay *= 2

    if result is None:  # max_attempts가 0일 때
        raise llm_call_failed()

    elapsed_time = time.perf_counter() - start_time
    _log_usage(client.model, result.usage, elapsed_time, attempt, exam_id)

    output_text = result.text

    if not output_text or not output_text.strip():
        raise ReportError(
            status_code=502,
            code="OUTPUT_CHECK_FAILED",
            message="AI가 빈 보고서를 생성했습니다.",
        )

    return output_text


async def generate_report_draft(
    request: ReportDraftRequest,
    client: LLMClient,
    prompt: ReportPrompt,
    s: Settings,
) -> ReportDraftResponse:
    summary_json = json.dumps(request.summary, ensure_ascii=False, indent=2)
    user_prompt = build_user_prompt(summary_json)

    output_text = await call_llm(
        client,
        s,
        system_prompt=prompt.text,
        user_prompt=user_prompt,
        exam_id=request.examId,
    )

    try:
        output_data = json.loads(output_text)

    except json.JSONDecodeError:
        raise ReportError(
            status_code=502,
            code="OUTPUT_CHECK_FAILED",
            message="AI 보고서 응답이 올바른 JSON 형식이 아닙니다.",
        ) from None

    try:
        validated_output = LLMReportOutput.model_validate(output_data)

    except ValidationError:
        raise ReportError(
            status_code=502,
            code="OUTPUT_CHECK_FAILED",
            message="AI 보고서 응답의 데이터 구조가 올바르지 않습니다.",
        ) from None

    if not validated_output.content.strip():
        raise ReportError(
            status_code=502,
            code="OUTPUT_CHECK_FAILED",
            message="AI 보고서 본문이 비어 있습니다.",
        )

    return ReportDraftResponse(
        content=validated_output.content,
        evidenceScores=validated_output.evidenceScores,
        model=client.model,
        promptVersion=prompt.label,
    )
