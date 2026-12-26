from __future__ import annotations

import hashlib
import json
import re

from copy import deepcopy
from decimal import Decimal, InvalidOperation

from pathlib import Path
from typing import Any

from app.interpretation_rules import KNOWLEDGE_DIR


POLICY_SCHEMA_VERSION = "1.0"
POLICY_VERSION = "v1"

POLICY_TYPE = "interpretation_policy"

# 현재 v1 개발용 기준 데이터의 내용 무결성 해시.
# 정책 또는 전문 지식 변경 시 명시적인 재검토가 필요하다.
EXPECTED_POLICY_SHA256 = "7df194b4806d4b59ad6560379f4403114fd1f39d8410641a223069fdf389e8c9"
EXPECTED_CONTEXT_SHA256 = "d0e22571702625cc90f476e1e7f3e60a691594fc26f2ef5431afd7065594734b"

SUPPORTED_CONDITION_OPERATORS = {"or"}

SUPPORTED_VALUE_TYPES = {
    "nonnegative_numeric",
}

SUPPORTED_COMPARISON_OPERATORS = {
    "eq",
}


def _require_object(
    value: Any,
    label: str,
) -> dict[str, Any]:

    if not isinstance(value, dict):
        raise ValueError(f"{label}: 객체가 필요합니다.")

    return value


def _require_text(
    value: Any,
    label: str,
) -> str:

    if not isinstance(value, str) or not value.strip():
        raise ValueError(
            f"{label}: 비어 있지 않은 문자열이 필요합니다."
        )

    return value


def _require_text_list(
    value: Any,
    label: str,
) -> list[str]:

    if not isinstance(value, list) or not value:
        raise ValueError(
            f"{label}: 비어 있지 않은 리스트가 필요합니다."
        )

    result = []

    for item in value:
        result.append(
            _require_text(item, label)
        )

    if len(result) != len(set(result)):
        raise ValueError(
            f"{label}: 중복 항목이 존재합니다."
        )

    return result


def _require_fields(
    value: dict[str, Any],
    required: set[str],
    label: str,
    *,
    optional: set[str] | None = None,
) -> None:

    optional = optional or set()

    actual = set(value)

    missing = required - actual

    if missing:
        raise ValueError(
            f"{label}: 필수 필드 누락: {sorted(missing)}"
        )

    unknown = actual - required - optional

    if unknown:
        raise ValueError(
            f"{label}: 지원하지 않는 필드: {sorted(unknown)}"
        )


def _validate_condition(
    condition: Any,
    required_paths: set[str],
    condition_ids: set[str],
) -> None:

    condition = _require_object(
        condition,
        "condition",
    )

    _require_fields(
        condition,
        {
            "condition_id",
            "operator",
            "items",
            "on_matched",
            "on_not_matched",
            "on_unknown",
        },
        "condition",
    )

    condition_id = _require_text(
        condition["condition_id"],
        "condition_id",
    )

    if condition_id in condition_ids:
        raise ValueError(
            f"중복 condition_id: {condition_id}"
        )

    condition_ids.add(condition_id)

    operator = _require_text(
        condition["operator"],
        "condition.operator",
    )

    if operator not in SUPPORTED_CONDITION_OPERATORS:
        raise ValueError(
            f"지원하지 않는 조건 연산자: {operator}"
        )

    items = condition["items"]

    if not isinstance(items, list) or not items:
        raise ValueError(
            f"{condition_id}: 조건 항목이 필요합니다."
        )

    item_paths = set()

    for item in items:

        item = _require_object(
            item,
            "condition.item",
        )

        _require_fields(
            item,
            {
                "path",
                "value_type",
                "operator",
                "value",
            },
            "condition.item",
        )

        path = _require_text(
            item["path"],
            "condition.item.path",
        )

        if path not in required_paths:
            raise ValueError(
                f"필수 검토 경로에 없는 조건 경로: {path}"
            )

        if path in item_paths:
            raise ValueError(
                f"중복 조건 경로: {path}"
            )

        item_paths.add(path)

        value_type = _require_text(
            item["value_type"],
            "condition.item.value_type",
        )

        if value_type not in SUPPORTED_VALUE_TYPES:
            raise ValueError(
                f"지원하지 않는 값 유형: {value_type}"
            )

        comparison = _require_text(
            item["operator"],
            "condition.item.operator",
        )

        if comparison not in SUPPORTED_COMPARISON_OPERATORS:
            raise ValueError(
                f"지원하지 않는 비교 연산자: {comparison}"
            )

        value = item["value"]

        if type(value) is not int or value != 0:
            raise ValueError(
                "현재 정책은 정수 0 비교만 지원합니다."
            )

    for field in (
        "on_matched",
        "on_not_matched",
        "on_unknown",
    ):

        _require_text(
            condition[field],
            f"{condition_id}.{field}",
        )


