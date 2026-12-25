"""로르샤흐 보고서 LLM Judge 실행 및 평가 결과 구성."""

import json
import os
import time

from typing import Any

from pydantic import ValidationError

from app.config import (
    Settings,
    load_settings,
)

from app.llm import (
    FakeClient,
    LLMClient,
    LLMResult,
    FatalLLMError,
    RetryableLLMError,
    QuotaExceededError,
    make_client,
)

from app.report import (
    calculate_cost,
)

from app.report_evidence import (
    validate_required_evidence,
    validate_required_evidence_v3,
)

from app.report_judge_schemas import (
    CRITERION_IDS_V4,
    QUALITY_CRITERION_IDS,
    JUDGE_OUTPUT_SCHEMA,
    JUDGE_OUTPUT_SCHEMA_V4,
    LLMJudgeOutputV4,
    LLMJudgeOutput,
)

from app.report_judge_prompts import (
    JudgePrompt,
    load_judge_prompt,
    build_judge_user_prompt,
)

from app.report_judge import (
    JudgeValidationError,
    determine_applicable_criteria,
    validate_judge_output,
    validate_judge_v3_consistency,
    calculate_judge_score,
    build_review_status,
    calculate_judge_v4_score,
    build_review_status_v4,
    validate_judge_v4_consistency,
    evaluate_judge_v4_body,
)


# 1. Judge 기본 설정
JUDGE_PROVIDER = "openai"

JUDGE_MODEL = "gpt-6.1-terra"

FAKE_JUDGE_MODEL = "fake-judge"

JUDGE_MAX_TOKENS = 8192

JUDGE_MAX_ATTEMPTS = 1

JUDGE_LLM_TIMEOUT = 180


# 2. Judge 실행 오류
class JudgeExecutionError(Exception):
    """Judge 실행 중 발생한 오류."""

    def __init__(
        self,
        code: str,
        message: str,
        metadata: dict[str, Any] | None = None,
    ):
        self.code = code
        self.message = message
        self.metadata = metadata or {}

        super().__init__(message)


# 3. Judge 전용 설정 구성
def judge_provider(
    report_provider: str | None = None,
) -> str:
    """AI_JUDGE_PROVIDER(openai | fake). 비어 있으면 보고서 생성이 fake일 때 Judge도 fake다.

    보고서를 비용 없이 시험하는 환경에서 평가 요청 한 번이 유료 호출이 되지 않게 한다.
    """
    explicit = (os.getenv("AI_JUDGE_PROVIDER") or "").strip().lower()

    if explicit:
        return explicit

    report = report_provider or os.getenv("AI_REPORT_PROVIDER") or ""

    return "fake" if report.strip().lower() == "fake" else JUDGE_PROVIDER


def judge_settings(
    *,
    report_provider: str | None = None,
    **override,
) -> Settings:
    """팀 공통 설정을 사용하여 Judge 설정을 구성한다. 모델은 환경 변수로 바꾸지 않는다."""

    provider = override.pop("provider", None) or judge_provider(report_provider)

    values = {
        "provider": provider,
        "model": FAKE_JUDGE_MODEL if provider == "fake" else JUDGE_MODEL,
        "effort": "",
        "max_tokens": JUDGE_MAX_TOKENS,
        "max_attempts": JUDGE_MAX_ATTEMPTS,
        "llm_timeout": JUDGE_LLM_TIMEOUT,
    }

    values.update(override)

    if values["provider"] not in ("openai", "fake"):
        raise ValueError(
            "AI_JUDGE_PROVIDER는 openai, fake 중 하나여야 합니다: "
            f"{values['provider']}"
        )

    if (
        type(values["max_attempts"]) is not int
        or values["max_attempts"] != 1
    ):
        raise ValueError(
            "Judge의 최대 요청 횟수는 1회입니다."
        )

    if (
        type(values["max_tokens"]) is not int
        or not 1 <= values["max_tokens"] <= JUDGE_MAX_TOKENS
    ):
        raise ValueError(
            "Judge 최대 출력 토큰은 "
            f"1~{JUDGE_MAX_TOKENS}이어야 합니다."
        )

    return load_settings(
        **values
    )


