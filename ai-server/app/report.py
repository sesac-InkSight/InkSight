"""보고서 초안 생성: 요약표 → 프롬프트 → LLM 호출 → 출력 및 근거 점수 검사.

팀 공통 모듈을 그대로 쓴다.
- 설정: app/config.py load_settings
- LLM 호출: app/llm.py make_client / LLMClient.complete
- 재요청: SDK 자동 재시도는 끄고 이 모듈에서 한 곳에서 한다.

보고서만의 값:
- 모델 gpt-4.1-mini, reasoning effort 없음
- 처음 포함 최대 2번 요청
- 출력 형식이나 근거 점수가 올바르지 않으면 재요청하지 않고 실패
- 오류 응답 형식 {"error": {"code", "message"}} 유지
- 토큰 사용량·캐시 토큰·비용·걸린 시간을 로그로 남긴다.
- 요약표 원문과 보고서 본문은 로그에 남기지 않는다.
"""

import asyncio
import json
import logging
import math
import os
import random
import re
import time
from copy import deepcopy
from dataclasses import asdict
from decimal import Decimal, InvalidOperation
from typing import Any

from pydantic import ValidationError

from .config import Settings, load_settings
from .llm import (
    FakeClient,
    FatalLLMError,
    LLMClient,
    LLMResult,
    QuotaExceededError,
    RetryableLLMError,
    make_client,
)

from .interpretation_rules import (
    RuleResult,
    evaluate_control,
)

from .report_retriever import retrieve_control_context
from .report_prompts import ReportPrompt, build_user_prompt
from .report_schemas import (
    REPORT_OUTPUT_SCHEMA,
    EvidenceSection,
    LLMReportOutput,
    ReportDraftRequest,
    ReportDraftResponse,
)


log = logging.getLogger("inksight.report")

REPORT_PROVIDER = "openai"
REPORT_MODEL = "gpt-4.1-mini"

# 처음 요청 포함 최대 횟수
REPORT_MAX_ATTEMPTS = 2

# 429일 때 회사가 알려 준 대기 시간을 따르는 상한(초). Spring 시간 제한(200초) 안에 끝나야 한다
MAX_RETRY_AFTER = 60.0

# 보고서 생성 요청의 최대 출력 토큰
REPORT_MAX_TOKENS = 4096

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
        message: str,
    ):
        self.status_code = status_code
        self.code = code
        self.message = message
        super().__init__(message)


def llm_call_failed() -> ReportError:
    return ReportError(
        status_code=502,
        code="LLM_CALL_FAILED",
        message=LLM_CALL_FAILED_MESSAGE,
    )


def quota_exceeded() -> ReportError:
    return ReportError(
        status_code=503,
        code="QUOTA_EXCEEDED",
        message="AI 사용 한도를 초과했습니다. 관리자에게 문의해 주세요.",
    )


def output_check_failed(message: str) -> ReportError:
    return ReportError(
        status_code=502,
        code="OUTPUT_CHECK_FAILED",
        message=message,
    )


def rag_preparation_failed() -> ReportError:
    """보고서 생성에 필요한 RAG 자료 준비 실패를 반환한다."""

    return ReportError(
        status_code=500,
        code="RAG_PREPARATION_FAILED",
        message="보고서 생성에 필요한 전문 지식을 준비하지 못했습니다.",
    )


def report_settings(**override) -> Settings:
    """팀 load_settings를 쓰고 보고서만의 설정을 덮어쓴다."""
    provider = (
        override.pop("provider", None)
        or os.getenv("AI_REPORT_PROVIDER")
        or REPORT_PROVIDER
    ).lower()

    model = (
        override.pop("model", None)
        or os.getenv("AI_REPORT_MODEL")
    )

    if not model:
        model = {
            "openai": REPORT_MODEL,
            "fake": FAKE_REPORT_MODEL,
        }.get(provider)

    values = dict(
        effort="",
        max_attempts=REPORT_MAX_ATTEMPTS,
        max_tokens=REPORT_MAX_TOKENS,
    )

    values.update(override)

    return load_settings(
        provider=provider,
        model=model,
        **values,
    )


def is_scalar(value: Any) -> bool:
    """근거 점수로 사용할 수 있는 JSON 단일 값인지 확인한다."""
    if type(value) is float:
        return math.isfinite(value)

    return (
        value is None
        or type(value) in (str, int, bool)
    )