def _validate_normative_policy(
    policy: Any,
    source: dict[str, Any],
) -> None:

    policy = _require_object(
        policy,
        "normative_policy",
    )

    _require_fields(
        policy,
        {
            "requires_age",
            "automatic_normative_interpretation",
            "thresholds_available",
        },
        "normative_policy",
        optional={
            "response_count_thresholds_available",
        },
    )

    for field, value in policy.items():

        if type(value) is not bool:
            raise ValueError(
                f"normative_policy.{field}: bool이 필요합니다."
            )

    source_requires_age = source.get(
        "requires_age_for_normative_interpretation"
    )

    if type(source_requires_age) is not bool:
        raise ValueError(
            "원본 전문 지식의 연령 정책이 유효하지 않습니다."
        )

    if policy["requires_age"] != source_requires_age:
        raise ValueError(
            "원본 전문 지식의 연령 정책과 일치하지 않습니다."
        )

    if source.get(
        "automatic_normative_interpretation"
    ) is not False:
        raise ValueError(
            "원본 전문 지식의 자동 규준 정책이 일치하지 않습니다."
        )

    if policy["automatic_normative_interpretation"]:
        raise ValueError(
            "현재 버전은 자동 규준 판단을 지원하지 않습니다."
        )

    if policy["thresholds_available"]:
        raise ValueError(
            "현재 버전은 규준 기준값을 지원하지 않습니다."
        )

    if policy.get(
        "response_count_thresholds_available",
        False,
    ):
        raise ValueError(
            "현재 버전은 반응 수 판단 기준값을 지원하지 않습니다."
        )


def _validate_control_policy_contract(
    policy: dict[str, Any],
) -> None:

    contracts = {
        "CONTROL_CONTEXT_001": {
            "policy_id": "CONTROL_POLICY_001",
            "indicator": "EA",
            "required_paths": {
                "core.EA",
                "core.Adj D",
            },
            "condition_count": 0,
        },
        "CONTROL_CONTEXT_002": {
            "policy_id": "CONTROL_POLICY_002",
            "indicator": "EB",
            "required_paths": {
                "core.EB.left",
                "core.EB.right",
                "core.EA",
                "core.Adj D",
            },
            "condition_count": 1,
        },
        "CONTROL_CONTEXT_003": {
            "policy_id": "CONTROL_POLICY_003",
            "indicator": "Lambda",
            "required_paths": {
                "core.L",
                "core.R",
                "core.EA",
                "core.Adj D",
            },
            "condition_count": 0,
        },
    }

    entries_by_id = {}

    for entry in policy["entries"]:

        entries_by_id[
            entry["knowledge_id"]
        ] = entry

    if set(entries_by_id) != set(contracts):
        raise ValueError(
            "통제 영역 필수 정책 참조 범위가 일치하지 않습니다."
        )

    for knowledge_id, contract in contracts.items():

        entry = entries_by_id[knowledge_id]

        if entry["policy_id"] != contract["policy_id"]:
            raise ValueError(
                f"필수 정책 ID 불일치: {knowledge_id}"
            )

        if entry["indicator"] != contract["indicator"]:
            raise ValueError(
                f"필수 정책 지표 불일치: {knowledge_id}"
            )

        actual_paths = set(
            entry["required_paths"]
        )

        expected_paths = contract["required_paths"]

        if actual_paths != expected_paths:

            missing = expected_paths - actual_paths
            unexpected = actual_paths - expected_paths

            raise ValueError(
                f"필수 검토 경로 불일치: {knowledge_id}, "
                f"누락={sorted(missing)}, "
                f"추가={sorted(unexpected)}"
            )

        conditions = entry["conditions"]

        if len(conditions) != contract["condition_count"]:
            raise ValueError(
                f"필수 조건 수 불일치: {knowledge_id}"
            )

        normative_policy = entry["normative_policy"]

        if knowledge_id == "CONTROL_CONTEXT_003":

            if (
                normative_policy.get(
                    "response_count_thresholds_available"
                ) is not False
            ):
                raise ValueError(
                    "Lambda 정책의 반응 수 판단 제한이 필요합니다."
                )

        elif (
            "response_count_thresholds_available"
            in normative_policy
        ):
            raise ValueError(
                f"지원하지 않는 반응 수 판단 정책: {knowledge_id}"
            )

    eb_entry = entries_by_id[
        "CONTROL_CONTEXT_002"
    ]

    eb_condition = eb_entry["conditions"][0]

    if (
        eb_condition["condition_id"]
        != "CONTROL_CONDITION_001"
    ):
        raise ValueError(
            "EB 필수 조건 ID가 일치하지 않습니다."
        )

    if eb_condition["operator"] != "or":
        raise ValueError(
            "EB 필수 조건은 OR 연산이어야 합니다."
        )

    eb_items = eb_condition["items"]

    if len(eb_items) != 2:
        raise ValueError(
            "EB 조건은 양쪽 구성값을 모두 포함해야 합니다."
        )

    actual_eb_paths = set()

    for item in eb_items:

        actual_eb_paths.add(
            item["path"]
        )

        if item["value_type"] != "nonnegative_numeric":
            raise ValueError(
                "EB 조건의 값 유형이 일치하지 않습니다."
            )

        if item["operator"] != "eq":
            raise ValueError(
                "EB 조건의 비교 연산자가 일치하지 않습니다."
            )

        if (
            type(item["value"]) is not int
            or item["value"] != 0
        ):
            raise ValueError(
                "EB 조건은 정수 0과 비교해야 합니다."
            )

    expected_eb_paths = {
        "core.EB.left",
        "core.EB.right",
    }

    if actual_eb_paths != expected_eb_paths:
        raise ValueError(
            "EB 조건 대상 경로가 일치하지 않습니다."
        )


