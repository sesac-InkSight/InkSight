"""보고서 초안 생성: 요약표 → 프롬프트 → LLM 호출 → 출력 및 근거 점수 검사.

팀 공통 모듈을 그대로 쓴다.
- 설정: app/config.py load_settings
- LLM 호출: app/llm.py make_client / LLMClient.complete
- 재요청: SDK 자동 재시도는 끄고 이 모듈에서 한 곳에서 한다.

보고서만의 값:
- 기본 모델 gpt-6.1-terra(REPORT_MODEL), reasoning effort 없음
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

from .pricing import calculate_cost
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
REPORT_MODEL = "gpt-6.1-terra"

# 처음 요청 포함 최대 횟수
REPORT_MAX_ATTEMPTS = 2

# 429일 때 회사가 알려 준 대기 시간을 따르는 상한(초). Spring 시간 제한(200초) 안에 끝나야 한다
MAX_RETRY_AFTER = 60.0

# 보고서 생성 요청의 최대 출력 토큰
REPORT_MAX_TOKENS = 4096

FAKE_REPORT_MODEL = "fake-report"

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


def _merge_unavailable_indicators(
    item: dict[str, Any],
) -> list[str]:
    """기존 결측 지표와 제외 지표를 중복 없이 통합한다."""

    merged = []

    for field in (
        "unavailable_indicators",
        "excluded_indicators",
    ):

        paths = item.get(field, [])

        if not isinstance(paths, (list, tuple)):
            raise ValueError(
                f"{field}는 지표 경로 목록이어야 합니다."
            )

        for path in paths:

            if not isinstance(path, str) or not path.strip():
                raise ValueError(
                    f"{field}에 잘못된 지표 경로가 있습니다."
                )

            if path not in merged:
                merged.append(path)

    evidence = item.get("evidence", {})

    if not isinstance(evidence, dict):
        raise ValueError(
            "evidence는 객체여야 합니다."
        )

    if any(path in evidence for path in merged):
        raise ValueError(
            "사용 가능 근거와 사용 불가능 지표가 충돌합니다."
        )

    return merged


def prepare_v11_rule_results(
    rule_results: list[RuleResult],
    available_scores: dict[str, Any],
) -> list[dict[str, Any]]:
    """v11 규칙 결과의 근거와 결측 정보를 일치시킨다."""

    prepared = prepare_rule_results(
        rule_results,
        available_scores,
    )

    for item in prepared:

        item["unavailable_indicators"] = (
            _merge_unavailable_indicators(item)
        )

        if item["unavailable_indicators"]:

            item["matched"] = None
            item["interpretation"] = None
            item["review_required"] = True
            item["next_step"] = None

    return prepared


def prepare_v11_context_results(
    context_results: list[dict[str, Any]],
    available_scores: dict[str, Any],
) -> list[dict[str, Any]]:
    """v11 전문 지식 결과의 근거와 결측 정보를 일치시킨다."""

    scalar_paths = {
        "core.EA",
        "core.Adj D",
        "core.EB.left",
        "core.EB.right",
        "core.L",
        "core.R",
    }

    prepared = prepare_context_results(
        context_results,
        available_scores,
    )

    for original, item in zip(
        context_results,
        prepared,
        strict=True,
    ):

        original_evidence = original.get(
            "evidence",
            {},
        )

        if not isinstance(original_evidence, dict):

            raise ValueError(
                "evidence는 객체여야 합니다."
            )

        merge_item = dict(item)

        merge_item["excluded_indicators"] = [
            path
            for path in item["excluded_indicators"]
            if (
                path in scalar_paths
                or not isinstance(
                    original_evidence.get(path),
                    dict,
                )
            )
        ]

        item["unavailable_indicators"] = (
            _merge_unavailable_indicators(
                merge_item
            )
        )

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

        v12_marker = "[\ucd5c\uc885 \ub2e8\uacc4\ubcc4 \ud574\uc11d \uacb0\uacfc]\n"

        if user.startswith("{"):
            view = json.loads(user)
            if "기능별 해석" in view and "필수 수치" in view:
                from app.report_relations import label

                wording = {
                    "강한 정서를 효율적으로 처리하지 못해 감정에 압도된 상태. 의사결정 때의 주의집중 곤란, 충동적 사고나 행동의 가능성 증가, 현재 행동 조절의 불안정 가능성. 오래된 성격 특성이 아니라 일시적 상태": "현재 감정에 압도되어 그 결과 의사결정 때 집중하기 어렵고 충동적으로 행동할 수 있다. 현재 행동 조절의 불안정은 일시적 상태일 수 있다",
                    "낮은 EA와 높은 Lambda가 겹쳐 EA를 타당하게 볼 수 없음. EA와 Adj D에 기댄 통제능력 평가를 하지 않음. 통제능력이 높다는 뜻도 낮다는 뜻도 아님": "낮은 EA와 높은 Lambda가 겹치기 때문에 EA를 신뢰하기 어렵다. 전반적인 통제능력 수준의 판단은 유보한다",
                    "억제·차단에 상당한 에너지 소모": "감정을 억제하는 데 상당한 에너지를 쓸 수 있다",
                    "자극 과다 시 감당하기 어려운 상태에 빠질 위험": "자극이 지나치면 감당하기 어려울 위험이 높다",
                    "평소의 통제능력은 이 결과로 판단하지 않음": "평소 통제능력에 대한 판단은 유보한다",
                    "현재 통제 문제의 절대 위험": "현재 통제 문제의 가능성이 매우 높다",
                    "내적 요구가 많은 편은 아님": "내적 요구가 많지 않다",
                    "요구가 적다면 Adj D가 통제 능력을 과대평가": "내적 요구가 적은 경우에는 Adj D가 통제 능력을 과대평가할 수 있다",
                    "내적 요구가 보통 수준을 웃돎": "내적 요구가 보통보다 많다",
                    "만성적 자극 과다. 통제력과 스트레스 대처 능력이 기대에 못 미침": "지속적으로 자극이 지나쳐 통제력이 약할 수 있다",
                    "수치상 요구가 자원을 웃돎": "내적 요구가 자원을 넘어선다",
                    "제한된 자원에 비해 요구가 과중해 통제가 약해질 수 있음": "자원이 부족한 반면 내적 요구가 많아 통제력이 약할 수 있다",
                    "평소에 상황적 부담이 추가됨": "최근 상황적 스트레스가 더해졌다",
                    "현재 내성이 평소보다 낮아짐": "현재 통제력이 평소보다 약할 수 있다",
                    "양수 Adj D는 낮은 요구에 따른 과대추정일 수 있음": "내적 요구가 적기 때문에 Adj D가 높게 나왔을 수 있다",
                    "전반적인 통제능력 수준은 확정 불가": "전반적인 통제능력 수준의 판단은 유보한다",
                }
                claims = []
                for roles in view["기능별 해석"].values():
                    for rows in roles.values():
                        for row in rows:
                            if "핵심" not in row:
                                continue
                            condition = row.get("조건", "").replace(". ", ", ")
                            for claim in row["핵심"]:
                                level, _, phrase = claim.partition("·")
                                phrase = wording.get(phrase, phrase).replace("3배", "세 배")
                                for sentence in phrase.split(". "):
                                    claims.append(" ".join(filter(None, (condition, sentence, level if level != "명시" else ""))))
                            claims.extend(row.get("한계", []))
                            for key in ("검토 후 관련성이 낮을 때", "두 관련성이 모두 낮을 때", "한쪽만 낮고 다른 쪽은 미확인", "미확인 시"):
                                if key in row:
                                    claims.append(f"{key} {row[key]}")
                scores = view["필수 수치"]
                content = ". ".join(claims + [f"{label(k)}={v}" for k, v in scores.items()])
                sample = {"content": content, "evidenceScores": [{"section": "테스트 근거",
                          "scores": [{"name": k, "value": v} for k, v in scores.items()]}]}
                return LLMResult(json.dumps(sample, ensure_ascii=False), {"input": len(user), "output": 30})

        if v12_marker in user:
            evidence_marker = "[\uc0ac\uc6a9 \uac00\ub2a5\ud55c \uadfc\uac70 \uc9c0\ud45c]\n"

            _, marker, evidence_text = user.partition(
                evidence_marker
            )

            if not marker:
                raise output_check_failed('v12 필수 근거 입력 구간이 누락되었습니다.')

            try:
                available_scores, end = (
                    json.JSONDecoder().raw_decode(
                        evidence_text.lstrip()
                    )
                )

                remaining = evidence_text.lstrip()[end:].lstrip()

                if not remaining.startswith(v12_marker):
                    raise output_check_failed('v12 최종 해석 결과 입력 구간이 누락되었습니다.')

                context_text = remaining[len(v12_marker):]

                control_context, _ = (
                    json.JSONDecoder().raw_decode(
                        context_text.lstrip()
                    )
                )

            except json.JSONDecodeError:
                raise output_check_failed('v12 입력 JSON 형식이 올바르지 않습니다.') from None

            if (
                not isinstance(available_scores, dict)
                or not available_scores
                or not isinstance(control_context, dict)
            ):
                raise output_check_failed('v12 입력 데이터 구조가 올바르지 않습니다.')

            required = control_context.get("required_evidence")

            if (
                not isinstance(required, dict)
                or set(required) != set(available_scores)
            ):
                raise output_check_failed('v12 필수 근거 경로가 일치하지 않습니다.')

            for name, expected in required.items():
                actual = available_scores[name]

                if (
                    type(expected) is not type(actual)
                    or expected != actual
                ):
                    raise output_check_failed('v12 필수 근거 값 또는 자료형이 일치하지 않습니다.')

            labels = {
                "core.Adj D": "Adj D",
                "core.EA": "EA",
                "core.EB.left": "EB (M)",
                "core.EB.right": "EB (WSumC)",
                "core.L": "Lambda",
                "core.R": "R",
                "core.Adj es": "Adj es",
                "core.D": "D",
                "core.es": "es",
                "core.eb.left": "eb (FM+m)",
                "core.eb.right": "eb (right)",
                "core.FM": "FM",
                "core.SumC'": "SumC'",
                "core.SumV": "SumV",
                "core.SumT": "SumT",
                "specialIndices.CDI.score": "CDI",
            }

            if any(name not in labels for name in required):
                raise output_check_failed('v12 지원 범위에 없는 근거 지표입니다.')

            score_text = ", ".join(
                f"{labels[name]}={value}"
                for name, value in required.items()
            )

            sample = {
                "content": (
                    "\ud14c\uc2a4\ud2b8\uc6a9 \ubcf4\uace0\uc11c. "
                    "\uc784\uc0c1\uc801 \ud574\uc11d\uc740 \ud3ec\ud568\ud558\uc9c0 \uc54a\uc74c. "
                    + score_text
                ),
                "evidenceScores": [
                    {
                        "section": "\ud14c\uc2a4\ud2b8 \uadfc\uac70",
                        "scores": [
                            {"name": name, "value": value}
                            for name, value in required.items()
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

        # 기존 버전은 첫 번째 지표를 테스트용 근거로 사용한다.
        name, value = next(iter(available_scores.items()))

        selected_scores = [
            {
                "name": name,
                "value": value,
            }
        ]

        # v11은 사용 가능한 필수 근거를 모두 반환한다.
        plan_marker = "[서버 검증 해석 계획]\n"
        required_marker = "[필수 근거 추출 결과]\n"

        if plan_marker in remaining_text:

            _, marker, required_text = remaining_text.partition(
                required_marker
            )

            if not marker:
                raise output_check_failed(
                    "가짜 LLM이 필수 근거 추출 결과를 찾지 못했습니다."
                )

            try:
                required_result, _ = json.JSONDecoder().raw_decode(
                    required_text.lstrip()
                )
            except json.JSONDecodeError:
                raise output_check_failed(
                    "가짜 LLM이 필수 근거 추출 결과를 읽지 못했습니다."
                ) from None

            if not isinstance(required_result, dict):
                raise output_check_failed(
                    "가짜 LLM의 필수 근거 추출 결과 형식이 올바르지 않습니다."
                )

            required_evidence = required_result.get(
                "required_evidence"
            )

            unavailable_paths = required_result.get(
                "unavailable_paths"
            )

            if (
                not isinstance(required_evidence, dict)
                or not isinstance(unavailable_paths, list)
                or any(
                    not isinstance(path, str)
                    for path in unavailable_paths
                )
            ):
                raise output_check_failed(
                    "가짜 LLM의 필수 근거 형식이 올바르지 않습니다."
                )

            required_scores = []

            for name, value in required_evidence.items():

                if (
                    name not in available_scores
                    or name in unavailable_paths
                ):
                    raise output_check_failed(
                        "가짜 LLM의 필수 근거를 사용할 수 없습니다."
                    )

                expected = available_scores[name]

                if (
                    type(value) is not type(expected)
                    or value != expected
                ):
                    raise output_check_failed(
                        "가짜 LLM의 필수 근거값이 일치하지 않습니다."
                    )

                required_scores.append(
                    {
                        "name": name,
                        "value": expected,
                    }
                )

            if required_scores:
                selected_scores = required_scores

            else:
                # 필수 근거가 모두 결측이면 일반 근거를 사용한다.
                fallback_scores = [
                    {
                        "name": name,
                        "value": value,
                    }
                    for name, value in available_scores.items()
                    if name not in unavailable_paths
                ]

                if not fallback_scores:
                    raise output_check_failed(
                        "가짜 LLM이 사용할 수 있는 근거가 없습니다."
                    )

                selected_scores = fallback_scores[:1]

        sample = {
            "content": (
                "가짜 LLM: 실제 요약표의 지표를 사용한 "
                "테스트용 보고서입니다. 임상적 해석은 포함하지 않습니다."
            ),
            "evidenceScores": [
                {
                    "section": "테스트 근거",
                    "scores": selected_scores,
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
            cache_write_tokens=usage.get("cache_write", 0),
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
    *,
    control_material: str = "base",
) -> ReportDraftResponse:

    # "refined"부터 "refined4"까지와 "composed"는 개선 후보이다. 운영 경로는 값을 넘기지 않으므로 기존 자료를 쓴다.
    if control_material == "g":
        if prompt.version != 21:
            raise ValueError("G requires report prompt v21")
        try:
            return await asyncio.wait_for(
                g_report_draft(request, client, prompt, s), timeout=G_REQUEST_TIMEOUT_SECONDS
            )
        except asyncio.TimeoutError:
            raise llm_call_failed() from None

    if control_material not in ("base", "refined", "refined2", "refined3", "refined4", "composed") or (
        control_material != "base" and prompt.version != 16
    ):
        raise ValueError("Unsupported control material")

    # v1~v6의 기존 정책은 유지하고 v7부터 null 근거를 제외한다.
    try:
        summary_json = json.dumps(
            request.summary,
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

    include_null = prompt.version < 7

    # 검증기와 동일한 기준으로 사용 가능한 근거 지표를 추출한다.
    available_scores = flatten_summary(
        request.summary,
        include_null=include_null,
    )

    # v11에서는 해석 계획의 지표별 유효성 기준을 적용한다.
    if prompt.version == 11:
        from app.report_interpretation import (
            filter_control_plan_evidence,
        )

        available_scores = filter_control_plan_evidence(
            available_scores,
        )

    # 사용할 수 있는 근거가 없으면 LLM을 호출하지 않는다.
    ea_eb_mismatch = False
    internal_evidence: dict[str, Any] = {}
    writing_context = writing_request = None

    if prompt.version in (12, 13, 14, 15, 16):
        from app.report_interpretation_v2 import (
            build_control_report_context_v2,
        )

        try:
            control_context = build_control_report_context_v2(
                request.summary
            )

            if prompt.version == 16:
                from app.report_interpretation_v2 import (
                    prepare_report_context_v16,
                )
                control_context = prepare_report_context_v16(
                    control_context, request.summary
                )

                if control_material == "refined":
                    from app.report_control_material import (
                        refine_control_context,
                    )
                    control_context = refine_control_context(
                        control_context, request.summary
                    )

                elif control_material == "refined2":
                    from app.report_control_material_v2 import (
                        refine_control_context_v2,
                    )
                    control_context = refine_control_context_v2(
                        control_context, request.summary
                    )

                elif control_material == "refined3":
                    from app.report_control_material_v3 import (
                        refine_control_context_v3,
                    )
                    control_context = refine_control_context_v3(
                        control_context, request.summary
                    )

                elif control_material == "refined4":
                    from app.report_control_material_v4 import (
                        load_control_material_v4,
                        refine_control_context_v4,
                        writing_view,
                    )
                    control_context = refine_control_context_v4(
                        control_context, request.summary
                    )
                    material_v4 = load_control_material_v4()
                    # 내부 판단용 지표는 LLM에 주지 않고 응답의 근거 목록에만 남긴다.
                    internal_evidence = control_context.pop("internal_evidence")
                    writing_context = writing_view(control_context)
                    writing_request = material_v4["writing_request"]

                elif control_material == "composed":
                    from app.report_control_material_v4 import (
                        refine_control_context_v4,
                    )
                    control_context = refine_control_context_v4(
                        control_context, request.summary
                    )

            elif prompt.version == 15:
                from app.report_interpretation_v2 import (
                    prepare_report_context_v15,
                )
                control_context = prepare_report_context_v15(
                    control_context
                )

            available_scores = dict(
                control_context["required_evidence"]
            )

            if not available_scores and any(
                issue.get("code") == "EA_EB_MISMATCH"
                for issue in control_context.get(
                    "consistency_issues", []
                )
            ):
                ea_eb_mismatch = True

            control_context = {
                key: value
                for key, value in control_context.items()
                if key not in {
                    "observed_evidence",
                    "consistency_issues",
                }
            }

        except Exception as e:
            log.error(
                "report exam=%s v12 RAG preparation failed: %s",
                request.examId,
                type(e).__name__,
            )
            raise rag_preparation_failed() from None

    if not available_scores:
        if ea_eb_mismatch:
            raise output_check_failed(
                "EA와 EB 구성값의 합이 일치하지 않으며, "
                "보고서를 작성할 수 있는 다른 해석 근거가 부족합니다. "
                "요약표의 EA와 EB 점수를 확인해 주세요."
            )

        raise output_check_failed(
            "요약표에 사용할 수 있는 근거 지표가 없습니다."
        )

    # 유효하지 않은 JSON 값이 포함된 요약표는 LLM에 전달하지 않는다.
    try:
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


    if control_material == "composed":
        # LLM을 부르지 않는다. 서버가 확정 문장으로 본문을 만든다.
        return composed_report_draft(control_context, request.examId)

    # v7에서는 해석 규칙 판단과 전문 지식 검색 결과를 추가한다.
    if prompt.version in (12, 13, 14, 15, 16):
        user_prompt = build_user_prompt(
            summary="{}",
            allowed_evidence=allowed_evidence_json,
            version=prompt.version,
            control_context=json.dumps(
                writing_context or control_context,
                ensure_ascii=False,
                indent=2,
                allow_nan=False,
            ),
            writing_request=writing_request,
        )

    elif prompt.version >= 7:

        try:
            rule_results = evaluate_control(
                request.summary,
            )

            context_results = retrieve_control_context(
                request.summary,
            )

            if prompt.version == 11:
                prepared_rules = prepare_v11_rule_results(
                    rule_results,
                    available_scores,
                )

                prepared_contexts = prepare_v11_context_results(
                    context_results,
                    available_scores,
                )

            else:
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

            # v10과 v11에서는 필수 근거 정책을 적용한다.
            required_prompt_kwargs = {}

            if prompt.version in (10, 11):
                from app.report_evidence import (
                    load_control_evidence_policy,
                    collect_required_evidence,
                )

                evidence_policy = load_control_evidence_policy()

                context_ids = [
                    context["knowledge_id"]
                    for context in prepared_contexts
                ]

                required_result = collect_required_evidence(
                    policy=evidence_policy,
                    rule_results=prepared_rules,
                    context_ids=context_ids,
                    allowed_evidence=available_scores,
                )

                required_prompt_kwargs["required_result"] = json.dumps(
                    required_result,
                    ensure_ascii=False,
                    indent=2,
                    allow_nan=False,
                )

            if prompt.version == 11:
                from app.interpretation_rules import KNOWLEDGE_DIR
                from app.report_retriever import load_context_knowledge
                from app.report_interpretation import (
                    load_control_interpretation_policy,
                    build_control_interpretation_plan,
                    validate_control_plan_evidence_consistency,
                    validate_control_plan_integrity,
                )

                interpretation_policy = (
                    load_control_interpretation_policy()
                )

                context_knowledge = load_context_knowledge(
                    KNOWLEDGE_DIR / "control_context.json"
                )

                interpretation_plan = build_control_interpretation_plan(
                    policy=interpretation_policy,
                    context_knowledge=context_knowledge,
                    allowed_evidence=available_scores,
                )

                validate_control_plan_evidence_consistency(
                    allowed_evidence=available_scores,
                    required_result=required_result,
                    interpretation_plan=interpretation_plan,
                )

                validate_control_plan_integrity(
                    policy=interpretation_policy,
                    context_knowledge=context_knowledge,
                    allowed_evidence=available_scores,
                    interpretation_plan=interpretation_plan,
                )

                required_prompt_kwargs["interpretation_plan"] = json.dumps(
                    interpretation_plan,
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
            **required_prompt_kwargs,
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

    if prompt.version in (12, 13, 14, 15, 16):
        validated_output = validate_v12_report_output(
            validated_output,
            available_scores,
            control_context,
            require_all=prompt.version in (15, 16),
        )

    elif prompt.version == 11:
        # 프롬프트 생성에 실제 사용한 근거와 필수 근거를 검증한다.
        validate_v11_report_output(
            validated_output,
            available_scores,
            required_result,
        )

    else:
        # 기존 버전의 근거 점수 검증 정책은 유지한다.
        validate_evidence_scores(
            validated_output,
            request.summary,
            include_null=include_null,
        )

    # v11부터는 팀의 버전별 검사를 그대로 쓴다
    if prompt.version < 11:
        validate_body_numbers(validated_output.content, request.summary)


    evidence_sections = drop_repeated_scores(validated_output.evidenceScores)
    if internal_evidence:
        # 본문에 적지 않은 판단 근거도 추적할 수 있게 서버가 원본 값으로 덧붙인다.
        evidence_sections.append(EvidenceSection(
            section=material_v4["internal_section"],
            scores=[{"name": name, "value": value} for name, value in internal_evidence.items()],
        ))

    return ReportDraftResponse(
        content=validated_output.content,
        evidenceScores=evidence_sections,
        model=client.model,
        # 해석 자료가 다르면 버전 표시도 달라야 Judge가 기존 자료로 채점하지 않는다.
        promptVersion=(
            prompt.label + {"refined3": "-cm3", "refined4": "-cm4"}.get(control_material, "")
        ),
    )

def composed_report_draft(refined: dict[str, Any], exam_id: int) -> ReportDraftResponse:
    """서버가 조립한 보고서를 기존 응답 형식으로 돌려준다."""
    from app.report_composer import COMPOSER_MODEL, COMPOSER_VERSION, compose_control_report
    from app.report_control_material_v4 import load_control_material_v4

    try:
        content, body, internal, _ = compose_control_report(refined)
    except Exception as e:
        # 등록되지 않은 문장이나 빠진 소견이 있으면 일부만 담은 보고서를 내지 않는다.
        log.error("report exam=%s 서버 문장 조립 실패: %s: %s", exam_id, type(e).__name__, e)
        raise rag_preparation_failed() from None

    def section(name, evidence):
        return EvidenceSection(section=name, scores=[{"name": k, "value": v} for k, v in evidence.items()])

    sections = []
    if body:
        # LLM 보고서에 쓰는 숫자, 내부 정보 검사도 그대로 통과해야 한다.
        output = validate_v12_report_output(
            LLMReportOutput(content=content, evidenceScores=[section("통제와 스트레스 내성", body)]),
            body, {**refined, "required_evidence": body}, require_all=True)
        sections += output.evidenceScores
    if internal:
        sections.append(section(load_control_material_v4()["internal_section"], internal))

    return ReportDraftResponse(content=content, evidenceScores=sections,
                               model=COMPOSER_MODEL, promptVersion=COMPOSER_VERSION)


def validate_v11_report_output(
    output: LLMReportOutput,
    available_scores: dict[str, Any],
    required_result: dict[str, Any],
) -> None:
    """v11 보고서의 근거 및 내부 구현 정보 노출을 검증한다."""
    import re

    from app.report_evidence import validate_required_evidence

    if not output.content.strip():
        raise output_check_failed(
            "AI 보고서 본문이 비어 있습니다."
        )

    if not output.evidenceScores:
        raise output_check_failed(
            "AI 보고서에 근거 점수가 없습니다."
        )

    seen_paths = set()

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
                    "AI 보고서에 사용 불가능한 근거 지표가 포함되어 있습니다."
                )

            expected = available_scores[score.name]

            if (
                type(score.value) is not type(expected)
                or score.value != expected
            ):
                raise output_check_failed(
                    "AI 보고서의 근거값 또는 자료형이 원본과 일치하지 않습니다."
                )

            if score.name in seen_paths:
                raise output_check_failed(
                    "AI 보고서에 중복된 근거 지표가 포함되어 있습니다."
                )

            seen_paths.add(score.name)

    coverage = validate_required_evidence(
        required_result,
        [
            section.model_dump()
            for section in output.evidenceScores
        ],
    )

    if (
        coverage["missing_paths"]
        or coverage["mismatched_paths"]
        or coverage["duplicate_paths"]
    ):
        raise output_check_failed(
            "AI 보고서에 필수 근거가 누락되었거나 일치하지 않습니다."
        )

    unavailable_paths = set(
        required_result["unavailable_paths"]
    )

    if seen_paths & unavailable_paths:
        raise output_check_failed(
            "AI 보고서에 결측된 필수 근거가 포함되어 있습니다."
        )

    import unicodedata

    def normalize_exposure_text(text: str) -> str:
        normalized = unicodedata.normalize("NFKC", text)

        normalized = "".join(
            char
            for char in normalized
            if unicodedata.category(char) != "Cf"
        )

        normalized = re.sub(
            r"\\(?=[_.\-])",
            "",
            normalized,
        )

        normalized = re.sub(r"\s+", " ", normalized)
        normalized = re.sub(r"\s*\.\s*", ".", normalized)

        return normalized.casefold().strip()

    internal_paths = (
        set(available_scores)
        | unavailable_paths
        | {
            "core.EA",
            "core.Adj D",
            "core.EB",
            "core.EB.left",
            "core.EB.right",
            "core.L",
            "core.Lambda",
            "core.R",
        }
    )

    internal_fields = (
        "evidenceScores",
        "required_evidence",
        "required_paths",
        "unavailable_paths",
        "unavailable_indicators",
        "excluded_indicators",
        "condition_results",
        "item_results",
        "review_requirements",
        "interpretation_limits",
        "normative_policy",
        "unavailable_policy",
        "clinical_review_status",
        "automatic_normative_interpretation",
        "response_count_thresholds_available",
        "thresholds_available",
        "review_required",
        "verification_status",
        "source_verified",
        "knowledge_id",
        "rule_id",
        "policy_id",
        "condition_id",
        "promptVersion",
        "retrieval_method",
        "hybrid_context",
        "semantic_context",
        "interpretation_plan",
        "required_result",
        "allowed_evidence",
        "on_matched",
        "on_not_matched",
        "on_unknown",
    )

    def contains_token(text: str, token: str) -> bool:
        pattern = (
            r"(?<![A-Za-z0-9_])"
            + re.escape(normalize_exposure_text(token))
            + r"(?![A-Za-z0-9_])"
        )

        return re.search(pattern, text) is not None

    def validate_exposure(text: str) -> None:
        normalized = normalize_exposure_text(text)

        for path in internal_paths:
            if "." not in path:
                continue

            if contains_token(normalized, path):
                raise output_check_failed(
                    "AI 보고서에 내부 지표 경로가 포함되어 있습니다."
                )

        if re.search(
            r"(?<![A-Za-z0-9_])"
            r"control[\W_]*"
            r"(?:(?:context|policy|condition)[\W_]*)?"
            r"[0-9]+"
            r"(?![A-Za-z0-9_])",
            normalized,
        ):
            raise output_check_failed(
                "AI 보고서에 내부 식별자가 포함되어 있습니다."
            )

        for field in internal_fields:
            if contains_token(normalized, field):
                raise output_check_failed(
                    "AI 보고서에 내부 필드명이 포함되어 있습니다."
                )

        matched_check = re.sub(
            r"\bmatched\s+(?:to|with|by|against)\b",
            "",
            normalized,
        )

        if contains_token(matched_check, "matched"):
            raise output_check_failed(
                "AI 보고서에 내부 필드명이 포함되어 있습니다."
            )

    validate_exposure(output.content)

    for section in output.evidenceScores:
        validate_exposure(section.section)


def validate_v12_report_output(
    output,
    available_scores,
    control_context,
    *,
    require_all=False,
):
    import math
    import re

    def same_value(expected, actual):
        if type(expected) is bool or type(actual) is bool:
            return (
                type(expected) is type(actual)
                and expected == actual
            )

        if (
            type(expected) in (int, float)
            and type(actual) in (int, float)
        ):
            if type(expected) is float and not math.isfinite(expected):
                return False

            if type(actual) is float and not math.isfinite(actual):
                return False

            return expected == actual

        return (
            type(expected) is type(actual)
            and expected == actual
        )

    required = control_context["required_evidence"]

    if not required or set(required) != set(available_scores):
        raise output_check_failed('필수 근거와 허용 근거의 구성이 일치하지 않습니다.')

    for name, value in required.items():
        if not same_value(value, available_scores[name]):
            raise output_check_failed('필수 근거와 허용 근거의 값이 일치하지 않습니다.')

    payload = output.model_dump()
    seen = set()

    for section in payload["evidenceScores"]:
        for score in section["scores"]:
            name = score["name"]

            if name not in available_scores:
                raise output_check_failed('허용되지 않은 근거 지표가 반환되었습니다.')

            if name in seen:
                raise output_check_failed('중복된 근거 지표가 반환되었습니다.')

            expected = available_scores[name]

            if not same_value(expected, score["value"]):
                raise output_check_failed('반환된 근거 지표의 값 또는 자료형이 올바르지 않습니다.')

            score["value"] = expected
            seen.add(name)

    if seen != set(required):
        raise output_check_failed('필수 근거 지표가 누락되었습니다.')

    canonical_output = type(output).model_validate(payload)

    validate_v11_report_output(
        canonical_output,
        available_scores,
        {
            "required_evidence": required,
            "unavailable_paths": [],
        },
    )

    internal_fields = {
        "discarded_hypothesis",
        "finding_role",
        "hypothesis_action",
        "required_in_report",
        "hypothesis_status",
        "initial_hypothesis",
        "active_hypothesis",
        "qualified_hypothesis",
        "conditional_hypothesis",
        "source_printed_pages",
        "independent_findings",
        "recent_control",
        "observed_evidence",
        "consistency_issues",
        "stopped_at_step",
        "control_context",
        "schema_version",
        "indicator_only",
        "stop_cluster",
        "provisional",
        "supported",
        "reassess",
        "revised",
        "discarded",
        "abandoned",
        "undetermined",
    }

    if "writer_only" in control_context:
        internal_fields.add("writer_only")

    internal_paths = {
        "core.Adj D",
        "core.EA",
        "core.EB.left",
        "core.EB.right",
        "core.L",
        "core.R",
        "core.Adj es",
        "core.D",
        "core.es",
        "core.eb.left",
        "core.eb.right",
        "core.FM",
        "core.SumC'",
        "core.SumV",
        "core.SumT",
        "specialIndices.CDI.score",
    }

    internal_paths.update(
        control_context.get("unavailable_paths", [])
    )

    def normalize(text):
        text = normalize_v12_validation_text(text)
        text = re.sub(r"\s*\.\s*", ".", text)
        return text.casefold()

    texts = [payload["content"]]

    texts.extend(
        section["section"]
        for section in payload["evidenceScores"]
    )

    for value in texts:
        normalized = normalize(value)

        for token in internal_fields | internal_paths:
            pattern = (
                r"(?<![A-Za-z0-9_])"
                + re.escape(normalize(token))
                + r"(?![A-Za-z0-9_])"
            )

            if re.search(pattern, normalized):
                raise output_check_failed('보고서에 내부 정보가 포함되었습니다.')

    validate_v12_body_numbers(
        canonical_output.content,
        available_scores,
        require_all=require_all,
    )

    return canonical_output


def validate_v12_body_numbers(content, allowed_evidence, *, require_all=False):
    import re
    from decimal import Decimal

    labels = {
        "Adj D": "core.Adj D",
        "Adj es": "core.Adj es",
        "EA": "core.EA",
        "Lambda": "core.L",
        "람다": "core.L",
        "람다값": "core.L",
        "람다 값": "core.L",
        "L": "core.L",
        "R": "core.R",
        "D": "core.D",
        "es": "core.es",
        "FM": "core.FM",
        "SumC'": "core.SumC'",
        "SumV": "core.SumV",
        "SumT": "core.SumT",
        "CDI": "specialIndices.CDI.score",
        "DEPI": "specialIndices.DEPI.score",
        "EB(M)": "core.EB.left",
        "EB의 M": "core.EB.left",
        "EB의 WSumC": "core.EB.right",
        "EB(WSumC)": "core.EB.right",
        "EB 왼쪽": "core.EB.left",
        "EB 오른쪽": "core.EB.right",
        "eb 왼쪽": "core.eb.left",
        "eb 오른쪽": "core.eb.right",
        "eb(FM+m)": "core.eb.left",
        "eb(right)": "core.eb.right",
    }

    if require_all:
        labels.update({
            "SumY": "core.SumY",
            "m": "core.m",
            "Afr": "affect.Afr",
            "Zd": "mediation.Zd",
            "EB (M)": "core.EB.left",
            "EB (WSumC)": "core.EB.right",
            "eb (FM+m)": "core.eb.left",
            "eb (right)": "core.eb.right",
        })

    # 쌍의 한쪽을 이름만 쓴 표기("WSumC는 4.5"). 근거에 그 쌍이 있을 때만 읽는다.
    for name, path in (
        ("WSumC", "core.EB.right"),
        ("FM+m", "core.eb.left"),
        ("SumShading", "core.eb.right"),
        ("Pure C", "affect.Pure C"),
        ("M-", "ideation.M-"),
        ("Mnone", "ideation.Mnone"),
    ):
        if path in allowed_evidence:
            labels[name] = path

    if require_all:
        content = content.replace("\u2032", "'")
        content = content.replace("\u02b9", "'")

    text = normalize_v12_validation_text(content)
    text = re.sub(r"[\u2010-\u2015\u2212](?=\s*\d)", "-", text)
    # "EB 왼쪽은 3, 오른쪽은 4.5", "EB는 M이 3"처럼 쌍 이름을 한 번만 쓴 표기
    text = re.sub(r"\b(EB|eb)( 왼쪽[^.]{0,20}?, )오른쪽", r"\1\2\1 오른쪽", text)
    text = re.sub(r"\bEB[는은] M(?![A-Za-z])", "EB의 M", text)

    number = (
        r"[+-]?(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)"
        r"(?![0-9]|\.[0-9])"
    )

    # 이름과 숫자 사이의 말("EA(경험 접근) 지표의 값은 약 7.5").
    # "지표 2개"는 개수라서, 지표·지수·수준은 조사나 "값"이 붙을 때만 건너뛴다.
    connector = (
        r"(?:\s*\([^0-9()]*\))?"
        r"\s*(?:(?:이)?라는\s*)?(?:의\s*)?"
        r"(?:(?:(?:지표|지수|수준)(?=\s*(?:의|값|에서|은|는|이|가|도|=|:|\(|\|))|"
        r"원점수|점수|수치|값|총점|비율|두\s*구성값)\s*(?:의\s*)?)*"
        r"(?:에서|은|는|이|가|도|=|:|\(|\|)?\s*"
        r"(?:(?:약|실제로|각각|총)\s*)*"
    )

    # 숫자 뒤 단위("14개 이상"). "개 구성값"의 "개"는 남긴다.
    unit = r"^(?:점|회|개(?!\s*구성))\s*"

    def is_non_observed(suffix):
        suffix = re.sub(unit, "", suffix.lstrip())

        if re.match(
            r"(?:이라면|라면|이면|일\s*(?:때|경우)|"
            r"인\s*경우|이었다면|"
            r"이라고\s*(?:가정|볼\s*수\s*없)|"
            r"이거나|"
            r"(?:이|가|은|는)\s*아니|"
            r"(?:으)?로\s*나타나지\s*않)",
            suffix,
        ):
            return True

        comparison = re.sub(
            r"^(?:을|를|에)?\s*", "", suffix
        )

        if re.match(
            r"(?:미만|이상|이하|초과|보다|"
            r"기준|넘|도달하지\s*않|"
            r"미치지\s*못|"
            r"차적|차원|차|단계|가지|번째|"
            r"개\s*(?:구성값|구성요소))",
            comparison,
        ):
            return True

        if re.match(
            r"(?:에서|부터|~|∼|–)\s*[+-]?\d",
            suffix,
        ):
            return True

        if re.match(
            r"(?:[+*/=]|-)\s*[+-]?\d",
            suffix,
        ):
            return True

        return False

    seen_paths = set()

    def check_value(path, value):
        if path not in allowed_evidence:
            raise output_check_failed(
                "보고서 본문에 허용되지 않은 지표 수치가 포함되었습니다."
            )

        if Decimal(value) != Decimal(str(allowed_evidence[path])):
            raise output_check_failed(
                "보고서 본문의 지표 수치가 원본 근거와 일치하지 않습니다."
            )

        seen_paths.add(path)

    # EB and eb paired values.

    pair_pattern = (
        r"(?<![A-Za-z0-9_.])"
        r"(?P<label>EB|eb)"
        + connector
        + r"(?P<left>" + number + r")"
        + (
            r"\s*(?:[:：]|대|과|와)\s*"
            if require_all
            else r"\s*[:：]\s*"
        )
        + r"(?P<right>" + number + r")"
    )

    for match in re.finditer(pair_pattern, text):
        label = match.group("label")

        if require_all:
            suffix = text[match.end():].lstrip()

            if re.match(r"[:：]\s*[+-]?\d", suffix):
                raise output_check_failed(
                    "보고서 본문의 지표 수치가 원본 근거와 일치하지 않습니다."
                )

            if is_non_observed(suffix):
                continue

        check_value(
            f"core.{label}.left",
            match.group("left"),
        )
        check_value(
            f"core.{label}.right",
            match.group("right"),
        )

    alternatives = "|".join(
        re.escape(label)
        for label in sorted(labels, key=len, reverse=True)
    )

    pattern = (
        r"(?<![A-Za-z0-9_.])"
        r"(?P<label>" + alternatives + r")"
        r"(?![A-Za-z0-9_])"
        + connector
        + r"(?P<number>" + number + r")"
    )

    for match in re.finditer(pattern, text):
        label = match.group("label")
        indicator = labels[label]

        prefix = text[:match.start()]
        suffix = re.sub(unit, "", text[match.end():].lstrip())

        if label in {"D", "es"}:
            if re.search(r"Adj\s+$", prefix):
                continue

        if require_all and is_non_observed(suffix):
            continue

        # Comparisons, ranges, ordinals and arithmetic
        # are not direct assertions of observed values.

        comparison_suffix = re.sub(
            r"^(?:을|를|에)?\s*",
            "",
            suffix,
        )

        if re.match(
            r"(?:미만|이상|이하|초과|보다|"
            r"차적|차원|차|단계|가지|번째|"
            r"넘지\s*않|미치지\s*못|"
            r"개\s*(?:구성값|구성요소))",
            comparison_suffix,
        ):
            continue

        if re.match(
            r"(?:에서|부터|~|∼|–)\s*[+-]?\d",
            suffix,
        ):
            continue

        if re.match(
            r"(?:[+*/=]|-)\s*[+-]?\d",
            suffix,
        ):
            continue

        if re.match(
            r"(?:이라면|라면|인\s*경우|"
            r"이\s*아니|가\s*아니|이\s*아닌|가\s*아닌)",
            suffix,
        ):
            continue

        check_value(
            indicator,
            match.group("number"),
        )

    if require_all:
        missing_paths = set(allowed_evidence) - seen_paths

        if missing_paths:
            raise output_check_failed(
                "보고서 본문에 필수 근거 지표의 실제 수치가 누락되었습니다."
            )

    return seen_paths



def normalize_v12_validation_text(text):
    import re
    import unicodedata

    text = unicodedata.normalize("NFKC", text)

    text = "".join(
        char for char in text
        if unicodedata.category(char) != "Cf"
        and not 0xFE00 <= ord(char) <= 0xFE0F
        and not 0xE0100 <= ord(char) <= 0xE01EF
    )

    text = text.replace("\u2212", "-")
    text = text.replace("\u2019", "'")
    text = re.sub(r"\\([._*`])", r"\1", text)
    text = text.replace("*", "").replace("`", "")
    text = re.sub(r"(?<!\w)_+|_+(?!\w)", "", text)

    return re.sub(r"\s+", " ", text)


class RelationsRejected(Exception):
    """v20의 글이 검사를 통과하지 못했다. problems는 다시 쓸 때 LLM에 주는 말이다."""

    def __init__(self, message: str, problems: list[str], codes: list[str]):
        super().__init__(message)
        self.message, self.problems, self.codes = message, problems, codes


def check_relations_output(text: str, plan: dict[str, Any]) -> tuple[LLMReportOutput, list[dict]]:
    """형식, 수치, 뜻의 순서로 검사한다. 수치 검사는 v16과 같은 함수를 그대로 쓴다."""
    from app import report_meaning, report_relations as relations

    try:
        output = LLMReportOutput.model_validate(json.loads(text))
    except (json.JSONDecodeError, ValidationError):
        message = "AI 보고서 응답이 올바른 형식이 아닙니다."
        raise RelationsRejected(message, ["정해진 JSON 형식으로만 출력한다."], ["FORMAT"]) from None

    problems, codes = [], []
    cited = relations.cited_paths(output.content, plan["allowed"])
    lacking = [relations.label(p) for p in plan["must"] if p not in cited]
    if lacking:
        problems.append("본문에 수치를 적지 않은 필수 근거: " + ", ".join(lacking))
        codes.append("MUST_CITE")

    # 화면의 근거 표는 본문에 실제로 적은 수치로 서버가 만든다. LLM이 준 목록은 이름과 값이 맞는지만 본다
    allowed = plan["allowed"]
    given = {x.name: x.value for part in output.evidenceScores for x in part.scores}
    wrong = [n for n, v in given.items() if n not in allowed or not same_score_value(allowed[n], v)]
    if wrong:
        problems.append("evidenceScores에 받지 않은 경로나 다른 값이 있다: " + ", ".join(wrong))
        codes.append("EVIDENCE_LIST")
    body = {p: v for p, v in allowed.items() if p in cited}
    checked = LLMReportOutput(content=output.content, evidenceScores=[EvidenceSection(
        section=relations.BODY_SECTION, scores=[{"name": k, "value": v} for k, v in body.items()])]) if body else output
    if body:
        try:
            checked = validate_v12_report_output(checked, body, {"required_evidence": body, "unavailable_paths": []},
                                                 require_all=True)
        except ReportError as e:
            problems.append(e.message)
            codes.append("NUMBERS")

    result = report_meaning.check(output.content, plan)
    problems += report_meaning.feedback(result)
    codes += [x["code"] for x in result["blocks"]]
    if problems:
        raise RelationsRejected("AI 보고서가 해석 계획과 맞지 않아 사용하지 않았습니다.", problems, codes)
    return checked, result["notes"]


G_REQUEST_TIMEOUT_SECONDS = 180  # Spring 읽기 제한 200초에 응답 전달 여유를 둔다.


async def g_report_draft(
    request: ReportDraftRequest,
    client: LLMClient,
    prompt: ReportPrompt,
    s: Settings,
) -> ReportDraftResponse:
    """Generate and validate a report using the G interpretation plan."""
    from app import report_g, report_relations

    try:
        await asyncio.to_thread(json.dumps, request.summary, allow_nan=False)
    except (ValueError, TypeError):
        raise ReportError(
            status_code=422,
            code="INVALID_SUMMARY",
            message="요약표에 올바르지 않은 JSON 값이 포함되어 있습니다.",
        ) from None

    try:
        user_prompt, plan = await asyncio.to_thread(report_g.prepare, request.summary)
    except report_relations.SummaryInputError as e:
        raise ReportError(status_code=422, code="G_SUMMARY_UNAVAILABLE", message=str(e)) from None
    except Exception as e:
        log.error(
            "report exam=%s G preparation failed: %s",
            request.examId,
            type(e).__name__,
        )
        raise rag_preparation_failed() from None

    problems = None
    failure = None

    for attempt in (1, 2):
        current_prompt = user_prompt

        if problems:
            retry_view = json.loads(user_prompt)
            retry_view["재작성 시 수정 사항"] = problems
            current_prompt = json.dumps(
                retry_view,
                ensure_ascii=False,
                separators=(",", ":"),
                allow_nan=False,
            )

        raw = await call_llm(
            client,
            s,
            system_prompt=prompt.text,
            user_prompt=current_prompt,
            exam_id=request.examId,
        )

        try:
            output, notes = await asyncio.to_thread(report_g.check, raw, plan)

            if not output.content.strip():
                raise RelationsRejected(
                    "AI 보고서 본문이 비어 있습니다.",
                    ["보고서 본문을 작성한다."],
                    ["EMPTY_CONTENT"],
                )

            break

        except RelationsRejected as e:
            problems = e.problems
            failure = e.message
            log.warning(
                "report exam=%s G validation failed %s/2: %s",
                request.examId,
                attempt,
                e.codes,
            )
    else:
        raise output_check_failed(failure)

    sections = list(output.evidenceScores)

    if plan["internal"]:
        from app.report_control_material_v4 import (
            load_control_material_v4,
        )

        sections.append(EvidenceSection(
            section=load_control_material_v4()["internal_section"],
            scores=[
                {"name": k, "value": v}
                for k, v in plan["internal"].items()
            ],
        ))

    reviews = [
        *plan["reviews"],
        *(
            {
                "title": f"자동 점검 {n}",
                "text": f"{x['message']} 문장:{x['sentence']}",
            }
            for n, x in enumerate(notes, 1)
        ),
    ]

    if reviews:
        sections.append(EvidenceSection(
            section=report_relations.review_section(),
            scores=[
                {"name": r["title"], "value": r["text"]}
                for r in reviews
            ],
        ))

    return ReportDraftResponse(
        content=output.content,
        evidenceScores=sections,
        model=client.model,
        promptVersion="v21-g",
    )