def flatten_summary(
    summary: dict[str, Any],
    *,
    include_null: bool = True,
) -> dict[str, Any]:
    """중첩된 요약표를 전체 경로를 사용하는 지표 사전으로 변환한다."""
    flattened: dict[str, Any] = {}
    ambiguous: set[str] = set()

    def visit(data: dict, prefix: str = "") -> None:
        for key, value in data.items():
            path = f"{prefix}.{key}" if prefix else key

            if isinstance(value, dict):
                visit(value, path)

            elif is_scalar(value):
                if path in flattened or path in ambiguous:
                    flattened.pop(path, None)
                    ambiguous.add(path)
                else:
                    flattened[path] = value

    visit(summary)

    # 경로 충돌 검사를 완료한 후 null을 제외한다.
    if not include_null:
        return {
            path: value
            for path, value in flattened.items()
            if value is not None
        }

    return flattened


def same_score_value(expected: Any, actual: Any) -> bool:
    """요약표 원본과 AI 근거 점수의 값 및 자료형을 비교한다."""
    if not is_scalar(expected) or not is_scalar(actual):
        return False

    # JSON 숫자는 정수와 실수를 같은 숫자 자료형으로 취급한다.
    if (
        type(expected) in (int, float)
        and type(actual) in (int, float)
    ):
        return expected == actual

    # 문자열, 참거짓, null은 자료형까지 일치해야 한다.
    return type(expected) is type(actual) and expected == actual


def filter_rag_evidence(
    evidence: dict[str, Any],
    available_scores: dict[str, Any],
) -> dict[str, Any]:
    """RAG 근거 점수를 보고서의 허용 근거 지표 기준으로 정리한다."""

    filtered = {}

    for path, value in evidence.items():
        # null은 실제 해석 근거로 사용하지 않는다.
        if value is None:
            continue

        if path not in available_scores:
            continue

        if not same_score_value(
            available_scores[path],
            value,
        ):
            continue

        filtered[path] = available_scores[path]

    return filtered


def prepare_rule_results(
    rule_results: list[RuleResult],
    available_scores: dict[str, Any],
) -> list[dict[str, Any]]:
    """해석 규칙 판단 결과를 보고서 생성용 자료로 정리한다."""

    prepared = []

    for result in rule_results:
        item = asdict(result)

        original_evidence = item["evidence"]

        filtered_evidence = filter_rag_evidence(
            original_evidence,
            available_scores,
        )

        excluded_indicators = [
            path
            for path in original_evidence
            if path not in filtered_evidence
        ]

        item["evidence"] = filtered_evidence
        item["excluded_indicators"] = excluded_indicators

        if excluded_indicators or not filtered_evidence:
            item["matched"] = None
            item["interpretation"] = None
            item["review_required"] = True
            item["next_step"] = None

        prepared.append(item)

    return prepared


def prepare_context_results(
    context_results: list[dict[str, Any]],
    available_scores: dict[str, Any],
) -> list[dict[str, Any]]:
    """전문 지식 검색 결과를 보고서 생성용 자료로 정리한다."""

    prepared = []

    for result in context_results:
        item = deepcopy(result)

        # EB처럼 묶인 값은 근거가 될 수 없으므로 안의 값(core.EB.left 등)으로 푼다
        original_evidence = {}
        for path, value in item.get("evidence", {}).items():
            if isinstance(value, dict) and value:
                original_evidence.update({f"{path}.{key}": v for key, v in value.items()})
            else:
                original_evidence[path] = value

        filtered_evidence = filter_rag_evidence(
            original_evidence,
            available_scores,
        )

        excluded_indicators = [
            path
            for path in original_evidence
            if path not in filtered_evidence
        ]

        item["evidence"] = filtered_evidence
        item["excluded_indicators"] = excluded_indicators

        prepared.append(item)

    return prepared