def _normalize_nonnegative_numeric(
    value: Any,
) -> Decimal | None:
    """조건 비교에 사용할 유한한 비음수 값을 정규화한다.

    원본 근거값은 수정하지 않으며,
    사용할 수 없는 값은 None으로 반환한다.
    """

    if type(value) is int:

        normalized = Decimal(value)

    elif type(value) is float:

        normalized = Decimal(str(value))

    elif type(value) is str:

        text = value.strip()

        if not re.fullmatch(
            r"[+-]?[0-9]+(?:\.[0-9]+)?",
            text,
        ):
            return None

        try:

            normalized = Decimal(text)

        except InvalidOperation:

            return None

    else:

        return None

    if not normalized.is_finite():
        return None

    if normalized < 0:
        return None

    if normalized.is_zero():
        return Decimal(0)

    return normalized


def _evaluate_condition_item(
    item: dict[str, Any],
    allowed_evidence: dict[str, Any],
) -> bool | None:
    """개별 비교 조건을 충족, 미충족, 판단 불가로 구분한다."""

    _require_object(
        item,
        "condition.item",
    )

    _require_fields(
        item,
        {
            "path",
            "value_type",
            "operator",
            "value",
        },
        "condition.item",
    )

    path = item["path"]

    _require_text(
        path,
        "condition.item.path",
    )

    if item["value_type"] != "nonnegative_numeric":
        raise ValueError(
            "지원하지 않는 조건 값 유형입니다."
        )

    if item["operator"] != "eq":
        raise ValueError(
            "지원하지 않는 비교 연산자입니다."
        )

    value = item["value"]

    if type(value) is not int or value != 0:
        raise ValueError(
            "현재 정책은 정수 0 비교만 지원합니다."
        )

    _require_object(
        allowed_evidence,
        "allowed_evidence",
    )

    raw_value = allowed_evidence.get(path)

    normalized = _normalize_nonnegative_numeric(
        raw_value
    )

    if normalized is None:
        return None

    return normalized == Decimal(value)


def _evaluate_or(
    results: list[bool | None],
) -> bool | None:
    """3값 논리로 OR 조건을 판단한다."""

    if not isinstance(results, list) or not results:
        raise ValueError(
            "OR 조건 판단 결과 목록이 필요합니다."
        )

    for result in results:

        if result is not None and type(result) is not bool:
            raise ValueError(
                "조건 판단 결과는 bool 또는 None이어야 합니다."
            )

    if any(result is True for result in results):
        return True

    if any(result is None for result in results):
        return None

    return False


