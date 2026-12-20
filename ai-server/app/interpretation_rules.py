"""로르샤흐 구조적 요약표의 해석 규칙을 처리하는 모듈.

구조적 요약표에 포함된 지표를 바탕으로 해석 조건을 판단한다.
판단 결과와 근거 지표를 AI 보고서 생성에 활용한다.
제공된 점수를 임의로 변경하거나 재계산하지 않는다.
"""

import json
import operator
import re
from dataclasses import dataclass
from decimal import Decimal, InvalidOperation
from pathlib import Path
from typing import Any


KNOWLEDGE_DIR = (
    Path(__file__).resolve().parent.parent / "report_knowledge"
)

COMPARISON_OPERATORS = {
    "eq": operator.eq,
    "ne": operator.ne,
    "lt": operator.lt,
    "le": operator.le,
    "gt": operator.gt,
    "ge": operator.ge,
}

INTEGER_VALUE_TYPES = {
    "integer",
    "signed_integer_string",
}

DECIMAL_VALUE_TYPES = {
    "decimal",
    "decimal_string",
}


@dataclass
class RuleResult:
    rule_id: str
    cluster: str
    matched: bool | None
    interpretation: str | None
    evidence: dict[str, Any]
    review_required: bool
    source: str
    rule_version: str
    verification_status: str
    clinical_review_status: str = "pending"
    interpretation_type: str = "provisional"
    limitations: tuple[str, ...] = ()
    next_step: int | None = None
    unavailable_indicators: tuple[str, ...] = ()


def load_knowledge(file_path: Path) -> dict[str, Any]:
    """JSON 해석 지식 파일을 불러온다."""

    with file_path.open("r", encoding="utf-8") as file:
        knowledge = json.load(file)

    if not isinstance(knowledge, dict):
        raise ValueError("해석 지식은 JSON 객체여야 합니다.")

    if knowledge.get("schema_version") != "1.0":
        raise ValueError("지원하지 않는 해석 지식 버전입니다.")

    rules = knowledge.get("rules")

    if not isinstance(rules, list) or not rules:
        raise ValueError("해석 규칙이 존재하지 않습니다.")

    rule_ids = set()

    for rule in rules:
        if not isinstance(rule, dict):
            raise ValueError("해석 규칙은 JSON 객체여야 합니다.")

        rule_id = rule.get("rule_id")

        if not isinstance(rule_id, str) or not rule_id.strip():
            raise ValueError("유효하지 않은 해석 규칙 ID입니다.")

        if rule_id in rule_ids:
            raise ValueError(f"중복된 해석 규칙 ID: {rule_id}")

        rule_ids.add(rule_id)

    return knowledge


def get_indicator_value(
    summary: dict[str, Any],
    path: str,
) -> Any:
    """전체 경로를 사용하여 요약표의 원본 값을 조회한다."""

    current = summary

    for key in path.split("."):
        if not isinstance(current, dict):
            return None

        if key not in current:
            return None

        current = current[key]

    return current


def to_finite_decimal(
    value: Any,
) -> Decimal | None:
    """유한한 Decimal 값으로 변환한다."""

    try:
        normalized = Decimal(str(value))
    except (InvalidOperation, ValueError, OverflowError):
        return None

    if not normalized.is_finite():
        return None

    return normalized


def normalize_indicator(
    value: Any,
    value_type: str,
) -> int | Decimal | None:
    """해석 조건 판단에 필요한 자료형으로 변환한다."""

    if value_type == "signed_integer_string":
        if not isinstance(value, str):
            return None

        if re.fullmatch(r"[+-]?[0-9]+", value) is None:
            return None

        try:
            return int(value)
        except ValueError:
            return None

    if value_type == "integer":
        if type(value) is not int:
            return None

        return value

    if value_type == "decimal_string":
        if not isinstance(value, str):
            return None

        if re.fullmatch(
            r"[+-]?(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)",
            value,
        ) is None:
            return None

        return to_finite_decimal(value)

    if value_type == "decimal":
        if type(value) not in {int, float, Decimal}:
            return None

        return to_finite_decimal(value)

    raise ValueError(
        f"지원하지 않는 지표 자료형: {value_type}"
    )


def normalize_threshold(
    value: Any,
    value_type: str,
    field_name: str,
) -> int | Decimal:
    """규칙에 정의된 비교 기준값과 유효 범위를 검증한다."""

    if value_type in INTEGER_VALUE_TYPES:
        if type(value) is not int:
            raise ValueError(
                f"{field_name}은 정수여야 합니다."
            )

        return value

    if value_type in DECIMAL_VALUE_TYPES:
        normalized = normalize_indicator(
            value,
            "decimal",
        )

        if normalized is None:
            raise ValueError(
                f"{field_name}은 유한한 숫자여야 합니다."
            )

        return normalized

    raise ValueError(
        f"지원하지 않는 지표 자료형: {value_type}"
    )