def validate_evidence_scores(
    output: LLMReportOutput,
    summary: dict[str, Any],
    *,
    include_null: bool = True,
) -> None:
    """AI가 반환한 근거 점수가 실제 요약표와 일치하는지 검사한다."""
    available_scores = flatten_summary(
        summary,
        include_null=include_null,
    )

    if not output.evidenceScores:
        raise output_check_failed(
            "AI 보고서에 근거 점수가 없습니다."
        )

    for section in output.evidenceScores:
        if not section.section.strip():
            raise output_check_failed(
                "AI 보고서의 근거 영역 이름이 비어 있습니다."
            )

        if not section.scores:
            raise output_check_failed(
                "AI 보고서의 근거 영역에 지표가 없습니다."
            )

        for score in section.scores:
            if not score.name.strip():
                raise output_check_failed(
                    "AI 보고서의 근거 지표 이름이 비어 있습니다."
                )

            if score.name not in available_scores:
                raise output_check_failed(
                    "AI 보고서에 요약표에 존재하지 않는 지표가 포함되어 있습니다."
                )

            expected = available_scores[score.name]

            if not same_score_value(expected, score.value):
                raise output_check_failed(
                    "AI 보고서의 근거 점수가 요약표 원본과 일치하지 않습니다."
                )


def _as_number(value: Any) -> Decimal | None:
    if type(value) not in (int, float, str):
        return None
    try:
        number = Decimal(str(value))
    except InvalidOperation:
        return None
    return number if number.is_finite() else None


def validate_body_numbers(content: str, summary: dict[str, Any]) -> None:
    """본문에서 "지표는 N입니다"처럼 단정한 숫자가 요약표와 같은지 검사한다.

    shortcut: 이름 바로 뒤에 숫자를 단정한 문장만 본다. 비율(2:3)·퍼센트·풀어 쓴 문장은 놓친다.
    놓친 사례가 쌓이면 LLM 심사(judge)로 바꾼다. 잘못 거절하면 보고서가 통째로 실패하므로 좁게 잡는다.
    """
    names: dict[str, set] = {}
    for path, value in flatten_summary(summary).items():
        keys = path.split(".")
        # core.R → R, specialIndices.CDI.score → CDI
        leaf = keys[-2] if keys[-1] == "score" else keys[-1]
        for name in (path, leaf, *keys[1:-1]):
            values = names.setdefault(name, set())
            number = _as_number(value)
            if name in (path, leaf) and number is not None:
                values.add(number)

    # 긴 이름부터 맞춰야 "Adj D" 안의 "D"를 따로 읽지 않는다
    labels = "|".join(re.escape(n) for n in sorted(names, key=len, reverse=True) if re.search("[A-Za-z가-힣]", n))
    if not labels:
        return

    assertion = (
        rf"(?<![A-Za-z0-9_.:'+\-])(?P<name>{labels})"
        r"\s*(?:의\s*)?(?:(?:점수|수치|값)\s*)?(?:은|는|이|가|=|:|\()\s*"
        r"(?P<number>[+-]?(?:\d+(?:\.\d+)?|\.\d+))"
        r"(?=\s*점?\s*(?:입니다|이다|이며|이고|였|이었|으로|로[\s,.]|,|\.(?!\d)|\)|$))"
    )

    for match in re.finditer(assertion, content):
        expected = names[match["name"]]
        if expected and Decimal(match["number"]) not in expected:
            raise output_check_failed("AI 보고서 본문의 점수가 요약표 원본과 일치하지 않습니다.")


def drop_repeated_scores(sections: list[EvidenceSection]) -> list[EvidenceSection]:
    """Spring은 "영역 / 지표"가 겹치면 거절한다. 값은 이미 원본과 같음을 확인했으므로 첫 것만 남긴다."""
    seen: set[tuple[str, str]] = set()
    kept = []
    for section in sections:
        scores = []
        for score in section.scores:
            if (section.section, score.name) not in seen:
                seen.add((section.section, score.name))
                scores.append(score)
        if scores:
            kept.append(EvidenceSection(section=section.section, scores=scores))
    return kept


