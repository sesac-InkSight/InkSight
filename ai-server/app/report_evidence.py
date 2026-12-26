"""로르샤흐 보고서의 필수 근거 지표 검증 모듈."""

import json
import math
from pathlib import Path
from typing import Any

from app.interpretation_rules import KNOWLEDGE_DIR
from app.report_retriever import load_control_context


def load_evidence_policy(
    file_path: Path,
) -> dict[str, Any]:
    """필수 근거 지표 정책 파일을 불러오고 기본 구조를 검증한다."""

    with file_path.open("r", encoding="utf-8") as file:
        policy = json.load(file)

    if not isinstance(policy, dict):
        raise ValueError("근거 지표 정책은 JSON 객체여야 합니다.")

    if policy.get("schema_version") != "1.0":
        raise ValueError("지원하지 않는 근거 지표 정책 스키마입니다.")

    if policy.get("policy_type") != "required_evidence":
        raise ValueError("지원하지 않는 근거 지표 정책 유형입니다.")

    if policy.get("policy_version") != "v1":
        raise ValueError("지원하지 않는 근거 지표 정책 버전입니다.")

    cluster = policy.get("cluster")

    if not isinstance(cluster, str) or not cluster.strip():
        raise ValueError("유효하지 않은 해석 영역입니다.")

    entries = policy.get("entries")

    if not isinstance(entries, list) or not entries:
        raise ValueError("근거 지표 정책 항목이 존재하지 않습니다.")

    knowledge_ids = set()

    for entry in entries:
        if not isinstance(entry, dict):
            raise ValueError("근거 지표 정책 항목은 JSON 객체여야 합니다.")

        knowledge_id = entry.get("knowledge_id")

        if (
            not isinstance(knowledge_id, str)
            or not knowledge_id.strip()
        ):
            raise ValueError("유효하지 않은 전문 지식 ID입니다.")

        if knowledge_id in knowledge_ids:
            raise ValueError(
                f"중복된 전문 지식 ID: {knowledge_id}"
            )

        knowledge_ids.add(knowledge_id)

        indicator = entry.get("indicator")

        if not isinstance(indicator, str) or not indicator.strip():
            raise ValueError(
                f"유효하지 않은 지표 이름: {knowledge_id}"
            )

        required_paths = entry.get("required_paths")

        if (
            not isinstance(required_paths, list)
            or not required_paths
        ):
            raise ValueError(
                f"필수 근거 지표가 존재하지 않습니다: {knowledge_id}"
            )

        seen_paths = set()

        for path in required_paths:
            if (
                not isinstance(path, str)
                or not path.strip()
                or path != path.strip()
                or any(
                    not part.strip()
                    for part in path.split(".")
                )
            ):
                raise ValueError(
                    f"유효하지 않은 필수 근거 경로: {knowledge_id}"
                )

            if path in seen_paths:
                raise ValueError(
                    f"중복된 필수 근거 경로: {knowledge_id}, {path}"
                )

            seen_paths.add(path)

        reason = entry.get("reason")

        if not isinstance(reason, str) or not reason.strip():
            raise ValueError(
                f"필수 근거 지정 사유가 없습니다: {knowledge_id}"
            )

    return policy