def _evaluate_condition(
    condition: dict[str, Any],
    allowed_evidence: dict[str, Any],
) -> dict[str, Any]:
    """검증된 정책의 조건을 실행하고 판단 근거를 반환한다."""

    _require_object(
        condition,
        "condition",
    )

    _require_fields(
        condition,
        {
            "condition_id",
            "operator",
            "items",
            "on_matched",
            "on_not_matched",
            "on_unknown",
        },
        "condition",
    )

    condition_id = condition["condition_id"]

    _require_text(
        condition_id,
        "condition_id",
    )

    if condition["operator"] != "or":
        raise ValueError(
            "지원하지 않는 조건 연산자입니다."
        )

    items = condition["items"]

    if not isinstance(items, list) or not items:
        raise ValueError(
            "조건 항목이 필요합니다."
        )

    for field in (
        "on_matched",
        "on_not_matched",
        "on_unknown",
    ):

        _require_text(
            condition[field],
            f"{condition_id}.{field}",
        )

    _require_object(
        allowed_evidence,
        "allowed_evidence",
    )

    item_results = []
    evidence = {}
    unavailable_paths = []
    seen_paths = set()

    for item in items:

        matched = _evaluate_condition_item(
            item,
            allowed_evidence,
        )

        path = item["path"]

        if path in seen_paths:
            raise ValueError(
                f"중복 조건 경로: {path}"
            )

        seen_paths.add(path)

        item_results.append({
            "path": path,
            "matched": matched,
        })

        if matched is None:

            unavailable_paths.append(path)

        else:

            evidence[path] = allowed_evidence[path]

    results = [
        item["matched"]
        for item in item_results
    ]

    matched = _evaluate_or(results)

    if matched is True:

        guidance = condition["on_matched"]

    elif matched is False:

        guidance = condition["on_not_matched"]

    else:

        guidance = condition["on_unknown"]

    return {
        "condition_id": condition_id,
        "matched": matched,
        "item_results": item_results,
        "evidence": evidence,
        "unavailable_paths": unavailable_paths,
        "guidance": guidance,
    }


def _normalize_signed_integer(
    value: Any,
) -> Decimal | None:
    """부호 있는 유한한 정수값을 검증한다."""

    if type(value) is int:

        normalized = Decimal(value)

    elif type(value) is float:

        normalized = Decimal(str(value))

    elif type(value) is str:

        text = value.strip()

        if not re.fullmatch(
            r"[+-]?[0-9]+(?:\.[0-9]+)?",
            text,
        ):
            return None

        try:

            normalized = Decimal(text)

        except InvalidOperation:

            return None

    else:

        return None

    if not normalized.is_finite():
        return None

    if normalized != normalized.to_integral_value():
        return None

    if normalized.is_zero():
        return Decimal(0)

    return normalized


def _is_available_plan_evidence(
    path: str,
    value: Any,
) -> bool:
    """해석 계획에서 사용할 지표별 근거값을 검증한다."""

    if path == "core.Adj D":

        return (
            _normalize_signed_integer(value)
            is not None
        )

    if path == "core.R":

        normalized = _normalize_signed_integer(
            value
        )

        return (
            normalized is not None
            and normalized >= 0
        )

    if path in {
        "core.EA",
        "core.EB.left",
        "core.EB.right",
        "core.L",
    }:

        return (
            _normalize_nonnegative_numeric(value)
            is not None
        )

    raise ValueError(
        f"지원하지 않는 해석 계획 지표: {path}"
    )


def filter_control_plan_evidence(
    allowed_evidence: dict[str, Any],
) -> dict[str, Any]:
    """핵심 스칼라 지표의 비정상 값과 하위 경로를 제외한다."""

    _require_object(
        allowed_evidence,
        "사용 가능한 근거",
    )

    control_paths = {
        "core.EA",
        "core.Adj D",
        "core.EB.left",
        "core.EB.right",
        "core.L",
        "core.R",
    }

    descendant_prefixes = tuple(
        path + "."
        for path in control_paths
    )

    filtered = {}

    for path, value in allowed_evidence.items():

        if (
            isinstance(path, str)
            and path.startswith(descendant_prefixes)
        ):

            continue

        if (
            path in control_paths
            and not _is_available_plan_evidence(
                path,
                value,
            )
        ):

            continue

        filtered[path] = value

    return filtered