# 4. Judge 클라이언트 생성
class FakeJudgeClient(FakeClient):
    """API 키와 비용 없이 평가 흐름을 시험한다. 내용을 평가하지 않는다.

    실제 평가로 오해하지 않도록 모든 점수를 0으로 하고, 사용량은 모름(null)으로 둔다.
    """

    async def complete(
        self,
        system: str,
        user: str,
        schema: dict = JUDGE_OUTPUT_SCHEMA_V4,
    ) -> LLMResult:

        if self.script:
            return await super().complete(system, user, schema)

        self.calls += 1
        self.last_user = user

        data = json.loads(
            user.split("[평가 데이터 JSON]\n", 1)[1]
        )

        applicable = determine_applicable_criteria(
            rule_results=data["rule_results"],
            context_results=data["context_results"],
            evidence_policy=data["evidence_policy"],
            required_result=data["required_result"],
        ) | set(QUALITY_CRITERION_IDS)

        note = "가짜 평가(fake). 실제로 평가하지 않았습니다."

        finding = {
            "finding_type": "omission",
            "report_excerpt": None,
            "knowledge_ids": [],
            "rule_ids": [],
            "indicator_paths": [],
            "description": note,
        }

        return LLMResult(
            json.dumps(
                {
                    "criteria": [
                        {
                            "criterion_id": name,
                            "applicable": name in applicable,
                            "score": 0 if name in applicable else None,
                            "reason": note,
                            "findings": [finding] if name in applicable else [],
                        }
                        for name in CRITERION_IDS_V4
                    ],
                    "critical_issues": [],
                    "strengths": [],
                    "improvements": [note],
                },
                ensure_ascii=False,
            )
        )


def make_judge_client(
    settings: Settings,
) -> LLMClient:
    """팀 공통 LLM 클라이언트를 생성한다."""

    if settings.provider == "fake":
        return FakeJudgeClient(settings)

    if settings.provider != "openai":
        raise ValueError(
            "현재 Judge는 OpenAI만 지원합니다."
        )

    return make_client(
        settings
    )


# 5. Judge 토큰 사용량 및 비용 구성
def build_judge_usage(
    model: str,
    usage: dict[str, Any],
) -> dict[str, Any]:
    """공통 LLM 사용량을 평가 결과 형식으로 변환한다."""

    token_fields = (
        "input",
        "output",
        "cache_read",
        "cache_write",
    )

    for field in token_fields:
        if field in usage:
            value = usage[field]

            if type(value) is not int or value < 0:
                raise JudgeExecutionError(
                    "INVALID_USAGE",
                    "Judge 토큰 사용량이 올바르지 않습니다.",
                )

    # 사용량 정보가 없는 경우
    # 비용을 0으로 추정하지 않는다.
    if (
        "input" not in usage
        or "output" not in usage
    ):
        return {
            "input_tokens": None,
            "uncached_input_tokens": None,
            "output_tokens": None,
            "cached_tokens": None,
            "total_tokens": None,
            "estimated_cost_usd": None,
        }

    uncached_input_tokens = usage["input"]

    output_tokens = usage["output"]

    cached_tokens = usage.get(
        "cache_read",
        0,
    )

    cache_write_tokens = usage.get(
        "cache_write",
        0,
    )

    # 현재 OpenAI 공통 클라이언트는
    # cache_write를 항상 0으로 반환한다.
    if cache_write_tokens != 0:
        raise JudgeExecutionError(
            "INVALID_USAGE",
            "지원하지 않는 캐시 사용량입니다.",
        )

    input_tokens = (
        uncached_input_tokens
        + cached_tokens
    )

    total_tokens = (
        input_tokens
        + output_tokens
    )

    estimated_cost_usd = calculate_cost(
        model=model,
        input_tokens=input_tokens,
        output_tokens=output_tokens,
        cached_tokens=cached_tokens,
    )

    return {
        "input_tokens": input_tokens,
        "uncached_input_tokens": uncached_input_tokens,
        "output_tokens": output_tokens,
        "cached_tokens": cached_tokens,
        "total_tokens": total_tokens,
        "estimated_cost_usd": estimated_cost_usd,
    }