def validate_evidence_policy(
    policy: dict[str, Any],
    knowledge: dict[str, Any],
) -> None:
    """근거 지표 정책과 기존 전문 지식의 일치 여부를 검증한다."""

    if policy["cluster"] != knowledge.get("cluster"):
        raise ValueError("정책과 전문 지식의 해석 영역이 일치하지 않습니다.")

    knowledge_by_id = {
        entry["knowledge_id"]: entry
        for entry in knowledge["entries"]
    }

    policy_ids = set()

    for entry in policy["entries"]:
        knowledge_id = entry["knowledge_id"]

        policy_ids.add(knowledge_id)

        if knowledge_id not in knowledge_by_id:
            raise ValueError(
                f"존재하지 않는 전문 지식 ID: {knowledge_id}"
            )

        knowledge_entry = knowledge_by_id[knowledge_id]

        if entry["indicator"] != knowledge_entry.get("indicator"):
            raise ValueError(
                f"전문 지식의 지표 이름이 일치하지 않습니다: "
                f"{knowledge_id}"
            )

        related_paths = knowledge_entry.get("related_paths")

        if (
            not isinstance(related_paths, list)
            or not related_paths
            or any(
                not isinstance(path, str) or not path.strip()
                for path in related_paths
            )
        ):
            raise ValueError(
                f"유효하지 않은 관련 지표 목록: {knowledge_id}"
            )

        for path in entry["required_paths"]:
            if path not in related_paths:
                raise ValueError(
                    f"전문 지식에 존재하지 않는 필수 근거 경로: "
                    f"{knowledge_id}, {path}"
                )

    missing_ids = set(knowledge_by_id) - policy_ids

    if missing_ids:
        raise ValueError(
            "필수 근거 정책이 정의되지 않은 전문 지식: "
            + ", ".join(sorted(missing_ids))
        )


def load_control_evidence_policy() -> dict[str, Any]:
    """통제와 스트레스 내성 영역의 필수 근거 정책을 불러온다."""

    policy = load_evidence_policy(
        KNOWLEDGE_DIR / "control_evidence_policy.json"
    )

    knowledge = load_control_context()

    validate_evidence_policy(
        policy,
        knowledge,
    )

    return policy


def is_available_evidence(value: Any) -> bool:
    """근거 지표 값의 기본적인 사용 가능 여부를 확인한다."""

    if value is None:
        return False

    if isinstance(value, str):
        normalized = value.strip().upper()

        return normalized not in {
            "",
            "-",
            "N/A",
            "NAN",
            "INF",
            "+INF",
            "-INF",
            "INFINITY",
            "+INFINITY",
            "-INFINITY",
        }

    if isinstance(value, bool):
        return True

    if isinstance(value, int):
        return True

    if isinstance(value, float):
        return math.isfinite(value)

    return False


def collect_required_evidence(
    policy: dict[str, Any],
    rule_results: list[dict[str, Any]],
    context_ids: list[str],
    allowed_evidence: dict[str, Any],
) -> dict[str, Any]:
    """해석 규칙과 검토 대상 전문 지식의 필수 근거를 추출한다."""

    required_paths = set()

    # 1. 조건을 충족한 해석 규칙의 근거 경로를 추출한다.
    for rule in rule_results:
        if rule.get("matched") is not True:
            continue

        evidence = rule.get("evidence")

        if not isinstance(evidence, dict) or not evidence:
            raise ValueError(
                "조건을 충족한 해석 규칙에 근거 지표가 없습니다."
            )

        required_paths.update(evidence.keys())

    # 2. 전문 지식 ID로 정책 항목을 조회할 수 있도록 변환한다.
    policy_by_id = {
        entry["knowledge_id"]: entry
        for entry in policy["entries"]
    }

    # 3. 검토 대상 전문 지식의 필수 근거 경로를 추가한다.
    for knowledge_id in context_ids:
        if knowledge_id not in policy_by_id:
            raise ValueError(
                f"필수 근거 정책이 존재하지 않습니다: {knowledge_id}"
            )

        entry = policy_by_id[knowledge_id]

        required_paths.update(
            entry["required_paths"]
        )

    # 4. 사용 가능한 필수 지표와 사용 불가능한 지표를 분리한다.
    required_evidence = {}
    unavailable_paths = []

    for path in sorted(required_paths):
        if (
            path not in allowed_evidence
            or not is_available_evidence(
                allowed_evidence[path]
            )
        ):
            unavailable_paths.append(path)
            continue

        required_evidence[path] = allowed_evidence[path]

    # 5. 필수 근거 추출 결과를 반환한다.
    return {
        "required_evidence": required_evidence,
        "unavailable_paths": unavailable_paths,
    }