def build_control_interpretation_plan(
    policy: dict[str, Any],
    context_knowledge: dict[str, Any],
    allowed_evidence: dict[str, Any],
) -> dict[str, Any]:
    """검증된 정책과 근거값으로 통제 영역 해석 계획을 생성한다."""

    validate_interpretation_policy(
        policy,
        context_knowledge,
    )

    _require_object(
        allowed_evidence,
        "allowed_evidence",
    )

    context_by_id = {}

    for source in context_knowledge["entries"]:

        context_by_id[
            source["knowledge_id"]
        ] = source

    entries = []

    for entry in policy["entries"]:

        knowledge_id = entry["knowledge_id"]

        source = context_by_id[knowledge_id]

        definition = source[
            entry["definition_field"]
        ]

        evidence = {}

        unavailable_paths = []

        for path in entry["required_paths"]:

            raw_value = allowed_evidence.get(path)

            if _is_available_plan_evidence(
                path,
                raw_value,
            ):

                evidence[path] = raw_value

            else:

                unavailable_paths.append(path)

        condition_results = []

        for condition in entry["conditions"]:

            result = _evaluate_condition(
                condition,
                evidence,
            )

            condition_results.append(result)

        entries.append({
            "policy_id": entry["policy_id"],
            "knowledge_id": knowledge_id,
            "indicator": entry["indicator"],
            "definition": definition,
            "required_paths": deepcopy(
                entry["required_paths"]
            ),
            "evidence": evidence,
            "unavailable_paths": unavailable_paths,
            "condition_results": condition_results,
            "review_requirements": deepcopy(
                entry["review_requirements"]
            ),
            "interpretation_limits": deepcopy(
                entry["interpretation_limits"]
            ),
            "normative_policy": deepcopy(
                entry["normative_policy"]
            ),
            "unavailable_policy": (
                entry["unavailable_policy"]
            ),
            "clinical_review_status": (
                source["clinical_review_status"]
            ),
        })

    return {
        "schema_version": "1.0",
        "plan_type": "interpretation_plan",
        "policy_version": policy["policy_version"],
        "cluster": policy["cluster"],
        "cluster_name": policy["cluster_name"],
        "clinical_review_status": (
            policy["clinical_review_status"]
        ),
        "entries": entries,
    }


def _canonical_json_sha256(
    data: Any,
) -> str:

    canonical = json.dumps(
        data,
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
        allow_nan=False,
    )

    return hashlib.sha256(
        canonical.encode("utf-8")
    ).hexdigest()


def _validate_content_integrity(
    policy: dict[str, Any],
    context_knowledge: dict[str, Any],
) -> None:

    actual_policy_hash = _canonical_json_sha256(
        policy
    )

    if actual_policy_hash != EXPECTED_POLICY_SHA256:
        raise ValueError(
            "해석 정책 내용 무결성 검증 실패: "
            "기준 정책 해시와 일치하지 않습니다."
        )

    actual_context_hash = _canonical_json_sha256(
        context_knowledge
    )

    if actual_context_hash != EXPECTED_CONTEXT_SHA256:
        raise ValueError(
            "전문 지식 내용 무결성 검증 실패: "
            "기준 전문 지식 해시와 일치하지 않습니다."
        )