class FakeReportClient(FakeClient):
    """API 키 없이 보고서 생성 및 근거 점수 검증을 시험한다."""

    async def complete(
        self,
        system: str,
        user: str,
        schema: dict = REPORT_OUTPUT_SCHEMA,
    ) -> LLMResult:

        if self.script:
            return await super().complete(system, user, schema)

        self.calls += 1
        self.last_user = user

        # 사용자 프롬프트에서 실제 요약표 JSON을 읽는다.
        _, marker, summary_text = user.partition(
            "[구조적 요약표]\n"
        )

        if not marker:
            raise output_check_failed(
                "가짜 LLM이 요약표를 찾지 못했습니다."
            )

        try:
            summary_text = summary_text.lstrip()

            summary, summary_end = json.JSONDecoder().raw_decode(
                summary_text
            )
        except json.JSONDecodeError:
            raise output_check_failed(
                "가짜 LLM이 요약표를 읽지 못했습니다."
            ) from None

        if not isinstance(summary, dict):
            raise output_check_failed(
                "가짜 LLM의 요약표 형식이 올바르지 않습니다."
            )

        # 요약표 JSON 이후의 근거 지표 허용 목록을 확인한다.
        remaining_text = summary_text[summary_end:].lstrip()

        evidence_marker = "[사용 가능한 근거 지표]\n"

        if remaining_text.startswith(evidence_marker):
            evidence_text = remaining_text[
                len(evidence_marker):
            ].lstrip()

            try:
                available_scores, _ = json.JSONDecoder().raw_decode(
                    evidence_text
                )
            except json.JSONDecodeError:
                raise output_check_failed(
                    "가짜 LLM이 근거 지표 허용 목록을 읽지 못했습니다."
                ) from None

            if not isinstance(available_scores, dict):
                raise output_check_failed(
                    "가짜 LLM의 근거 지표 허용 목록 형식이 올바르지 않습니다."
                )

        else:
            # v1~v5는 기존 방식대로 요약표에서 근거를 추출한다.
            available_scores = flatten_summary(summary)

        if not available_scores:
            raise output_check_failed(
                "요약표에 사용할 수 있는 근거 지표가 없습니다."
            )

        # 사용 가능한 첫 번째 지표를 테스트용 근거로 사용한다.
        name, value = next(iter(available_scores.items()))

        sample = {
            "content": (
                "가짜 LLM: 실제 요약표의 지표를 사용한 "
                "테스트용 보고서입니다. 임상적 해석은 포함하지 않습니다."
            ),
            "evidenceScores": [
                {
                    "section": "테스트 근거",
                    "scores": [
                        {
                            "name": name,
                            "value": value,
                        }
                    ],
                }
            ],
        }

        return LLMResult(
            json.dumps(sample, ensure_ascii=False),
            {
                "input": len(system) + len(user),
                "output": 30,
            },
        )


def make_report_client(s: Settings) -> LLMClient:
    """키가 없으면 팀 make_client가 FatalLLMError를 던진다."""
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

    input_cost = (
        normal_tokens / 1_000_000 * prices["input"]
    )

    cached_cost = (
        cached_tokens / 1_000_000 * prices["cached_input"]
    )

    output_cost = (
        output_tokens / 1_000_000 * prices["output"]
    )

    return input_cost + cached_cost + output_cost


def _log_usage(
    model: str,
    usage: dict,
    elapsed_time: float,
    attempts: int,
    exam_id: int | None,
) -> None:
    """팀 LLMResult.usage를 기존 보고서 로그 항목으로 변환한다."""
    if not usage:
        log.info(
            "report exam=%s model=%s, usage=None, "
            "elapsed_time=%.2f, attempts=%s",
            exam_id,
            model,
            elapsed_time,
            attempts,
        )

        return

    cached_tokens = usage.get("cache_read")

    input_tokens = (
        usage.get("input", 0)
        + (cached_tokens or 0)
        + usage.get("cache_write", 0)
    )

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
    """LLM에 보고서를 요청하고 응답 문자열을 반환한다."""
    start_time = time.perf_counter()
    delay = s.backoff
    result = None

    for attempt in range(1, s.max_attempts + 1):
        try:
            result = await client.complete(
                system_prompt,
                user_prompt,
                REPORT_OUTPUT_SCHEMA,
            )
            break

        except QuotaExceededError:
            log.error(
                "report exam=%s LLM 사용 한도 초과: "
                "관리자가 API 키 한도를 올려야 합니다.",
                exam_id,
            )

            raise quota_exceeded() from None

        except FatalLLMError as e:
            log.warning(
                "report exam=%s LLM 호출 실패(다시 요청 안 함): %s",
                exam_id,
                type(e).__name__,
            )
            raise llm_call_failed() from None

        except RetryableLLMError as e:
            log.warning(
                "report exam=%s LLM 다시 요청 %s/%s: %s",
                exam_id,
                attempt,
                s.max_attempts,
                type(e).__name__,
            )

            if attempt == s.max_attempts:
                raise llm_call_failed() from None

            wait = delay
            if e.rate_limited:
                # 분당 한도는 몇 초 안에 풀리지 않는다. 동시에 걸린 요청이 한꺼번에 몰리지 않게 조금씩 흩는다
                wait = max(delay * 10, min(e.retry_after, MAX_RETRY_AFTER)) * (1 + random.random() / 4)
            await asyncio.sleep(wait)
            delay *= 2

    if result is None:
        raise llm_call_failed()

    elapsed_time = time.perf_counter() - start_time

    _log_usage(
        client.model,
        result.usage,
        elapsed_time,
        attempt,
        exam_id,
    )

    output_text = result.text

    if not output_text or not output_text.strip():
        raise output_check_failed(
            "AI가 빈 보고서를 생성했습니다."
        )

    return output_text