def validate_required_evidence(
    required_result: dict[str, Any],
    evidence_scores: list[dict[str, Any]],
) -> dict[str, Any]:
    """LLM이 반환한 근거의 필수 지표 충족 여부를 검증한다."""

    required_evidence = required_result["required_evidence"]

    unavailable_paths = sorted(
        set(required_result["unavailable_paths"])
    )

    returned_evidence = {}

    # 1. 모든 영역의 반환 근거를 경로별로 수집한다.
    if not isinstance(evidence_scores, list):
        raise ValueError("반환 근거는 리스트여야 합니다.")

    for section in evidence_scores:
        if not isinstance(section, dict):
            raise ValueError("근거 영역은 객체여야 합니다.")

        scores = section.get("scores")

        if not isinstance(scores, list):
            raise ValueError("근거 지표 목록은 리스트여야 합니다.")

        for score in scores:
            if not isinstance(score, dict):
                raise ValueError("근거 지표는 객체여야 합니다.")

            name = score.get("name")

            if not isinstance(name, str) or not name.strip():
                raise ValueError("유효하지 않은 반환 근거 경로입니다.")

            if "value" not in score:
                raise ValueError(
                    f"반환 근거에 값이 없습니다: {name}"
                )

            if name not in returned_evidence:
                returned_evidence[name] = []

            returned_evidence[name].append(
                score["value"]
            )

    # 2. 영역 내부 및 영역 간 중복 경로를 확인한다.
    duplicate_paths = sorted(
        path
        for path, values in returned_evidence.items()
        if len(values) > 1
    )

    covered_paths = []
    missing_paths = []
    mismatched_paths = []

    # 3. 필수 지표별 반환 여부와 정확성을 확인한다.
    for path in sorted(required_evidence):
        expected = required_evidence[path]

        if path not in returned_evidence:
            missing_paths.append(path)
            continue

        actual_values = returned_evidence[path]

        # 값과 자료형이 모두 일치해야 한다.
        all_match = all(
            is_available_evidence(actual)
            and type(expected) is type(actual)
            and expected == actual
            for actual in actual_values
        )

        if not all_match:
            mismatched_paths.append(path)

        # 정확한 값을 한 번만 반환해야 충족으로 인정한다.
        if len(actual_values) == 1 and all_match:
            covered_paths.append(path)

    # 4. 필수 근거 충족률을 계산한다.
    required_count = len(required_evidence)
    covered_count = len(covered_paths)

    if required_count > 0:
        coverage_percent = round(
            covered_count / required_count * 100,
            2,
        )
    else:
        coverage_percent = None

    # 5. 필수 근거 검증 통과 여부를 판단한다.
    passed = (
        required_count > 0
        and covered_count == required_count
        and not duplicate_paths
        and not unavailable_paths
    )

    # 6. 상세 검증 결과를 반환한다.
    return {
        "required_count": required_count,
        "covered_count": covered_count,
        "covered_paths": covered_paths,
        "missing_paths": missing_paths,
        "mismatched_paths": mismatched_paths,
        "duplicate_paths": duplicate_paths,
        "unavailable_paths": unavailable_paths,
        "coverage_percent": coverage_percent,
        "passed": passed,
    }


def validate_required_evidence_v3(
    required_result: dict[str, Any],
    evidence_scores: list[dict[str, Any]],
) -> dict[str, Any]:
    required = required_result["required_evidence"]

    unavailable = sorted(
        set(required_result["unavailable_paths"])
    )

    required_unavailable = sorted(
        set(required) & set(unavailable)
    )

    check = validate_required_evidence(
        required_result={
            **required_result,
            "unavailable_paths": required_unavailable,
        },
        evidence_scores=evidence_scores,
    )

    returned_paths = {
        score["name"]
        for section in evidence_scores
        for score in section["scores"]
    }

    unexpected_paths = sorted(
        returned_paths - set(required)
    )

    check["unavailable_paths"] = unavailable
    check["required_unavailable_paths"] = required_unavailable
    check["optional_unavailable_paths"] = sorted(
        set(unavailable) - set(required)
    )
    check["unexpected_paths"] = unexpected_paths

    if unexpected_paths:
        check["passed"] = False

    return check