def validate_interpretation_policy(
    policy: Any,
    context_knowledge: Any,
) -> dict[str, Any]:

    policy = _require_object(
        policy,
        "interpretation_policy",
    )

    context_knowledge = _require_object(
        context_knowledge,
        "context_knowledge",
    )

    _require_fields(
        policy,
        {
            "schema_version",
            "policy_version",
            "cluster",
            "cluster_name",
            "policy_type",
            "clinical_review_status",
            "entries",
        },
        "interpretation_policy",
    )

    if policy["schema_version"] != POLICY_SCHEMA_VERSION:
        raise ValueError(
            "지원하지 않는 해석 정책 스키마 버전입니다."
        )

    if policy["policy_version"] != POLICY_VERSION:
        raise ValueError(
            "지원하지 않는 해석 정책 버전입니다."
        )

    if policy["policy_type"] != POLICY_TYPE:
        raise ValueError(
            "잘못된 해석 정책 유형입니다."
        )

    if policy["cluster"] != "control":
        raise ValueError(
            "지원하지 않는 해석 영역입니다."
        )

    if policy["clinical_review_status"] != "pending":
        raise ValueError(
            "현재 정책의 임상 검토 상태는 pending이어야 합니다."
        )

    _require_text(
        policy["cluster_name"],
        "cluster_name",
    )

    if context_knowledge.get("schema_version") != "1.0":
        raise ValueError(
            "지원하지 않는 전문 지식 스키마 버전입니다."
        )

    if context_knowledge.get("cluster") != policy["cluster"]:
        raise ValueError(
            "전문 지식의 해석 영역이 일치하지 않습니다."
        )

    if context_knowledge.get("cluster_name") != policy["cluster_name"]:
        raise ValueError(
            "전문 지식의 해석 영역 이름이 일치하지 않습니다."
        )

    if context_knowledge.get("knowledge_type") != "interpretation_context":
        raise ValueError(
            "잘못된 전문 지식 유형입니다."
        )

    context_entries = context_knowledge.get("entries")

    if not isinstance(context_entries, list) or not context_entries:
        raise ValueError(
            "전문 지식 항목이 필요합니다."
        )

    context_by_id = {}

    for source in context_entries:

        source = _require_object(
            source,
            "context_entry",
        )

        knowledge_id = _require_text(
            source.get("knowledge_id"),
            "knowledge_id",
        )

        if knowledge_id in context_by_id:
            raise ValueError(
                f"중복 전문 지식 ID: {knowledge_id}"
            )

        context_by_id[knowledge_id] = source

    entries = policy["entries"]

    if not isinstance(entries, list) or not entries:
        raise ValueError(
            "해석 정책 항목이 필요합니다."
        )

    policy_ids = set()
    knowledge_ids = set()
    condition_ids = set()

    for entry in entries:

        entry = _require_object(
            entry,
            "policy_entry",
        )

        _require_fields(
            entry,
            {
                "policy_id",
                "knowledge_id",
                "source_knowledge_version",
                "indicator",
                "definition_field",
                "required_paths",
                "conditions",
                "review_requirements",
                "interpretation_limits",
                "normative_policy",
                "unavailable_policy",
            },
            "policy_entry",
        )

        policy_id = _require_text(
            entry["policy_id"],
            "policy_id",
        )

        if policy_id in policy_ids:
            raise ValueError(
                f"중복 정책 ID: {policy_id}"
            )

        policy_ids.add(policy_id)

        knowledge_id = _require_text(
            entry["knowledge_id"],
            "knowledge_id",
        )

        if knowledge_id in knowledge_ids:
            raise ValueError(
                f"중복 전문 지식 참조: {knowledge_id}"
            )

        knowledge_ids.add(knowledge_id)

        if knowledge_id not in context_by_id:
            raise ValueError(
                f"존재하지 않는 전문 지식: {knowledge_id}"
            )

        source = context_by_id[knowledge_id]

        source_version = _require_text(
            source.get("knowledge_version"),
            "knowledge_version",
        )

        policy_source_version = _require_text(
            entry["source_knowledge_version"],
            "source_knowledge_version",
        )

        if policy_source_version != source_version:
            raise ValueError(
                f"전문 지식 버전 불일치: {knowledge_id}"
            )

        indicator = _require_text(
            entry["indicator"],
            "indicator",
        )

        if indicator != source.get("indicator"):
            raise ValueError(
                f"지표 이름 불일치: {knowledge_id}"
            )

        if source.get("verification_status") != "source_verified":
            raise ValueError(
                f"출처가 확인되지 않은 전문 지식: {knowledge_id}"
            )

        if source.get("clinical_review_status") != "pending":
            raise ValueError(
                f"임상 검토 상태 불일치: {knowledge_id}"
            )

        definition_field = entry["definition_field"]

        if definition_field != "description":
            raise ValueError(
                "지원하지 않는 정의 참조 필드입니다."
            )

        _require_text(
            source.get(definition_field),
            f"{knowledge_id}.description",
        )

        required_paths = set(
            _require_text_list(
                entry["required_paths"],
                "required_paths",
            )
        )

        related_paths = set(
            _require_text_list(
                source.get("related_paths"),
                "related_paths",
            )
        )

        if not required_paths.issubset(related_paths):
            raise ValueError(
                f"관련 지표에 없는 필수 검토 경로: {knowledge_id}"
            )

        _require_text_list(
            entry["review_requirements"],
            "review_requirements",
        )

        _require_text_list(
            entry["interpretation_limits"],
            "interpretation_limits",
        )

        _require_text(
            entry["unavailable_policy"],
            "unavailable_policy",
        )

        _validate_normative_policy(
            entry["normative_policy"],
            source,
        )

        conditions = entry["conditions"]

        if not isinstance(conditions, list):
            raise ValueError(
                "conditions는 리스트여야 합니다."
            )

        for condition in conditions:

            _validate_condition(
                condition,
                required_paths,
                condition_ids,
            )

    if knowledge_ids != set(context_by_id):
        raise ValueError(
            "전문 지식과 해석 정책의 참조 범위가 일치하지 않습니다."
        )

    _validate_control_policy_contract(policy)

    _validate_content_integrity(
        policy,
        context_knowledge,
    )

    return policy


def _reject_duplicate_keys(
    pairs: list[tuple[str, Any]],
) -> dict[str, Any]:

    result = {}

    for key, value in pairs:

        if key in result:
            raise ValueError(
                f"중복 JSON 키: {key}"
            )

        result[key] = value

    return result