async def generate_report_draft(
    request: ReportDraftRequest,
    client: LLMClient,
    prompt: ReportPrompt,
    s: Settings,
) -> ReportDraftResponse:

    # v1~v6의 기존 정책은 유지하고 v7부터 null 근거를 제외한다.
    include_null = prompt.version < 7

    # 검증기와 동일한 기준으로 사용 가능한 근거 지표를 추출한다.
    available_scores = flatten_summary(
        request.summary,
        include_null=include_null,
    )

    # 사용할 수 있는 근거가 없으면 LLM을 호출하지 않는다.
    if not available_scores:
        raise output_check_failed(
            "요약표에 사용할 수 있는 근거 지표가 없습니다."
        )

    # 유효하지 않은 JSON 값이 포함된 요약표는 LLM에 전달하지 않는다.
    try:
        summary_json = json.dumps(
            request.summary,
            ensure_ascii=False,
            indent=2,
            allow_nan=False,
        )

        allowed_evidence_json = json.dumps(
            available_scores,
            ensure_ascii=False,
            indent=2,
            allow_nan=False,
        )

    except (ValueError, TypeError):
        raise ReportError(
            status_code=422,
            code="INVALID_SUMMARY",
            message="요약표에 올바르지 않은 JSON 값이 포함되어 있습니다.",
        ) from None

    # v7에서는 해석 규칙 판단과 전문 지식 검색 결과를 추가한다.
    if prompt.version == 7:

        try:
            rule_results = evaluate_control(
                request.summary,
            )

            context_results = retrieve_control_context(
                request.summary,
            )

            prepared_rules = prepare_rule_results(
                rule_results,
                available_scores,
            )

            prepared_contexts = prepare_context_results(
                context_results,
                available_scores,
            )

            rule_results_json = json.dumps(
                prepared_rules,
                ensure_ascii=False,
                indent=2,
                allow_nan=False,
            )

            context_results_json = json.dumps(
                prepared_contexts,
                ensure_ascii=False,
                indent=2,
                allow_nan=False,
            )

        except Exception as e:
            log.error(
                "report exam=%s RAG 준비 실패: %s",
                request.examId,
                type(e).__name__,
            )

            raise rag_preparation_failed() from None

        user_prompt = build_user_prompt(
            summary=summary_json,
            allowed_evidence=allowed_evidence_json,
            version=prompt.version,
            rule_results=rule_results_json,
            context_results=context_results_json,
        )

    else:
        # 기존 프롬프트 버전에서는 RAG를 사용하지 않는다.
        user_prompt = build_user_prompt(
            summary=summary_json,
            allowed_evidence=allowed_evidence_json,
            version=prompt.version,
        )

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
        raise output_check_failed(
            "AI 보고서 응답이 올바른 JSON 형식이 아닙니다."
        ) from None

    try:
        validated_output = LLMReportOutput.model_validate(
            output_data
        )

    except ValidationError:
        raise output_check_failed(
            "AI 보고서 응답의 데이터 구조가 올바르지 않습니다."
        ) from None

    if not validated_output.content.strip():
        raise output_check_failed(
            "AI 보고서 본문이 비어 있습니다."
        )

    # 생성 단계와 동일한 null 정책으로 근거 점수를 검증한다.
    validate_evidence_scores(
        validated_output,
        request.summary,
        include_null=include_null,
    )
    validate_body_numbers(validated_output.content, request.summary)

    return ReportDraftResponse(
        content=validated_output.content,
        evidenceScores=drop_repeated_scores(validated_output.evidenceScores),
        model=client.model,
        promptVersion=prompt.label,
    )