def evaluate_condition(
    summary: dict[str, Any],
    condition: dict[str, Any],
) -> tuple[bool | None, Any]:
    """개별 조건을 판단하고 원본 근거 값을 반환한다."""

    path = condition["path"]
    value_type = condition["value_type"]
    comparison = condition["operator"]

    if comparison not in COMPARISON_OPERATORS:
        raise ValueError(
            f"지원하지 않는 비교 연산자: {comparison}"
        )

    expected = normalize_threshold(
        condition["value"],
        value_type,
        "비교 기준값",
    )

    minimum = condition.get("minimum")
    maximum = condition.get("maximum")

    if minimum is not None:
        minimum = normalize_threshold(
            minimum,
            value_type,
            "최솟값",
        )

    if maximum is not None:
        maximum = normalize_threshold(
            maximum,
            value_type,
            "최댓값",
        )

    if (
        minimum is not None
        and maximum is not None
        and minimum > maximum
    ):
        raise ValueError("지표의 유효 범위가 올바르지 않습니다.")

    original = get_indicator_value(summary, path)
    normalized = normalize_indicator(original, value_type)

    if normalized is None:
        return None, original

    if minimum is not None and normalized < minimum:
        return None, original

    if maximum is not None and normalized > maximum:
        return None, original

    matched = COMPARISON_OPERATORS[comparison](
        normalized,
        expected,
    )

    return matched, original


def evaluate_rule(
    summary: dict[str, Any],
    rule: dict[str, Any],
    cluster_name: str,
) -> RuleResult:
    """JSON에 정의된 하나의 해석 규칙을 판단한다."""

    conditions = rule["conditions"]
    logical_operator = conditions["operator"]
    items = conditions["items"]

    if logical_operator not in {"and", "or"}:
        raise ValueError(
            f"지원하지 않는 논리 연산자: {logical_operator}"
        )

    if not isinstance(items, list) or not items:
        raise ValueError("해석 조건이 존재하지 않습니다.")

    results = []
    evidence = {}
    unavailable = []

    for condition in items:
        path = condition["path"]

        matched, original = evaluate_condition(
            summary,
            condition,
        )

        results.append(matched)

        if matched is None:
            unavailable.append(path)
        else:
            evidence[path] = original

    if any(result is None for result in results):
        matched = None
    elif logical_operator == "and":
        matched = all(results)
    else:
        matched = any(results)

    source = rule["source"]
    source_text = (
        f'{source["title"]} '
        f'{source["printed_page"]}쪽'
    )

    verification_status = rule["verification_status"]
    clinical_review_status = rule["clinical_review_status"]
    interpretation_type = rule["interpretation_type"]

    review_required = (
        matched is None
        or (
            matched is True
            and (
                verification_status != "source_verified"
                or clinical_review_status != "approved"
                or interpretation_type == "provisional"
            )
        )
    )

    return RuleResult(
        rule_id=rule["rule_id"],
        cluster=cluster_name,
        matched=matched,
        interpretation=(
            rule["interpretation"]
            if matched is True
            else None
        ),
        evidence=evidence,
        review_required=review_required,
        source=source_text,
        rule_version=rule["rule_version"],
        verification_status=verification_status,
        clinical_review_status=clinical_review_status,
        interpretation_type=interpretation_type,
        limitations=tuple(rule.get("limitations", [])),
        next_step=(
            rule.get("next_step")
            if matched is True
            else None
        ),
        unavailable_indicators=tuple(unavailable),
    )


def evaluate_knowledge(
    summary: dict[str, Any],
    knowledge: dict[str, Any],
) -> list[RuleResult]:
    """지식 파일에 포함된 해석 규칙을 판단한다."""

    return [
        evaluate_rule(
            summary=summary,
            rule=rule,
            cluster_name=knowledge["cluster_name"],
        )
        for rule in knowledge["rules"]
    ]


def evaluate_control(
    summary: dict[str, Any],
) -> list[RuleResult]:
    """통제와 스트레스 내성 영역의 해석 규칙을 판단한다."""

    knowledge = load_knowledge(
        KNOWLEDGE_DIR / "control.json"
    )

    return evaluate_knowledge(summary, knowledge)


def evaluate_control_001(
    adj_d: int | None,
    cdi: int | None,
) -> RuleResult:
    """기존 CONTROL_001 함수의 호환성을 유지한다."""

    adj_d_valid = type(adj_d) is int
    cdi_valid = type(cdi) is int and 0 <= cdi <= 5

    if not adj_d_valid or not cdi_valid:
        matched = None
    else:
        matched = adj_d == 0 and cdi < 4

    if matched is True:
        interpretation = (
            "통제능력과 스트레스 내성이 "
            "대부분의 사람들과 유사할 가능성이 있다."
        )
    else:
        interpretation = None

    evidence = {}

    if adj_d_valid:
        evidence["Adj D"] = adj_d

    if cdi_valid:
        evidence["CDI"] = cdi

    review_required = matched is None

    return RuleResult(
        rule_id="CONTROL_001",
        cluster="통제와 스트레스 내성",
        matched=matched,
        interpretation=interpretation,
        evidence=evidence,
        review_required=review_required,
        source="로르샤하 해석 입문 48~49쪽",
        rule_version="v1",
        verification_status="unverified",
    )