def _reject_nonfinite_constant(value: str) -> None:

    raise ValueError(
        f"유효하지 않은 JSON 상수: {value}"
    )


def _read_json(path: Path) -> Any:

    return json.loads(
        path.read_text(encoding="utf-8"),
        object_pairs_hook=_reject_duplicate_keys,
        parse_constant=_reject_nonfinite_constant,
    )


def load_interpretation_policy(
    policy_path: Path,
    context_path: Path,
) -> dict[str, Any]:

    policy = _read_json(Path(policy_path))

    context_knowledge = _read_json(
        Path(context_path)
    )

    return validate_interpretation_policy(
        policy,
        context_knowledge,
    )


def load_control_interpretation_policy(
    knowledge_dir: Path | None = None,
) -> dict[str, Any]:

    directory = (
        Path(knowledge_dir)
        if knowledge_dir is not None
        else KNOWLEDGE_DIR
    )

    return load_interpretation_policy(
        directory / "control_interpretation_policy.json",
        directory / "control_context.json",
    )


def validate_control_plan_evidence_consistency(
    allowed_evidence: dict[str, Any],
    required_result: dict[str, Any],
    interpretation_plan: dict[str, Any],
) -> None:
    """필수 근거와 통제 영역 해석 계획의 일관성을 검증한다."""

    from app.report_evidence import is_available_evidence

    _require_object(
        allowed_evidence,
        "allowed_evidence",
    )

    _require_object(
        required_result,
        "required_result",
    )

    _require_object(
        interpretation_plan,
        "interpretation_plan",
    )

    control_paths = {
        "core.EA",
        "core.Adj D",
        "core.EB.left",
        "core.EB.right",
        "core.L",
        "core.R",
    }

    def require_paths(value, label):

        if not isinstance(value, list):
            raise ValueError(
                f"{label}는 목록이어야 합니다."
            )

        seen = set()

        for path in value:

            if not isinstance(path, str) or not path.strip():
                raise ValueError(
                    f"{label}에 잘못된 경로가 있습니다."
                )

            if path in seen:
                raise ValueError(
                    f"{label}에 중복 경로가 있습니다: {path}"
                )

            seen.add(path)

        return seen

    def require_same_value(path, value, reference):

        if path not in reference:
            raise ValueError(
                f"근거 경로가 존재하지 않습니다: {path}"
            )

        expected = reference[path]

        if type(value) is not type(expected):
            raise ValueError(
                f"근거 자료형이 일치하지 않습니다: {path}"
            )

        if value != expected:
            raise ValueError(
                f"근거값이 일치하지 않습니다: {path}"
            )

    def require_available_value(path, value):

        if path in control_paths:

            if not _is_available_plan_evidence(
                path,
                value,
            ):

                raise ValueError(
                    f"핵심 지표의 유효하지 않은 근거값: {path}"
                )

        elif not is_available_evidence(value):

            raise ValueError(
                f"추가 필수 지표의 유효하지 않은 근거값: {path}"
            )

    for path in control_paths:

        if path in allowed_evidence:

            require_available_value(
                path,
                allowed_evidence[path],
            )

    required_evidence = _require_object(
        required_result.get("required_evidence"),
        "required_evidence",
    )

    required_unavailable = require_paths(
        required_result.get("unavailable_paths"),
        "required_result.unavailable_paths",
    )

    if set(required_evidence) & required_unavailable:

        raise ValueError(
            "필수 근거의 사용 가능 상태가 충돌합니다."
        )

    for path, value in required_evidence.items():

        if not isinstance(path, str) or not path.strip():

            raise ValueError(
                "필수 근거에 잘못된 경로가 있습니다."
            )

        require_same_value(
            path,
            value,
            allowed_evidence,
        )

        require_available_value(path, value)

    for path in required_unavailable:

        if path not in allowed_evidence:
            continue

        if path in control_paths:

            raise ValueError(
                f"사용 가능한 핵심 지표가 결측 처리되었습니다: {path}"
            )

        if is_available_evidence(
            allowed_evidence[path]
        ):

            raise ValueError(
                f"사용 가능한 추가 필수 지표가 결측 처리되었습니다: {path}"
            )

    entries = interpretation_plan.get("entries")

    if not isinstance(entries, list) or not entries:

        raise ValueError(
            "해석 계획 entries는 비어 있지 않은 목록이어야 합니다."
        )

    plan_evidence = {}

    plan_unavailable = set()

    plan_required_paths = set()

    seen_policy_ids = set()

    for entry in entries:

        _require_object(
            entry,
            "interpretation_plan.entry",
        )

        policy_id = entry.get("policy_id")

        if not isinstance(policy_id, str) or not policy_id.strip():

            raise ValueError(
                "해석 계획의 policy_id가 올바르지 않습니다."
            )

        if policy_id in seen_policy_ids:

            raise ValueError(
                f"중복 해석 계획 ID: {policy_id}"
            )

        seen_policy_ids.add(policy_id)

        entry_required = require_paths(
            entry.get("required_paths"),
            "entry.required_paths",
        )

        if not entry_required:

            raise ValueError(
                "해석 계획의 필수 경로가 비어 있습니다."
            )

        if not entry_required.issubset(control_paths):

            raise ValueError(
                "해석 계획에 허용되지 않은 핵심 경로가 있습니다."
            )

        entry_evidence = _require_object(
            entry.get("evidence"),
            "entry.evidence",
        )

        entry_unavailable = require_paths(
            entry.get("unavailable_paths"),
            "entry.unavailable_paths",
        )

        entry_available = set(entry_evidence)

        if entry_available & entry_unavailable:

            raise ValueError(
                "해석 계획 내부의 근거 상태가 충돌합니다."
            )

        if (
            entry_available | entry_unavailable
        ) != entry_required:

            raise ValueError(
                "해석 계획의 필수 경로와 근거 경로가 일치하지 않습니다."
            )

        plan_required_paths.update(entry_required)

        for path, value in entry_evidence.items():

            require_same_value(
                path,
                value,
                allowed_evidence,
            )

            require_same_value(
                path,
                value,
                required_evidence,
            )

            require_available_value(
                path,
                value,
            )

            if path in plan_unavailable:

                raise ValueError(
                    f"해석 계획 간 근거 상태가 충돌합니다: {path}"
                )

            if path in plan_evidence:

                require_same_value(
                    path,
                    value,
                    plan_evidence,
                )

            plan_evidence[path] = value

        for path in entry_unavailable:

            if path in allowed_evidence:

                raise ValueError(
                    f"사용 가능한 지표가 해석 계획에서 결측 처리되었습니다: {path}"
                )

            if path not in required_unavailable:

                raise ValueError(
                    f"필수 근거와 해석 계획의 결측 상태가 다릅니다: {path}"
                )

            if path in plan_evidence:

                raise ValueError(
                    f"해석 계획 간 근거 상태가 충돌합니다: {path}"
                )

            plan_unavailable.add(path)

    if plan_required_paths != control_paths:

        raise ValueError(
            "통제 영역의 핵심 지표가 해석 계획에 모두 포함되지 않았습니다."
        )

    if (
        set(required_evidence) & control_paths
    ) != set(plan_evidence):

        raise ValueError(
            "필수 근거와 해석 계획의 사용 가능 경로가 다릅니다."
        )

    if (
        required_unavailable & control_paths
    ) != plan_unavailable:

        raise ValueError(
            "필수 근거와 해석 계획의 결측 경로가 다릅니다."
        )