# 6. Judge 실행
async def run_report_judge(
    *,
    client: LLMClient,
    summary: dict[str, Any],
    allowed_evidence: dict[str, Any],
    rule_results: list[dict[str, Any]],
    context_results: list[dict[str, Any]],
    evidence_policy: dict[str, Any],
    required_result: dict[str, Any],
    report_content: str,
    evidence_scores: list[dict[str, Any]],
    report_version: str | None = None,
    prompt: JudgePrompt | None = None,
) -> dict[str, Any]:
    """보고서의 결정론적 평가와 LLM 평가를 수행한다."""

    start_time = time.perf_counter()

    from app.report_prompts import MAX_REPORT_PROMPT_VERSION

    supported_versions = {
        f"v{version}"
        for version in range(
            1, MAX_REPORT_PROMPT_VERSION + 1
        )
    }

    if (
        report_version is not None
        and (
            not isinstance(report_version, str)
            or report_version not in supported_versions
        )
    ):
        raise ValueError(
            f"Unsupported report version: {report_version}"
        )

    # 6-1. Judge 시스템 프롬프트 준비
    if prompt is None:
        if report_version == "v16":
            prompt = load_judge_prompt(version=5)
        elif report_version == "v15":
            prompt = load_judge_prompt(version=4)
        elif report_version in ("v12", "v13", "v14"):
            prompt = load_judge_prompt(version=3)
        else:
            prompt = load_judge_prompt(version=2)

    if prompt.version == 5:
        compatible = report_version == "v16"
    elif prompt.version == 4:
        compatible = report_version in (
            "v12", "v13", "v14", "v15"
        )
    elif prompt.version == 3:
        compatible = report_version in (
            "v12", "v13", "v14"
        )
    else:
        compatible = report_version not in (
            "v12", "v13", "v14", "v15", "v16"
        )

    if not compatible:
        raise ValueError(
            "Incompatible report and Judge versions."
        )

    if prompt.version in (3, 4, 5):
        from app.report_interpretation_v2 import (
            build_control_report_context_v2,
        )

        final_context = build_control_report_context_v2(summary)

        if prompt.version == 5:
            from app.report_interpretation_v2 import (
                prepare_report_context_v16,
            )
            final_context = prepare_report_context_v16(final_context, summary)

        required_result = {
            key: value
            for key, value in final_context.items()
            if key not in {
                "observed_evidence",
                "consistency_issues",
            }
        }

        allowed_evidence = dict(
            required_result["required_evidence"]
        )

        rule_map = {}

        for key in (
            "active_hypothesis",
            "qualified_hypothesis",
        ):
            item = required_result.get(key)
            if item is not None:
                rule_map[item["rule_id"]] = item

        for key in ("findings", "independent_findings"):
            for item in required_result.get(key, []):
                rule_map[item["rule_id"]] = item

        rule_results = list(rule_map.values())
        context_results = []
        evidence_policy = {
            "version": "v12",
            "policy": "final_interpretation_context",
        }

        # Do not expose unrelated raw summary values.
        summary = dict(allowed_evidence)

    # 6-2. Judge 사용자 프롬프트 구성
    user_prompt = build_judge_user_prompt(
        summary=summary,
        allowed_evidence=allowed_evidence,
        rule_results=rule_results,
        context_results=context_results,
        evidence_policy=evidence_policy,
        required_result=required_result,
        report_content=report_content,
        evidence_scores=evidence_scores,
        judge_version=prompt.version,
    )

    # 6-3. Python 필수 근거 검증
    evidence_validator = (
        validate_required_evidence_v3
        if prompt.version in (3, 4, 5)
        else validate_required_evidence
    )

    required_evidence_check = evidence_validator(
        required_result=required_result,
        evidence_scores=evidence_scores,
    )

    body_number_check = None

    if prompt.version in (4, 5):
        body_number_check = evaluate_judge_v4_body(
            report_content,
            allowed_evidence,
        )

    # 6-4. 평가 실행 메타데이터
    metadata = {
        "report_version": report_version,
        "judge_model": client.model,
        "judge_prompt_version": prompt.label,
        "judge_prompt_fingerprint": prompt.fingerprint,
        "system_prompt_chars": len(
            prompt.system
        ),
        "user_prompt_chars": len(
            user_prompt
        ),
        "llm_call_attempts": 0,
        "llm_elapsed_seconds": None,
        "elapsed_seconds": None,
        "usage": None,
    }

    # 6-5. LLM Judge 호출
    llm_start_time = time.perf_counter()

    metadata["llm_call_attempts"] = 1

    try:
        result = await client.complete(
            prompt.system,
            user_prompt,
            JUDGE_OUTPUT_SCHEMA_V4
            if prompt.version in (4, 5)
            else JUDGE_OUTPUT_SCHEMA,
        )

    except (
        QuotaExceededError,
        FatalLLMError,
        RetryableLLMError,
    ) as error:
        metadata["llm_elapsed_seconds"] = (
            time.perf_counter()
            - llm_start_time
        )

        metadata["elapsed_seconds"] = (
            time.perf_counter()
            - start_time
        )

        if isinstance(
            error,
            QuotaExceededError,
        ):
            code = "QUOTA_EXCEEDED"

            message = (
                "Judge API 사용 한도를 초과했습니다."
            )

        else:
            code = "JUDGE_LLM_CALL_FAILED"

            message = (
                "Judge LLM 호출에 실패했습니다."
            )

        raise JudgeExecutionError(
            code,
            message,
            metadata,
        ) from None

    metadata["llm_elapsed_seconds"] = (
        time.perf_counter()
        - llm_start_time
    )

    # 6-6. 토큰 사용량 및 비용 계산
    try:
        metadata["usage"] = build_judge_usage(
            client.model,
            result.usage,
        )

    except JudgeExecutionError as error:
        metadata["elapsed_seconds"] = (
            time.perf_counter()
            - start_time
        )

        raise JudgeExecutionError(
            error.code,
            error.message,
            metadata,
        ) from None

    # 6-7. 반환 결과 검증
    try:
        # 빈 응답 검증
        if (
            not isinstance(result.text, str)
            or not result.text.strip()
        ):
            raise JudgeValidationError(
                "Judge가 빈 평가 결과를 반환했습니다."
            )

        # JSON 구조 및 자료형 검증
        output_model = (
            LLMJudgeOutputV4 if prompt.version in (4, 5)
            else LLMJudgeOutput
        )
        output = output_model.model_validate_json(
            result.text
        )

        # 실제 입력과 비교하여 참조 및 인용문 검증
        validate_judge_output(
            output,
            report_content=report_content,
            allowed_evidence=allowed_evidence,
            rule_results=rule_results,
            context_results=context_results,
            evidence_policy=evidence_policy,
            required_result=required_result,
        )

        if prompt.version in (4, 5):
            validate_judge_v4_consistency(output)
        elif prompt.version == 3:
            validate_judge_v3_consistency(output)

    except (
        ValidationError,
        JudgeValidationError,
    ):
        metadata["elapsed_seconds"] = (
            time.perf_counter()
            - start_time
        )

        raise JudgeExecutionError(
            "JUDGE_OUTPUT_CHECK_FAILED",
            "Judge 평가 결과가 검증 기준을 위반했습니다.",
            metadata,
        ) from None

    # 6-8. 종합 점수 계산
    score_summary = (
        calculate_judge_v4_score(output)
        if prompt.version in (4, 5)
        else calculate_judge_score(output)
    )

    # 6-9. 추가 검토 상태 구성
    review_builder = (
        build_review_status_v4
        if prompt.version in (4, 5)
        else build_review_status
    )
    review_status = review_builder(
        output,
        required_evidence_check,
    )

    if (
        body_number_check is not None
        and body_number_check["passed"] is not True
    ):
        review_status["review_reasons"].append(
            "BODY_NUMBER_CHECK_FAILED"
        )
        review_status["additional_review_required"] = True

    # 6-10. 전체 실행 시간 계산
    metadata["elapsed_seconds"] = (
        time.perf_counter()
        - start_time
    )

    # 6-11. 최종 평가 결과 반환
    return {
        "metadata": metadata,
        "deterministic_evaluation": {
            "required_evidence_check": (
                required_evidence_check
            ),
            **(
                {"body_number_check": body_number_check}
                if prompt.version in (4, 5)
                else {}
            ),
        },
        "judge_evaluation": output.model_dump(
            mode="json"
        ),
        "score_summary": score_summary,
        "review_status": review_status,
    }