def validate_control_plan_integrity(
    policy: dict[str, Any],
    context_knowledge: dict[str, Any],
    allowed_evidence: dict[str, Any],
    interpretation_plan: dict[str, Any],
) -> None:
    """검증된 정책으로 생성한 기준 계획과 실제 계획의 무결성을 비교한다."""

    _require_object(
        interpretation_plan,
        "해석 계획",
    )

    expected_plan = build_control_interpretation_plan(
        policy,
        context_knowledge,
        allowed_evidence,
    )

    def same_structure(
        expected: Any,
        actual: Any,
    ) -> bool:

        if type(expected) is not type(actual):
            return False

        if isinstance(expected, dict):

            if expected.keys() != actual.keys():
                return False

            for key in expected:

                if not same_structure(
                    expected[key],
                    actual[key],
                ):
                    return False

            return True

        if isinstance(expected, list):

            if len(expected) != len(actual):
                return False

            for expected_item, actual_item in zip(
                expected,
                actual,
                strict=True,
            ):

                if not same_structure(
                    expected_item,
                    actual_item,
                ):
                    return False

            return True

        return expected == actual

    if not same_structure(
        expected_plan,
        interpretation_plan,
    ):
        raise ValueError(
            "해석 계획 무결성 검증 실패: "
            "기준 해석 계획의 구조 또는 내용과 일치하지 않습니다."
        )

    if (
        _canonical_json_sha256(expected_plan)
        != _canonical_json_sha256(interpretation_plan)
    ):
        raise ValueError(
            "해석 계획 무결성 검증 실패: "
            "기준 해석 계획의 해시와 일치하지 않습니다."
        )
