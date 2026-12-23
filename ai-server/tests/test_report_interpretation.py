"""보고서 해석 정책 및 해석 계획 생성 모듈(app/report_interpretation.py) 테스트.

- 운영 코드, 정책 JSON, 전문 지식 JSON, 임베딩 파일은 읽기 전용으로만 사용한다.
- 변형이 필요한 경우 deepcopy 또는 tmp_path 임시 파일만 사용한다.
- 실제 LLM/임베딩 API 호출과 외부 네트워크 접속은 차단한다.
- 테스트 이름 접두사(test_A_ ~ test_H_)는 작업 지시서의 테스트 영역을 나타낸다.
"""

from __future__ import annotations

import hashlib
import json
import math
import socket

from copy import deepcopy
from decimal import Decimal
from pathlib import Path

import pytest

from app import report_interpretation as ri
from app.interpretation_rules import KNOWLEDGE_DIR
from app.report_interpretation import (
    _evaluate_condition,
    _evaluate_condition_item,
    _evaluate_or,
    _is_available_plan_evidence,
    _normalize_nonnegative_numeric,
    _normalize_signed_integer,
    build_control_interpretation_plan,
    load_control_interpretation_policy,
    load_interpretation_policy,
    validate_interpretation_policy,
)


POLICY_FILE = KNOWLEDGE_DIR / "control_interpretation_policy.json"
CONTEXT_FILE = KNOWLEDGE_DIR / "control_context.json"

# 합성 구조적 요약표 fixture(저장소 포함, 실제 내담자 정보 아님).
# 출처: v6/v7 비교용 합성 부호 22개를 백엔드 calculateSummary(...).sections()로 계산한 결과를
# 바이트 그대로 복사했다. 특정 PC의 Desktop 경로에 의존하지 않도록 테스트 파일 기준 상대경로를 쓴다.
SYNTHETIC_SUMMARY = (
    Path(__file__).resolve().parent
    / "data"
    / "synthetic_structural_summary_sections.json"
)

# 원본 합성 요약표의 SHA-256(줄바꿈을 LF로 정규화한 값).
# 원본은 CRLF 파일이라 Git 체크아웃 환경(autocrlf, Linux CI)에 따라 줄바꿈이 달라질 수 있어 정규화해 비교한다.
SYNTHETIC_SUMMARY_SHA256 = "c16ce954d8d51f02491ca0bb8761b36590caa431421157f92683737857f2d8f6"

ALL_PLAN_PATHS = [
    "core.EA",
    "core.Adj D",
    "core.EB.left",
    "core.EB.right",
    "core.L",
    "core.R",
]

VALID_EVIDENCE = {
    "core.EA": "3.5",
    "core.Adj D": "-3",
    "core.EB.left": "2",
    "core.EB.right": "1.5",
    "core.L": 0.57,
    "core.R": 22,
}


# ---------------------------------------------------------------------------
# 공통 안전장치 및 픽스처
# ---------------------------------------------------------------------------

@pytest.fixture(autouse=True)
def _block_external_network(monkeypatch):
    """루프백 이외의 소켓 접속을 차단한다."""

    original_connect = socket.socket.connect

    def guarded_connect(self, address, *args, **kwargs):
        host = address[0] if isinstance(address, tuple) else address

        if host not in ("127.0.0.1", "::1", "localhost"):
            raise RuntimeError(f"외부 네트워크 접속 차단: {host}")

        return original_connect(self, address, *args, **kwargs)

    monkeypatch.setattr(socket.socket, "connect", guarded_connect)


def _file_sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _read_raw(path: Path):
    return json.loads(path.read_text(encoding="utf-8"))


@pytest.fixture(scope="module")
def raw_policy():
    return _read_raw(POLICY_FILE)


@pytest.fixture(scope="module")
def raw_context():
    return _read_raw(CONTEXT_FILE)


@pytest.fixture
def policy(raw_policy):
    return deepcopy(raw_policy)


@pytest.fixture
def context(raw_context):
    return deepcopy(raw_context)


def _entry(data, knowledge_id):
    for item in data["entries"]:
        if item["knowledge_id"] == knowledge_id:
            return item
    raise KeyError(knowledge_id)


def _eb_condition(data):
    return deepcopy(_entry(data, "CONTROL_CONTEXT_002")["conditions"][0])


def _plan_entry(plan, indicator):
    for item in plan["entries"]:
        if item["indicator"] == indicator:
            return item
    raise KeyError(indicator)


def _write_pair(tmp_path: Path, policy_text: str, context_text: str) -> Path:
    directory = tmp_path / "knowledge"
    directory.mkdir()
    (directory / "control_interpretation_policy.json").write_bytes(
        policy_text.encode("utf-8")
    )
    (directory / "control_context.json").write_bytes(
        context_text.encode("utf-8")
    )
    return directory


# ===========================================================================
# A. 정책 로딩 및 구조 검증
# ===========================================================================

def test_A_load_default_policy_succeeds():
    loaded = load_control_interpretation_policy()

    assert loaded["policy_version"] == "v1"
    assert loaded["cluster"] == "control"
    assert [e["indicator"] for e in loaded["entries"]] == ["EA", "EB", "Lambda"]


def test_A_load_with_explicit_paths_matches_default():
    assert load_interpretation_policy(POLICY_FILE, CONTEXT_FILE) == (
        load_control_interpretation_policy(KNOWLEDGE_DIR)
    )


def test_A_validate_returns_same_object(policy, context):
    assert validate_interpretation_policy(policy, context) is policy


@pytest.mark.parametrize("bad", [None, [], "policy", 1, True])
def test_A_policy_must_be_object(bad, context):
    with pytest.raises(ValueError, match="객체가 필요"):
        validate_interpretation_policy(bad, context)


@pytest.mark.parametrize("bad", [None, [], "context", 1])
def test_A_context_must_be_object(policy, bad):
    with pytest.raises(ValueError, match="객체가 필요"):
        validate_interpretation_policy(policy, bad)


@pytest.mark.parametrize(
    "field",
    [
        "schema_version",
        "policy_version",
        "cluster",
        "cluster_name",
        "policy_type",
        "clinical_review_status",
        "entries",
    ],
)
def test_A_policy_top_level_missing_field(policy, context, field):
    del policy[field]

    with pytest.raises(ValueError, match="필수 필드 누락"):
        validate_interpretation_policy(policy, context)


def test_A_policy_top_level_extra_field(policy, context):
    policy["extra"] = 1

    with pytest.raises(ValueError, match="지원하지 않는 필드"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize(
    "field",
    [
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
    ],
)
def test_A_policy_entry_missing_field(policy, context, field):
    del policy["entries"][0][field]

    with pytest.raises(ValueError, match="필수 필드 누락"):
        validate_interpretation_policy(policy, context)


def test_A_policy_entry_extra_field(policy, context):
    policy["entries"][1]["note"] = "x"

    with pytest.raises(ValueError, match="지원하지 않는 필드"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize(
    "field",
    ["condition_id", "operator", "items", "on_matched", "on_not_matched", "on_unknown"],
)
def test_A_condition_missing_field(policy, context, field):
    del _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0][field]

    with pytest.raises(ValueError, match="필수 필드 누락"):
        validate_interpretation_policy(policy, context)


def test_A_condition_extra_field(policy, context):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["extra"] = 1

    with pytest.raises(ValueError, match="지원하지 않는 필드"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize("field", ["path", "value_type", "operator", "value"])
def test_A_condition_item_missing_field(policy, context, field):
    del _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["items"][0][field]

    with pytest.raises(ValueError, match="필수 필드 누락"):
        validate_interpretation_policy(policy, context)


def test_A_condition_item_extra_field(policy, context):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["items"][1]["x"] = 1

    with pytest.raises(ValueError, match="지원하지 않는 필드"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize(
    "field",
    ["requires_age", "automatic_normative_interpretation", "thresholds_available"],
)
def test_A_normative_policy_missing_field(policy, context, field):
    del policy["entries"][0]["normative_policy"][field]

    with pytest.raises(ValueError, match="필수 필드 누락"):
        validate_interpretation_policy(policy, context)


def test_A_normative_policy_extra_field(policy, context):
    policy["entries"][0]["normative_policy"]["age_table"] = False

    with pytest.raises(ValueError, match="지원하지 않는 필드"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize(
    ("field", "value", "message"),
    [
        ("schema_version", "2.0", "스키마 버전"),
        ("policy_version", "v2", "해석 정책 버전"),
        ("policy_type", "required_evidence", "해석 정책 유형"),
        ("cluster", "affect", "해석 영역"),
        ("clinical_review_status", "approved", "pending"),
        ("cluster_name", "   ", "비어 있지 않은 문자열"),
        ("entries", [], "해석 정책 항목"),
        ("entries", {}, "해석 정책 항목"),
    ],
)
def test_A_policy_top_level_invalid_value(policy, context, field, value, message):
    policy[field] = value

    with pytest.raises(ValueError, match=message):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize(
    ("field", "value", "message"),
    [
        ("schema_version", "2.0", "전문 지식 스키마"),
        ("cluster", "affect", "해석 영역이 일치"),
        ("cluster_name", "다른 이름", "해석 영역 이름"),
        ("knowledge_type", "rule", "전문 지식 유형"),
        ("entries", [], "전문 지식 항목"),
    ],
)
def test_A_context_top_level_invalid_value(policy, context, field, value, message):
    context[field] = value

    with pytest.raises(ValueError, match=message):
        validate_interpretation_policy(policy, context)


def test_A_duplicate_policy_id_rejected(policy, context):
    policy["entries"][1]["policy_id"] = policy["entries"][0]["policy_id"]

    with pytest.raises(ValueError, match="중복 정책 ID"):
        validate_interpretation_policy(policy, context)


def test_A_duplicate_context_knowledge_id_rejected(policy, context):
    context["entries"][1]["knowledge_id"] = context["entries"][0]["knowledge_id"]

    with pytest.raises(ValueError, match="중복 전문 지식 ID"):
        validate_interpretation_policy(policy, context)


def test_A_duplicate_policy_knowledge_reference_rejected(policy, context):
    policy["entries"][1]["knowledge_id"] = policy["entries"][0]["knowledge_id"]

    with pytest.raises(ValueError, match="중복 전문 지식 참조"):
        validate_interpretation_policy(policy, context)


def test_A_unknown_knowledge_reference_rejected(policy, context):
    policy["entries"][0]["knowledge_id"] = "CONTROL_CONTEXT_999"

    with pytest.raises(ValueError, match="존재하지 않는 전문 지식"):
        validate_interpretation_policy(policy, context)


def test_A_unreferenced_context_entry_rejected(policy, context):
    extra = deepcopy(context["entries"][0])
    extra["knowledge_id"] = "CONTROL_CONTEXT_004"
    context["entries"].append(extra)

    with pytest.raises(ValueError, match="참조 범위"):
        validate_interpretation_policy(policy, context)


def test_A_missing_policy_entry_rejected(policy, context):
    policy["entries"].pop()

    with pytest.raises(ValueError, match="참조 범위"):
        validate_interpretation_policy(policy, context)


def test_A_indicator_mismatch_rejected(policy, context):
    policy["entries"][0]["indicator"] = "Adj D"

    with pytest.raises(ValueError, match="지표 이름 불일치"):
        validate_interpretation_policy(policy, context)


def test_A_contract_indicator_mismatch_rejected(policy, context):
    # 정책과 전문 지식을 동시에 바꿔도 필수 계약에서 차단되어야 한다.
    policy["entries"][0]["indicator"] = "EA2"
    context["entries"][0]["indicator"] = "EA2"

    with pytest.raises(ValueError, match="필수 정책 지표 불일치"):
        validate_interpretation_policy(policy, context)


def test_A_contract_policy_id_mismatch_rejected(policy, context):
    policy["entries"][0]["policy_id"] = "CONTROL_POLICY_101"

    with pytest.raises(ValueError, match="필수 정책 ID 불일치"):
        validate_interpretation_policy(policy, context)


def test_A_required_path_not_in_related_paths_rejected(policy, context):
    policy["entries"][0]["required_paths"].append("core.Foo")

    with pytest.raises(ValueError, match="관련 지표에 없는 필수 검토 경로"):
        validate_interpretation_policy(policy, context)


def test_A_required_path_in_related_but_outside_contract_rejected(policy, context):
    # core.L은 EA 전문 지식의 related_paths에 존재하지만 계약 범위 밖이다.
    policy["entries"][0]["required_paths"].append("core.L")

    with pytest.raises(ValueError, match="필수 검토 경로 불일치"):
        validate_interpretation_policy(policy, context)


def test_A_required_path_duplicate_rejected(policy, context):
    policy["entries"][0]["required_paths"].append("core.EA")

    with pytest.raises(ValueError, match="중복 항목"):
        validate_interpretation_policy(policy, context)


def test_A_condition_path_not_in_required_paths_rejected(policy, context):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["items"][0]["path"] = "core.L"

    with pytest.raises(ValueError, match="필수 검토 경로에 없는 조건 경로"):
        validate_interpretation_policy(policy, context)


def test_A_condition_duplicate_path_rejected(policy, context):
    items = _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["items"]
    items[1]["path"] = items[0]["path"]

    with pytest.raises(ValueError, match="중복 조건 경로"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize("operator", ["and", "not", "OR", "xor"])
def test_A_unsupported_condition_operator_rejected(policy, context, operator):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["operator"] = operator

    with pytest.raises(ValueError, match="지원하지 않는 조건 연산자"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize("operator", ["gt", "lt", "ne", "ge", "EQ", "=="])
def test_A_unsupported_comparison_operator_rejected(policy, context, operator):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["items"][0]["operator"] = operator

    with pytest.raises(ValueError, match="지원하지 않는 비교 연산자"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize("value_type", ["numeric", "integer", "string", "signed_integer"])
def test_A_unsupported_value_type_rejected(policy, context, value_type):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["items"][0]["value_type"] = value_type

    with pytest.raises(ValueError, match="지원하지 않는 값 유형"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize(
    "value",
    [False, True, 0.0, -0.0, "0", None, 1, -1, [0], {"v": 0}],
    ids=["False", "True", "0.0", "-0.0", "str0", "None", "1", "-1", "list", "dict"],
)
def test_A_threshold_value_must_be_integer_zero(policy, context, value):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["items"][0]["value"] = value

    with pytest.raises(ValueError, match="정수 0 비교만"):
        validate_interpretation_policy(policy, context)


def test_A_condition_items_empty_rejected(policy, context):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["items"] = []

    with pytest.raises(ValueError, match="조건 항목이 필요"):
        validate_interpretation_policy(policy, context)


def test_A_eb_condition_single_item_rejected(policy, context):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["items"].pop()

    with pytest.raises(ValueError, match="양쪽 구성값"):
        validate_interpretation_policy(policy, context)


def test_A_eb_condition_missing_rejected(policy, context):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"] = []

    with pytest.raises(ValueError, match="필수 조건 수 불일치"):
        validate_interpretation_policy(policy, context)


def test_A_eb_condition_id_changed_rejected(policy, context):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["condition_id"] = "CONTROL_CONDITION_999"

    with pytest.raises(ValueError, match="EB 필수 조건 ID"):
        validate_interpretation_policy(policy, context)


def test_A_condition_added_to_ea_rejected(policy, context):
    extra = _eb_condition(policy)
    extra["condition_id"] = "CONTROL_CONDITION_900"
    extra["items"] = [
        {"path": "core.EA", "value_type": "nonnegative_numeric", "operator": "eq", "value": 0}
    ]
    policy["entries"][0]["conditions"].append(extra)

    with pytest.raises(ValueError, match="필수 조건 수 불일치"):
        validate_interpretation_policy(policy, context)


def test_A_duplicate_condition_id_rejected(policy, context):
    dup = _eb_condition(policy)
    dup["items"] = [
        {"path": "core.EA", "value_type": "nonnegative_numeric", "operator": "eq", "value": 0}
    ]
    policy["entries"][0]["conditions"].append(dup)

    with pytest.raises(ValueError, match="중복 condition_id"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize("field", ["on_matched", "on_not_matched", "on_unknown"])
@pytest.mark.parametrize("value", ["", "  ", None, 1])
def test_A_condition_guidance_must_be_text(policy, context, field, value):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0][field] = value

    with pytest.raises(ValueError, match="비어 있지 않은 문자열"):
        validate_interpretation_policy(policy, context)


def test_A_conditions_must_be_list(policy, context):
    policy["entries"][0]["conditions"] = {}

    with pytest.raises(ValueError, match="리스트"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize("field", ["review_requirements", "interpretation_limits", "required_paths"])
@pytest.mark.parametrize("value", [[], "text", [""], [1], None])
def test_A_text_list_fields_validated(policy, context, field, value):
    policy["entries"][0][field] = value

    with pytest.raises(ValueError):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize("value", ["", "  ", None, ["x"]])
def test_A_unavailable_policy_must_be_text(policy, context, value):
    policy["entries"][0]["unavailable_policy"] = value

    with pytest.raises(ValueError, match="비어 있지 않은 문자열"):
        validate_interpretation_policy(policy, context)


def test_A_definition_field_must_be_description(policy, context):
    policy["entries"][0]["definition_field"] = "report_guidance"

    with pytest.raises(ValueError, match="정의 참조 필드"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize(
    ("field", "value", "message"),
    [
        ("verification_status", "unverified", "출처가 확인되지 않은"),
        ("clinical_review_status", "approved", "임상 검토 상태 불일치"),
        ("description", "", "description"),
        ("related_paths", [], "related_paths"),
    ],
)
def test_A_context_entry_invalid(policy, context, field, value, message):
    context["entries"][0][field] = value

    with pytest.raises(ValueError, match=message):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize(
    ("index", "field"),
    [
        (0, "requires_age"),
        (0, "automatic_normative_interpretation"),
        (0, "thresholds_available"),
        (2, "response_count_thresholds_available"),
    ],
)
@pytest.mark.parametrize("value", [0, 1, "false", None], ids=["int0", "int1", "str", "None"])
def test_A_normative_policy_values_must_be_bool(policy, context, index, field, value):
    policy["entries"][index]["normative_policy"][field] = value

    with pytest.raises(ValueError, match="bool이 필요"):
        validate_interpretation_policy(policy, context)


def test_A_normative_requires_age_mismatch_rejected(policy, context):
    policy["entries"][0]["normative_policy"]["requires_age"] = False

    with pytest.raises(ValueError, match="연령 정책과 일치하지"):
        validate_interpretation_policy(policy, context)


def test_A_context_requires_age_not_bool_rejected(policy, context):
    context["entries"][0]["requires_age_for_normative_interpretation"] = "true"

    with pytest.raises(ValueError, match="연령 정책이 유효하지"):
        validate_interpretation_policy(policy, context)


def test_A_context_automatic_normative_true_rejected(policy, context):
    context["entries"][0]["automatic_normative_interpretation"] = True

    with pytest.raises(ValueError, match="자동 규준 정책이 일치하지"):
        validate_interpretation_policy(policy, context)


def test_A_automatic_normative_interpretation_rejected(policy, context):
    policy["entries"][0]["normative_policy"]["automatic_normative_interpretation"] = True

    with pytest.raises(ValueError, match="자동 규준 판단"):
        validate_interpretation_policy(policy, context)


def test_A_thresholds_available_rejected(policy, context):
    policy["entries"][1]["normative_policy"]["thresholds_available"] = True

    with pytest.raises(ValueError, match="규준 기준값"):
        validate_interpretation_policy(policy, context)


def test_A_response_count_thresholds_available_rejected(policy, context):
    policy["entries"][2]["normative_policy"]["response_count_thresholds_available"] = True

    with pytest.raises(ValueError, match="반응 수 판단 기준값"):
        validate_interpretation_policy(policy, context)


def test_A_lambda_response_count_limit_removed_rejected(policy, context):
    del policy["entries"][2]["normative_policy"]["response_count_thresholds_available"]

    with pytest.raises(ValueError, match="Lambda 정책의 반응 수 판단 제한"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize("index", [0, 1])
def test_A_response_count_policy_outside_lambda_rejected(policy, context, index):
    policy["entries"][index]["normative_policy"]["response_count_thresholds_available"] = False

    with pytest.raises(ValueError, match="지원하지 않는 반응 수 판단 정책"):
        validate_interpretation_policy(policy, context)


def test_A_json_duplicate_key_rejected(tmp_path, raw_context):
    policy_text = POLICY_FILE.read_text(encoding="utf-8").replace(
        '"schema_version": "1.0",',
        '"schema_version": "1.0",\n  "schema_version": "1.0",',
        1,
    )
    directory = _write_pair(
        tmp_path, policy_text, CONTEXT_FILE.read_text(encoding="utf-8")
    )

    with pytest.raises(ValueError, match="중복 JSON 키"):
        load_control_interpretation_policy(directory)


def test_A_json_nested_duplicate_key_in_context_rejected(tmp_path):
    context_text = CONTEXT_FILE.read_text(encoding="utf-8").replace(
        '"step": 2,', '"step": 2,\n      "step": 2,', 1
    )
    directory = _write_pair(
        tmp_path, POLICY_FILE.read_text(encoding="utf-8"), context_text
    )

    with pytest.raises(ValueError, match="중복 JSON 키"):
        load_control_interpretation_policy(directory)


@pytest.mark.parametrize("constant", ["NaN", "Infinity", "-Infinity"])
def test_A_json_nonfinite_number_rejected(tmp_path, constant):
    policy_text = POLICY_FILE.read_text(encoding="utf-8").replace(
        '"schema_version": "1.0",',
        f'"schema_version": "1.0",\n  "x": {constant},',
        1,
    )
    directory = _write_pair(
        tmp_path, policy_text, CONTEXT_FILE.read_text(encoding="utf-8")
    )

    with pytest.raises(ValueError, match="유효하지 않은 JSON 상수"):
        load_control_interpretation_policy(directory)


def test_A_json_nonfinite_number_in_context_rejected(tmp_path):
    context_text = CONTEXT_FILE.read_text(encoding="utf-8").replace(
        '"step": 2,', '"step": NaN,', 1
    )
    directory = _write_pair(
        tmp_path, POLICY_FILE.read_text(encoding="utf-8"), context_text
    )

    with pytest.raises(ValueError, match="유효하지 않은 JSON 상수"):
        load_control_interpretation_policy(directory)


def test_A_missing_policy_file_raises(tmp_path):
    with pytest.raises(FileNotFoundError):
        load_control_interpretation_policy(tmp_path)


# ===========================================================================
# B. 내용 무결성 검증
# ===========================================================================

def test_B_expected_hashes_match_current_files(raw_policy, raw_context):
    assert ri._canonical_json_sha256(raw_policy) == ri.EXPECTED_POLICY_SHA256
    assert ri._canonical_json_sha256(raw_context) == ri.EXPECTED_CONTEXT_SHA256


def _assert_context_integrity_fail(policy, context):
    with pytest.raises(ValueError, match="전문 지식 내용 무결성 검증 실패"):
        validate_interpretation_policy(policy, context)


def _assert_policy_integrity_fail(policy, context):
    with pytest.raises(ValueError, match="해석 정책 내용 무결성 검증 실패"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize("index", [0, 1, 2])
def test_B_definition_change_rejected(policy, context, index):
    context["entries"][index]["description"] += " 추가 문장."
    _assert_context_integrity_fail(policy, context)


@pytest.mark.parametrize(
    "field", ["report_guidance", "limitations", "related_paths"]
)
def test_B_context_array_order_change_rejected(policy, context, field):
    context["entries"][0][field].reverse()
    _assert_context_integrity_fail(policy, context)


def test_B_context_source_page_change_rejected(policy, context):
    context["entries"][0]["source"]["printed_pages"][0] = 49
    _assert_context_integrity_fail(policy, context)


@pytest.mark.parametrize("index", [0, 1, 2])
def test_B_review_requirement_deleted_rejected(policy, context, index):
    policy["entries"][index]["review_requirements"].pop()
    _assert_policy_integrity_fail(policy, context)


@pytest.mark.parametrize("index", [0, 1, 2])
def test_B_review_requirement_changed_rejected(policy, context, index):
    policy["entries"][index]["review_requirements"][0] = "임의로 바꾼 문장."
    _assert_policy_integrity_fail(policy, context)


@pytest.mark.parametrize("index", [0, 1, 2])
def test_B_interpretation_limit_deleted_rejected(policy, context, index):
    policy["entries"][index]["interpretation_limits"].pop(0)
    _assert_policy_integrity_fail(policy, context)


@pytest.mark.parametrize("index", [0, 1, 2])
def test_B_interpretation_limit_changed_rejected(policy, context, index):
    policy["entries"][index]["interpretation_limits"][-1] += "!"
    _assert_policy_integrity_fail(policy, context)


@pytest.mark.parametrize("field", ["on_matched", "on_not_matched", "on_unknown"])
def test_B_condition_guidance_changed_rejected(policy, context, field):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0][field] = "변경된 지침."
    _assert_policy_integrity_fail(policy, context)


@pytest.mark.parametrize("index", [0, 1, 2])
def test_B_unavailable_policy_changed_rejected(policy, context, index):
    policy["entries"][index]["unavailable_policy"] += " "
    _assert_policy_integrity_fail(policy, context)


@pytest.mark.parametrize(
    ("index", "remove"),
    [(0, "core.Adj D"), (1, "core.EA"), (2, "core.R"), (2, "core.Adj D")],
)
def test_B_required_path_removed_rejected(policy, context, index, remove):
    policy["entries"][index]["required_paths"].remove(remove)

    with pytest.raises(ValueError, match="필수 검토 경로 불일치"):
        validate_interpretation_policy(policy, context)


def test_B_eb_condition_path_swapped_to_other_required_path_rejected(policy, context):
    _entry(policy, "CONTROL_CONTEXT_002")["conditions"][0]["items"][1]["path"] = "core.EA"

    with pytest.raises(ValueError, match="EB 조건 대상 경로"):
        validate_interpretation_policy(policy, context)


def test_B_knowledge_version_changed_on_both_sides_rejected(policy, context):
    # 양쪽을 함께 바꿔 구조 검증을 통과해도 내용 무결성에서 차단되어야 한다.
    for item in policy["entries"]:
        item["source_knowledge_version"] = "v2"
    for item in context["entries"]:
        item["knowledge_version"] = "v2"

    _assert_policy_integrity_fail(policy, context)


def test_B_source_knowledge_version_mismatch_rejected(policy, context):
    policy["entries"][0]["source_knowledge_version"] = "v2"

    with pytest.raises(ValueError, match="전문 지식 버전 불일치"):
        validate_interpretation_policy(policy, context)


def test_B_policy_version_changed_rejected(policy, context):
    policy["policy_version"] = "v1.1"

    with pytest.raises(ValueError, match="해석 정책 버전"):
        validate_interpretation_policy(policy, context)


@pytest.mark.parametrize(
    "mutate",
    [
        lambda p: p["entries"].reverse(),
        lambda p: p["entries"][0]["required_paths"].reverse(),
        lambda p: p["entries"][1]["required_paths"].reverse(),
        lambda p: p["entries"][0]["review_requirements"].reverse(),
        lambda p: p["entries"][2]["interpretation_limits"].reverse(),
        lambda p: _entry(p, "CONTROL_CONTEXT_002")["conditions"][0]["items"].reverse(),
    ],
    ids=["entries", "ea_paths", "eb_paths", "ea_review", "lambda_limits", "eb_items"],
)
def test_B_policy_array_order_change_rejected(policy, context, mutate):
    mutate(policy)
    _assert_policy_integrity_fail(policy, context)


def test_B_context_entries_order_change_rejected(policy, context):
    context["entries"].reverse()
    _assert_context_integrity_fail(policy, context)


def test_B_key_order_change_allowed(raw_policy, raw_context):
    def reverse_keys(value):
        if isinstance(value, dict):
            return {k: reverse_keys(value[k]) for k in reversed(list(value))}
        if isinstance(value, list):
            return [reverse_keys(v) for v in value]
        return value

    policy = reverse_keys(raw_policy)
    context = reverse_keys(raw_context)

    assert list(policy) != list(raw_policy)
    assert validate_interpretation_policy(policy, context) == raw_policy


@pytest.mark.parametrize("indent", [None, 0, 1, 4, "\t"])
def test_B_indentation_change_allowed(tmp_path, raw_policy, raw_context, indent):
    directory = _write_pair(
        tmp_path,
        json.dumps(raw_policy, ensure_ascii=False, indent=indent),
        json.dumps(raw_context, ensure_ascii=False, indent=indent),
    )

    assert load_control_interpretation_policy(directory) == raw_policy


def test_B_sorted_keys_file_allowed(tmp_path, raw_policy, raw_context):
    directory = _write_pair(
        tmp_path,
        json.dumps(raw_policy, ensure_ascii=False, sort_keys=True, indent=2),
        json.dumps(raw_context, ensure_ascii=False, sort_keys=True, indent=2),
    )

    assert load_control_interpretation_policy(directory) == raw_policy


def test_B_unicode_escape_allowed(tmp_path, raw_policy, raw_context):
    policy_text = json.dumps(raw_policy, ensure_ascii=True, indent=2)
    context_text = json.dumps(raw_context, ensure_ascii=True, indent=2)

    assert "\\u" in policy_text and "통제" not in policy_text

    directory = _write_pair(tmp_path, policy_text, context_text)

    assert load_control_interpretation_policy(directory) == raw_policy


def test_B_crlf_line_endings_allowed(tmp_path):
    policy_text = POLICY_FILE.read_text(encoding="utf-8").replace("\r\n", "\n").replace("\n", "\r\n")
    context_text = CONTEXT_FILE.read_text(encoding="utf-8").replace("\r\n", "\n").replace("\n", "\r\n")

    directory = _write_pair(tmp_path, policy_text, context_text)

    assert b"\r\n" in (directory / "control_interpretation_policy.json").read_bytes()
    assert load_control_interpretation_policy(directory) == _read_raw(POLICY_FILE)


def test_B_unicode_escape_and_crlf_combined_allowed(tmp_path, raw_policy, raw_context):
    directory = _write_pair(
        tmp_path,
        json.dumps(raw_policy, ensure_ascii=True, indent=3).replace("\n", "\r\n"),
        json.dumps(raw_context, ensure_ascii=True, indent=3).replace("\n", "\r\n"),
    )

    assert load_control_interpretation_policy(directory) == raw_policy


def test_B_text_whitespace_inside_value_is_content_change(policy, context):
    policy["cluster_name"] = policy["cluster_name"] + " "
    context["cluster_name"] = context["cluster_name"] + " "

    _assert_policy_integrity_fail(policy, context)


def test_B_numeric_type_change_in_context_rejected(policy, context):
    # 2 -> 2.0 은 정규화 JSON 문자열이 달라 내용 변경으로 차단된다.
    context["entries"][0]["step"] = 2.0
    _assert_context_integrity_fail(policy, context)


def test_B_build_plan_rejects_tampered_policy(policy, context):
    policy["entries"][0]["review_requirements"][0] = "변조"

    with pytest.raises(ValueError, match="무결성"):
        build_control_interpretation_plan(policy, context, dict(VALID_EVIDENCE))


def test_B_build_plan_rejects_tampered_context(policy, context):
    context["entries"][2]["description"] = "변조된 정의"

    with pytest.raises(ValueError, match="무결성"):
        build_control_interpretation_plan(policy, context, dict(VALID_EVIDENCE))


# ===========================================================================
# C. 숫자값 정규화
# ===========================================================================

NONNEG_CASES = [
    # (id, 입력, 기대값)
    ("int_0", 0, Decimal(0)),
    ("int_5", 5, Decimal(5)),
    ("int_neg", -1, None),
    ("float_0", 0.0, Decimal(0)),
    ("float_neg0", -0.0, Decimal(0)),
    ("float_pos", 0.57, Decimal("0.57")),
    ("float_neg", -0.5, None),
    ("str_0", "0", Decimal(0)),
    ("str_00", "00", Decimal(0)),
    ("str_0_0", "0.0", Decimal(0)),
    ("str_neg0", "-0", Decimal(0)),
    ("str_neg0_0", "-0.0", Decimal(0)),
    ("str_plus", "+5", Decimal(5)),
    ("str_pos", "3.5", Decimal("3.5")),
    ("str_neg", "-3", None),
    ("str_spaces", "  7 ", Decimal(7)),
    ("str_leading_zero", "00012", Decimal(12)),
    ("bool_True", True, None),
    ("bool_False", False, None),
    ("None", None, None),
    ("empty", "", None),
    ("blank", "   ", None),
    ("NA", "N/A", None),
    ("dash", "-", None),
    ("nan_float", float("nan"), None),
    ("inf_float", float("inf"), None),
    ("ninf_float", float("-inf"), None),
    ("nan_str", "NaN", None),
    ("inf_str", "Infinity", None),
    ("ninf_str", "-Infinity", None),
    ("exp_str", "1e3", None),
    ("exp_str_upper", "1E-2", None),
    ("comma_str", "1,000", None),
    ("list", [0], None),
    ("dict", {"v": 0}, None),
    ("tiny_str", "0." + "0" * 80 + "1", Decimal("1E-81")),
    ("huge_int", 10 ** 400, Decimal(10 ** 400)),
    ("huge_str", "9" * 200, Decimal("9" * 200)),
    ("huge_decimal_str", "1" + "0" * 60 + ".5", Decimal("1" + "0" * 60 + ".5")),
    ("precision_boundary", "0.1234567890123456789012345678901", Decimal("0.1234567890123456789012345678901")),
    ("float_max", 1e308, Decimal("1E+308")),
    ("float_min_pos", 5e-324, Decimal("5E-324")),
    ("trailing_dot", "1.", None),
    ("leading_dot", ".5", None),
    ("double_sign", "--1", None),
    ("fullwidth_digit", "３", None),
    ("arabic_indic_digit", "٣", None),
    ("superscript_digit", "²", None),
    ("hex_str", "0x10", None),
    ("underscore_str", "1_000", None),
    ("inner_space", "1 0", None),
    ("decimal_obj", Decimal("1"), None),
    ("bytes", b"1", None),
    ("complex", 1j, None),
]


@pytest.mark.parametrize(
    ("value", "expected"),
    [case[1:] for case in NONNEG_CASES],
    ids=[case[0] for case in NONNEG_CASES],
)
def test_C_normalize_nonnegative_numeric(value, expected):
    result = _normalize_nonnegative_numeric(value)

    if expected is None:
        assert result is None
    else:
        assert isinstance(result, Decimal)
        assert result == expected
        assert result.is_finite()
        assert not result.is_signed()


def test_C_normalize_nonnegative_zero_has_no_sign():
    for value in (-0.0, "-0", "-0.0", "+0"):
        result = _normalize_nonnegative_numeric(value)
        assert result == 0
        assert not result.is_signed()


def test_C_normalize_does_not_mutate_input():
    values = ["3.5", 0.57, 22, [1], {"a": 1}]
    snapshot = deepcopy(values)

    for value in values:
        _normalize_nonnegative_numeric(value)
        _normalize_signed_integer(value)

    assert values == snapshot


SIGNED_INT_CASES = [
    ("int_0", 0, Decimal(0)),
    ("int_pos", 22, Decimal(22)),
    ("int_neg", -3, Decimal(-3)),
    ("float_int", 22.0, Decimal(22)),
    ("float_neg_int", -3.0, Decimal(-3)),
    ("float_neg0", -0.0, Decimal(0)),
    ("float_frac", 21.5, None),
    ("str_int", "-3", Decimal(-3)),
    ("str_pos", "22", Decimal(22)),
    ("str_int_dot0", "22.0", Decimal(22)),
    ("str_neg0", "-0", Decimal(0)),
    ("str_frac", "-3.5", None),
    ("str_tiny_frac", "1.0000000000000000000000000000001", None),
    ("str_huge_int_dot0", "1" + "0" * 60 + ".0", Decimal("1" + "0" * 60)),
    ("str_huge_frac", "1" + "0" * 60 + ".5", None),
    ("huge_int", 10 ** 400, Decimal(10 ** 400)),
    ("bool_True", True, None),
    ("bool_False", False, None),
    ("None", None, None),
    ("empty", "", None),
    ("blank", " ", None),
    ("NA", "N/A", None),
    ("dash", "-", None),
    ("nan", float("nan"), None),
    ("inf", float("inf"), None),
    ("ninf", float("-inf"), None),
    ("exp", "1e2", None),
    ("comma", "-1,000", None),
    ("list", [1], None),
    ("dict", {}, None),
    ("fullwidth", "－３", None),
]


@pytest.mark.parametrize(
    ("value", "expected"),
    [case[1:] for case in SIGNED_INT_CASES],
    ids=[case[0] for case in SIGNED_INT_CASES],
)
def test_C_normalize_signed_integer(value, expected):
    result = _normalize_signed_integer(value)

    if expected is None:
        assert result is None
    else:
        assert isinstance(result, Decimal)
        assert result == expected


PLAN_EVIDENCE_CASES = [
    # Adj D: 부호 있는 정수 허용, 소수 차단
    ("core.Adj D", "-3", True),
    ("core.Adj D", -3, True),
    ("core.Adj D", 0, True),
    ("core.Adj D", "+2", True),
    ("core.Adj D", -3.0, True),
    ("core.Adj D", "-3.0", True),
    ("core.Adj D", "-3.5", False),
    ("core.Adj D", -0.5, False),
    ("core.Adj D", True, False),
    ("core.Adj D", None, False),
    ("core.Adj D", "N/A", False),
    # R: 비음수 정수만 허용
    ("core.R", 22, True),
    ("core.R", 0, True),
    ("core.R", 22.0, True),
    ("core.R", "22", True),
    ("core.R", "22.0", True),
    ("core.R", 21.5, False),
    ("core.R", "21.5", False),
    ("core.R", -1, False),
    ("core.R", "-1", False),
    ("core.R", -1.0, False),
    ("core.R", "-0", True),
    ("core.R", True, False),
    ("core.R", False, False),
    ("core.R", None, False),
    ("core.R", float("nan"), False),
    # EA, EB, Lambda: 비음수 실수
    ("core.EA", "3.5", True),
    ("core.EA", 0, True),
    ("core.EA", -0.5, False),
    ("core.EA", "-1", False),
    ("core.EA", "NaN", False),
    ("core.EA", float("inf"), False),
    ("core.EA", True, False),
    ("core.EB.left", "2", True),
    ("core.EB.left", 0, True),
    ("core.EB.left", -2, False),
    ("core.EB.left", False, False),
    ("core.EB.right", "1.5", True),
    ("core.EB.right", "-1.5", False),
    ("core.EB.right", "", False),
    ("core.L", 0.57, True),
    ("core.L", "0.57", True),
    ("core.L", -0.57, False),
    ("core.L", "N/A", False),
    ("core.L", "-", False),
]


@pytest.mark.parametrize(
    ("path", "value", "expected"),
    PLAN_EVIDENCE_CASES,
    ids=[f"{p}={v!r}" for p, v, _ in PLAN_EVIDENCE_CASES],
)
def test_C_is_available_plan_evidence(path, value, expected):
    assert _is_available_plan_evidence(path, value) is expected


@pytest.mark.parametrize("path", ["core.EB", "core.D", "core.es", "", "core.ea"])
def test_C_is_available_plan_evidence_rejects_unknown_path(path):
    with pytest.raises(ValueError, match="지원하지 않는 해석 계획 지표"):
        _is_available_plan_evidence(path, 1)


def test_C_type_validation_is_not_normative_judgement():
    # 자료형 검증은 값의 크기로 임상적 높낮이를 판단하지 않는다.
    for value in (0, 1, 1000, 10 ** 9):
        assert _is_available_plan_evidence("core.R", value) is True
        assert _is_available_plan_evidence("core.L", value) is True
        assert _is_available_plan_evidence("core.EA", value) is True


# ===========================================================================
# D. 개별 비교 조건 및 OR 판단
# ===========================================================================

TRUTH_TABLE = [
    (True, True, True),
    (True, False, True),
    (True, None, True),
    (False, True, True),
    (False, False, False),
    (False, None, None),
    (None, True, True),
    (None, False, None),
    (None, None, None),
]


@pytest.mark.parametrize(("left", "right", "expected"), TRUTH_TABLE)
def test_D_or_truth_table(left, right, expected):
    assert _evaluate_or([left, right]) is expected


@pytest.mark.parametrize(
    "bad",
    [[], None, (True,), [1], [0], ["True"], [True, 1]],
    ids=["empty", "None", "tuple", "int1", "int0", "str", "mixed"],
)
def test_D_or_rejects_invalid_results(bad):
    with pytest.raises(ValueError):
        _evaluate_or(bad)


def test_D_or_single_values():
    assert _evaluate_or([True]) is True
    assert _evaluate_or([False]) is False
    assert _evaluate_or([None]) is None


@pytest.fixture
def eb_condition(raw_policy):
    return _eb_condition(raw_policy)


@pytest.fixture
def eb_item(eb_condition):
    return deepcopy(eb_condition["items"][0])


@pytest.mark.parametrize(
    ("value", "expected"),
    [
        (0, True), (0.0, True), ("0", True), ("-0", True), ("0.00", True),
        (2, False), ("2", False), ("1.5", False), (0.001, False),
        (None, None), ("", None), ("N/A", None), ("-", None),
        (-1, None), (True, None), (False, None), (float("nan"), None),
        ("1e0", None), ([0], None),
    ],
)
def test_D_condition_item_eq_zero(eb_item, value, expected):
    assert _evaluate_condition_item(eb_item, {"core.EB.left": value}) is expected


def test_D_condition_item_missing_path_is_unknown(eb_item):
    assert _evaluate_condition_item(eb_item, {}) is None


def test_D_condition_item_does_not_use_parent_or_sibling_path(eb_item):
    evidence = {"core.EB": 0, "core.EB.right": 0, "core.EB.left ": 0}
    assert _evaluate_condition_item(eb_item, evidence) is None


@pytest.mark.parametrize(
    ("field", "value", "message"),
    [
        ("value_type", "numeric", "값 유형"),
        ("operator", "gt", "비교 연산자"),
        ("value", 0.0, "정수 0"),
        ("value", False, "정수 0"),
        ("value", 1, "정수 0"),
        ("path", "", "비어 있지 않은 문자열"),
        ("path", None, "비어 있지 않은 문자열"),
    ],
)
def test_D_condition_item_invalid_policy_rejected(eb_item, field, value, message):
    eb_item[field] = value

    with pytest.raises(ValueError, match=message):
        _evaluate_condition_item(eb_item, {"core.EB.left": 0})


def test_D_condition_item_extra_field_rejected(eb_item):
    eb_item["extra"] = 1

    with pytest.raises(ValueError, match="지원하지 않는 필드"):
        _evaluate_condition_item(eb_item, {"core.EB.left": 0})


@pytest.mark.parametrize("bad", [None, [], "x"])
def test_D_condition_item_evidence_must_be_object(eb_item, bad):
    with pytest.raises(ValueError, match="객체가 필요"):
        _evaluate_condition_item(eb_item, bad)


def test_D_condition_item_not_object_rejected():
    with pytest.raises(ValueError, match="객체가 필요"):
        _evaluate_condition_item(["core.EB.left"], {})


EB_COMBOS = [
    # (id, evidence, matched, unavailable)
    ("left0_right_missing", {"core.EB.left": 0}, True, ["core.EB.right"]),
    ("right0_left_missing", {"core.EB.right": "0"}, True, ["core.EB.left"]),
    ("leftpos_right_missing", {"core.EB.left": "2"}, None, ["core.EB.right"]),
    ("rightpos_left_missing", {"core.EB.right": 1.5}, None, ["core.EB.left"]),
    ("both_missing", {}, None, ["core.EB.left", "core.EB.right"]),
    ("both_none", {"core.EB.left": None, "core.EB.right": None}, None, ["core.EB.left", "core.EB.right"]),
    ("both_positive", {"core.EB.left": "2", "core.EB.right": "1.5"}, False, []),
    ("both_zero", {"core.EB.left": 0, "core.EB.right": "0.0"}, True, []),
    ("left0_right_pos", {"core.EB.left": 0, "core.EB.right": 3}, True, []),
    ("leftpos_right0", {"core.EB.left": 3, "core.EB.right": 0}, True, []),
    ("left_invalid_right_pos", {"core.EB.left": "abc", "core.EB.right": 3}, None, ["core.EB.left"]),
    ("left_invalid_right0", {"core.EB.left": "abc", "core.EB.right": 0}, True, ["core.EB.left"]),
    ("left_neg_right_pos", {"core.EB.left": -1, "core.EB.right": 2}, None, ["core.EB.left"]),
    ("left_bool_right_pos", {"core.EB.left": True, "core.EB.right": 2}, None, ["core.EB.left"]),
    ("left_bool_false_right_pos", {"core.EB.left": False, "core.EB.right": 2}, None, ["core.EB.left"]),
    ("left_nan_right_pos", {"core.EB.left": float("nan"), "core.EB.right": 2}, None, ["core.EB.left"]),
    ("left_pos_right_inf", {"core.EB.left": 2, "core.EB.right": float("inf")}, None, ["core.EB.right"]),
]


@pytest.mark.parametrize(
    ("evidence", "matched", "unavailable"),
    [case[1:] for case in EB_COMBOS],
    ids=[case[0] for case in EB_COMBOS],
)
def test_D_eb_condition_combinations(eb_condition, evidence, matched, unavailable):
    original = deepcopy(evidence)

    result = _evaluate_condition(eb_condition, evidence)

    assert result["matched"] is matched
    assert result["unavailable_paths"] == unavailable
    assert [r["path"] for r in result["item_results"]] == ["core.EB.left", "core.EB.right"]

    expected_guidance = {
        True: eb_condition["on_matched"],
        False: eb_condition["on_not_matched"],
        None: eb_condition["on_unknown"],
    }[matched]
    assert result["guidance"] == expected_guidance

    # 근거에는 사용 가능한 값만 원본 그대로 포함된다.
    for path, value in result["evidence"].items():
        assert path not in unavailable
        assert value is evidence[path] or (
            type(value) is type(evidence[path]) and value == evidence[path]
        )

    assert set(result["evidence"]) | set(unavailable) == {"core.EB.left", "core.EB.right"}

    # 입력 근거값은 변경되지 않는다.
    assert repr(evidence) == repr(original)


def test_D_result_structure(eb_condition):
    result = _evaluate_condition(eb_condition, {"core.EB.left": "2", "core.EB.right": "1.5"})

    assert set(result) == {
        "condition_id", "matched", "item_results", "evidence", "unavailable_paths", "guidance",
    }
    assert result["condition_id"] == "CONTROL_CONDITION_001"
    assert result["item_results"] == [
        {"path": "core.EB.left", "matched": False},
        {"path": "core.EB.right", "matched": False},
    ]


def test_D_original_value_and_type_preserved(eb_condition):
    evidence = {"core.EB.left": "0.0", "core.EB.right": 1.5}

    result = _evaluate_condition(eb_condition, evidence)

    assert result["evidence"] == {"core.EB.left": "0.0", "core.EB.right": 1.5}
    assert type(result["evidence"]["core.EB.left"]) is str
    assert type(result["evidence"]["core.EB.right"]) is float


def test_D_first_true_does_not_skip_second_item_validation(eb_condition):
    eb_condition["items"][1]["operator"] = "gt"

    with pytest.raises(ValueError, match="비교 연산자"):
        _evaluate_condition(eb_condition, {"core.EB.left": 0, "core.EB.right": 1})


def test_D_first_true_still_evaluates_second_item(eb_condition):
    result = _evaluate_condition(eb_condition, {"core.EB.left": 0, "core.EB.right": "x"})

    assert result["matched"] is True
    assert result["item_results"][1] == {"path": "core.EB.right", "matched": None}
    assert result["unavailable_paths"] == ["core.EB.right"]


def test_D_duplicate_path_rejected(eb_condition):
    eb_condition["items"][1]["path"] = "core.EB.left"

    with pytest.raises(ValueError, match="중복 조건 경로"):
        _evaluate_condition(eb_condition, {"core.EB.left": 1})


def test_D_left_right_not_substituted(eb_condition):
    # 왼쪽 값만 있을 때 오른쪽을 왼쪽 값으로 대체하지 않는다.
    result = _evaluate_condition(eb_condition, {"core.EB.left": 2})

    assert "core.EB.right" not in result["evidence"]
    assert result["item_results"][1]["matched"] is None


@pytest.mark.parametrize(
    ("mutate", "message"),
    [
        (lambda c: c.__setitem__("operator", "and"), "조건 연산자"),
        (lambda c: c.__setitem__("items", []), "조건 항목"),
        (lambda c: c.__setitem__("items", {}), "조건 항목"),
        (lambda c: c.__setitem__("on_unknown", ""), "비어 있지 않은 문자열"),
        (lambda c: c.__setitem__("condition_id", " "), "비어 있지 않은 문자열"),
        (lambda c: c.__setitem__("extra", 1), "지원하지 않는 필드"),
        (lambda c: c.pop("on_matched"), "필수 필드 누락"),
        (lambda c: c["items"][0].__setitem__("value", 0.0), "정수 0"),
    ],
    ids=["op", "items_empty", "items_dict", "guidance", "id", "extra", "missing", "value"],
)
def test_D_invalid_condition_rejected(eb_condition, mutate, message):
    mutate(eb_condition)

    with pytest.raises(ValueError, match=message):
        _evaluate_condition(eb_condition, {"core.EB.left": 0, "core.EB.right": 0})


@pytest.mark.parametrize("bad", [None, [], "x"])
def test_D_condition_evidence_must_be_object(eb_condition, bad):
    with pytest.raises(ValueError, match="객체가 필요"):
        _evaluate_condition(eb_condition, bad)


def test_D_condition_not_object_rejected():
    with pytest.raises(ValueError, match="객체가 필요"):
        _evaluate_condition([], {})


def test_D_condition_does_not_mutate_policy(eb_condition):
    snapshot = deepcopy(eb_condition)

    result = _evaluate_condition(eb_condition, {"core.EB.left": 0})
    result["item_results"].append({"x": 1})

    assert eb_condition == snapshot


# ===========================================================================
# E. 지표별 해석 계획 생성
# ===========================================================================

@pytest.fixture
def plan(policy, context):
    return build_control_interpretation_plan(policy, context, dict(VALID_EVIDENCE))


def test_E_plan_top_level(plan, raw_policy):
    assert plan["schema_version"] == "1.0"
    assert plan["plan_type"] == "interpretation_plan"
    assert plan["policy_version"] == "v1"
    assert plan["cluster"] == "control"
    assert plan["cluster_name"] == raw_policy["cluster_name"]
    assert plan["clinical_review_status"] == "pending"
    assert [e["indicator"] for e in plan["entries"]] == ["EA", "EB", "Lambda"]


@pytest.mark.parametrize("index", [0, 1, 2])
def test_E_entry_matches_policy_and_context(plan, raw_policy, raw_context, index):
    entry = plan["entries"][index]
    policy_entry = raw_policy["entries"][index]
    source = _entry(raw_context, policy_entry["knowledge_id"])

    assert entry["policy_id"] == policy_entry["policy_id"]
    assert entry["knowledge_id"] == policy_entry["knowledge_id"]
    assert entry["indicator"] == source["indicator"]
    assert entry["definition"] == source["description"]
    assert entry["required_paths"] == policy_entry["required_paths"]
    assert entry["review_requirements"] == policy_entry["review_requirements"]
    assert entry["interpretation_limits"] == policy_entry["interpretation_limits"]
    assert entry["normative_policy"] == policy_entry["normative_policy"]
    assert entry["unavailable_policy"] == policy_entry["unavailable_policy"]
    assert entry["clinical_review_status"] == "pending"
    assert set(entry) == {
        "policy_id", "knowledge_id", "indicator", "definition", "required_paths",
        "evidence", "unavailable_paths", "condition_results", "review_requirements",
        "interpretation_limits", "normative_policy", "unavailable_policy",
        "clinical_review_status",
    }


@pytest.mark.parametrize(
    ("indicator", "paths"),
    [
        ("EA", ["core.EA", "core.Adj D"]),
        ("EB", ["core.EB.left", "core.EB.right", "core.EA", "core.Adj D"]),
        ("Lambda", ["core.L", "core.R", "core.EA", "core.Adj D"]),
    ],
)
def test_E_required_paths_exact(plan, indicator, paths):
    entry = _plan_entry(plan, indicator)

    assert entry["required_paths"] == paths
    assert list(entry["evidence"]) == paths
    assert entry["unavailable_paths"] == []


def test_E_evidence_value_and_type_preserved(plan):
    for entry in plan["entries"]:
        for path, value in entry["evidence"].items():
            assert type(value) is type(VALID_EVIDENCE[path])
            assert value == VALID_EVIDENCE[path]


def test_E_condition_results_only_on_eb(plan):
    assert _plan_entry(plan, "EA")["condition_results"] == []
    assert _plan_entry(plan, "Lambda")["condition_results"] == []

    results = _plan_entry(plan, "EB")["condition_results"]
    assert len(results) == 1
    assert results[0]["condition_id"] == "CONTROL_CONDITION_001"
    assert results[0]["matched"] is False


def test_E_normative_policy_preserved(plan):
    for entry in plan["entries"]:
        assert entry["normative_policy"]["automatic_normative_interpretation"] is False
        assert entry["normative_policy"]["thresholds_available"] is False

    assert _plan_entry(plan, "Lambda")["normative_policy"]["response_count_thresholds_available"] is False
    assert _plan_entry(plan, "EA")["normative_policy"]["requires_age"] is True
    assert _plan_entry(plan, "EB")["normative_policy"]["requires_age"] is False


def test_E_all_missing(policy, context):
    plan = build_control_interpretation_plan(policy, context, {})

    for entry in plan["entries"]:
        assert entry["evidence"] == {}
        assert entry["unavailable_paths"] == entry["required_paths"]
        assert entry["review_requirements"]
        assert entry["interpretation_limits"]
        assert entry["unavailable_policy"]

    eb = _plan_entry(plan, "EB")["condition_results"][0]
    assert eb["matched"] is None
    assert eb["unavailable_paths"] == ["core.EB.left", "core.EB.right"]


def test_E_partial_missing(policy, context):
    evidence = dict(VALID_EVIDENCE)
    del evidence["core.Adj D"]
    del evidence["core.EB.right"]

    plan = build_control_interpretation_plan(policy, context, evidence)

    assert _plan_entry(plan, "EA")["unavailable_paths"] == ["core.Adj D"]
    assert _plan_entry(plan, "EB")["unavailable_paths"] == ["core.EB.right", "core.Adj D"]
    assert _plan_entry(plan, "Lambda")["unavailable_paths"] == ["core.Adj D"]
    assert _plan_entry(plan, "EB")["condition_results"][0]["matched"] is None


@pytest.mark.parametrize(
    ("path", "bad"),
    [
        ("core.EA", "NaN"), ("core.EA", -1), ("core.EA", True),
        ("core.Adj D", "-3.5"), ("core.Adj D", None),
        ("core.EB.left", "abc"), ("core.EB.right", [1]),
        ("core.L", float("inf")), ("core.L", "-0.1"),
        ("core.R", 21.5), ("core.R", -1), ("core.R", True),
    ],
)
def test_E_invalid_evidence_excluded(policy, context, path, bad):
    evidence = dict(VALID_EVIDENCE)
    evidence[path] = bad

    plan = build_control_interpretation_plan(policy, context, evidence)

    for entry in plan["entries"]:
        if path in entry["required_paths"]:
            assert path not in entry["evidence"]
            assert path in entry["unavailable_paths"]


def test_E_extra_evidence_not_added(policy, context):
    evidence = dict(VALID_EVIDENCE)
    evidence.update({"core.es": 16, "core.D": "-4", "core.EB": "2:1.5", "specialIndices.CDI.score": 5})

    plan = build_control_interpretation_plan(policy, context, evidence)

    for entry in plan["entries"]:
        assert set(entry["evidence"]) <= set(entry["required_paths"])
        assert set(entry["evidence"]) | set(entry["unavailable_paths"]) == set(entry["required_paths"])


def test_E_inputs_not_mutated(policy, context):
    evidence = dict(VALID_EVIDENCE)
    snapshots = deepcopy((policy, context, evidence))

    build_control_interpretation_plan(policy, context, evidence)

    assert (policy, context, evidence) == snapshots


def test_E_mutating_plan_does_not_affect_sources(policy, context):
    evidence = dict(VALID_EVIDENCE)
    snapshots = deepcopy((policy, context, evidence))

    plan = build_control_interpretation_plan(policy, context, evidence)

    for entry in plan["entries"]:
        entry["required_paths"].append("x")
        entry["review_requirements"].append("x")
        entry["interpretation_limits"].clear()
        entry["normative_policy"]["thresholds_available"] = True
        entry["evidence"]["core.EA"] = "999"
        entry["unavailable_paths"].append("y")
        for result in entry["condition_results"]:
            result["item_results"].append({})
            result["evidence"]["core.EB.left"] = "x"

    assert (policy, context, evidence) == snapshots

    # 원본은 여전히 유효하고, 재생성 결과는 변경 전과 같다.
    again = build_control_interpretation_plan(policy, context, evidence)
    assert again == build_control_interpretation_plan(*deepcopy(snapshots))


def test_E_json_round_trip(plan):
    text = json.dumps(plan, ensure_ascii=False, allow_nan=False)

    assert json.loads(text) == plan


def test_E_deterministic(policy, context):
    outputs = {
        json.dumps(
            build_control_interpretation_plan(deepcopy(policy), deepcopy(context), dict(VALID_EVIDENCE)),
            ensure_ascii=False,
        )
        for _ in range(5)
    }

    assert len(outputs) == 1


@pytest.mark.parametrize("bad", [None, [], "x", 1])
def test_E_evidence_must_be_object(policy, context, bad):
    with pytest.raises(ValueError, match="객체가 필요"):
        build_control_interpretation_plan(policy, context, bad)


def test_E_invalid_policy_rejected(policy, context):
    policy["clinical_review_status"] = "approved"

    with pytest.raises(ValueError):
        build_control_interpretation_plan(policy, context, dict(VALID_EVIDENCE))


def test_E_condition_uses_only_validated_evidence(policy, context):
    # EB.left가 bool이면 계획 근거에서 제외되고 조건은 판단 불가가 된다.
    evidence = dict(VALID_EVIDENCE)
    evidence["core.EB.left"] = False
    evidence["core.EB.right"] = "2"

    result = _plan_entry(
        build_control_interpretation_plan(policy, context, evidence), "EB"
    )["condition_results"][0]

    assert result["matched"] is None
    assert result["unavailable_paths"] == ["core.EB.left"]


# ===========================================================================
# F. 실제 합성 구조적 요약표 통합 테스트
# ===========================================================================

def _normalized_sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes().replace(b"\r\n", b"\n")).hexdigest()


def test_F_synthetic_summary_fixture_is_bundled_and_unchanged():
    # 파일이 없으면 건너뛰지 않고 실패한다. 내용도 원본 합성 요약표와 같아야 한다.
    assert SYNTHETIC_SUMMARY.is_file(), f"합성 요약표 fixture 없음: {SYNTHETIC_SUMMARY}"
    assert _normalized_sha256(SYNTHETIC_SUMMARY) == SYNTHETIC_SUMMARY_SHA256


@pytest.fixture(scope="module")
def synthetic_summary_sha():
    assert SYNTHETIC_SUMMARY.is_file(), f"합성 요약표 fixture 없음: {SYNTHETIC_SUMMARY}"
    assert _normalized_sha256(SYNTHETIC_SUMMARY) == SYNTHETIC_SUMMARY_SHA256
    return _file_sha256(SYNTHETIC_SUMMARY)


@pytest.fixture
def synthetic_summary(synthetic_summary_sha):
    return json.loads(SYNTHETIC_SUMMARY.read_text(encoding="utf-8"))


def _pipeline(summary):
    """report.py v10 경로와 같은 순서로 근거를 준비한다(LLM 호출 없음)."""

    from app.interpretation_rules import evaluate_control
    from app.report import flatten_summary, prepare_context_results, prepare_rule_results
    from app.report_evidence import collect_required_evidence, load_control_evidence_policy
    from app.report_retriever import retrieve_control_context

    available = flatten_summary(summary, include_null=False)
    rules = prepare_rule_results(evaluate_control(summary), available)
    contexts = prepare_context_results(retrieve_control_context(summary), available)
    required = collect_required_evidence(
        policy=load_control_evidence_policy(),
        rule_results=rules,
        context_ids=[c["knowledge_id"] for c in contexts],
        allowed_evidence=available,
    )
    plan = build_control_interpretation_plan(
        load_control_interpretation_policy(),
        ri._read_json(CONTEXT_FILE),
        available,
    )
    return available, contexts, required, plan


@pytest.mark.parametrize(
    ("path", "value", "value_type"),
    [
        ("core.EA", "3.5", str),
        ("core.Adj D", "-3", str),
        ("core.EB.left", "2", str),
        ("core.EB.right", "1.5", str),
        ("core.L", 0.57, float),
        ("core.R", 22, int),
    ],
)
def test_F_flatten_values_and_types(synthetic_summary, path, value, value_type):
    from app.report import flatten_summary

    available = flatten_summary(synthetic_summary, include_null=False)

    assert type(available[path]) is value_type
    assert available[path] == value


def test_F_plan_generated_for_three_indicators(synthetic_summary):
    _, contexts, required, plan = _pipeline(synthetic_summary)

    assert [c["knowledge_id"] for c in contexts] == [
        "CONTROL_CONTEXT_001", "CONTROL_CONTEXT_002", "CONTROL_CONTEXT_003",
    ]
    assert [e["indicator"] for e in plan["entries"]] == ["EA", "EB", "Lambda"]

    plan_paths = set()
    for entry in plan["entries"]:
        assert entry["unavailable_paths"] == []
        plan_paths |= set(entry["evidence"])

    assert plan_paths == set(ALL_PLAN_PATHS)
    assert required["unavailable_paths"] == []


def test_F_eb_condition_not_matched_with_caution(synthetic_summary, raw_policy):
    _, _, _, plan = _pipeline(synthetic_summary)

    eb = _plan_entry(plan, "EB")
    result = eb["condition_results"][0]

    assert result["matched"] is False
    assert result["item_results"] == [
        {"path": "core.EB.left", "matched": False},
        {"path": "core.EB.right", "matched": False},
    ]
    assert result["guidance"] == _eb_condition(raw_policy)["on_not_matched"]
    assert "해석 제한이 없다고 판단하지 않는다" in result["guidance"]
    assert "조건 미충족을 해석의 타당성 확보로 간주하지 않는다." in eb["interpretation_limits"]


def test_F_lambda_response_count_criteria_unavailable(synthetic_summary):
    _, _, _, plan = _pipeline(synthetic_summary)

    lam = _plan_entry(plan, "Lambda")

    assert lam["normative_policy"]["response_count_thresholds_available"] is False
    assert "판단 기준 없이 반응 수가 충분하거나 부족하다고 판단하지 않는다." in lam["interpretation_limits"]
    assert lam["evidence"]["core.R"] == 22


def test_F_no_automatic_normative_judgement(synthetic_summary):
    _, _, _, plan = _pipeline(synthetic_summary)

    for entry in plan["entries"]:
        assert entry["normative_policy"]["automatic_normative_interpretation"] is False
        assert entry["normative_policy"]["thresholds_available"] is False
        assert entry["clinical_review_status"] == "pending"


def test_F_plan_consistent_with_required_evidence(synthetic_summary):
    available, _, required, plan = _pipeline(synthetic_summary)

    for entry in plan["entries"]:
        for path, value in entry["evidence"].items():
            assert path in required["required_evidence"]
            assert required["required_evidence"][path] == value
            assert type(required["required_evidence"][path]) is type(value)
            assert available[path] is value or available[path] == value

    assert set(required["required_evidence"]) == set(ALL_PLAN_PATHS)


def test_F_plan_json_serializable(synthetic_summary):
    _, _, _, plan = _pipeline(synthetic_summary)

    assert json.loads(json.dumps(plan, ensure_ascii=False, allow_nan=False)) == plan


def test_F_source_summary_sha_preserved(synthetic_summary, synthetic_summary_sha):
    snapshot = deepcopy(synthetic_summary)
    _pipeline(synthetic_summary)

    assert synthetic_summary == snapshot
    assert _file_sha256(SYNTHETIC_SUMMARY) == synthetic_summary_sha


# ===========================================================================
# G. 추가 통합 경계값 검증 (합성 요약표 복제본)
# ===========================================================================

def _set(path, value):
    def mutate(summary):
        target = summary
        keys = path.split("/")
        for key in keys[:-1]:
            target = target[key]
        target[keys[-1]] = value
    return mutate


def _delete(*paths):
    def mutate(summary):
        for path in paths:
            target = summary
            keys = path.split("/")
            for key in keys[:-1]:
                target = target[key]
            target.pop(keys[-1])
    return mutate


def _chain(*mutations):
    def mutate(summary):
        for m in mutations:
            m(summary)
    return mutate


# (id, 변형, 해석 계획에서 사용할 수 없는 경로, 기존 필수 근거 추출에서 사용할 수 없는 경로, EB 조건 결과)
BOUNDARY_CASES = [
    ("eb_left0_right_missing",
     _chain(_set("core/EB/left", 0), _delete("core/EB/right")),
     {"core.EB.right"}, {"core.EB.right"}, True),
    ("eb_leftpos_right_missing",
     _delete("core/EB/right"),
     {"core.EB.right"}, {"core.EB.right"}, None),
    ("eb_right0_left_missing",
     _chain(_set("core/EB/right", "0"), _delete("core/EB/left")),
     {"core.EB.left"}, {"core.EB.left"}, True),
    ("ea_missing", _delete("core/EA"), {"core.EA"}, {"core.EA"}, False),
    ("adjd_missing", _delete("core/Adj D"), {"core.Adj D"}, {"core.Adj D"}, False),
    ("lambda_missing", _delete("core/L"), {"core.L"}, {"core.L"}, False),
    ("r_missing", _delete("core/R"), {"core.R"}, {"core.R"}, False),
    # 정책 차이: 기존 필수 근거 추출은 아래 값을 사용 가능으로 본다.
    ("r_fraction", _set("core/R", 21.5), {"core.R"}, set(), False),
    ("r_negative", _set("core/R", -1), {"core.R"}, set(), False),
    ("eb_bool", _set("core/EB/left", True), {"core.EB.left"}, set(), None),
    ("ea_nan_string", _set("core/EA", "NaN"), {"core.EA"}, {"core.EA"}, False),
    ("ea_nan_float", _set("core/EA", float("nan")), {"core.EA"}, {"core.EA"}, False),
    ("ea_text", _set("core/EA", "abc"), {"core.EA"}, set(), False),
    ("ea_negative", _set("core/EA", "-1"), {"core.EA"}, set(), False),
    ("all_missing",
     _delete("core/EA", "core/Adj D", "core/L", "core/R", "core/EB"),
     set(ALL_PLAN_PATHS), set(ALL_PLAN_PATHS), None),
]


@pytest.mark.parametrize(
    ("mutate", "plan_unavailable", "required_unavailable", "eb_matched"),
    [case[1:] for case in BOUNDARY_CASES],
    ids=[case[0] for case in BOUNDARY_CASES],
)
def test_G_boundary(
    synthetic_summary,
    synthetic_summary_sha,
    mutate,
    plan_unavailable,
    required_unavailable,
    eb_matched,
):
    summary = deepcopy(synthetic_summary)
    mutate(summary)

    available, _, required, plan = _pipeline(summary)

    actual_plan_unavailable = set()
    for entry in plan["entries"]:
        actual_plan_unavailable |= set(entry["unavailable_paths"])
        # 사용 불가 경로는 근거에 포함되지 않으며 원본값은 그대로 유지된다.
        for path, value in entry["evidence"].items():
            assert path not in entry["unavailable_paths"]
            assert available[path] is value or available[path] == value
        assert entry["normative_policy"]["automatic_normative_interpretation"] is False

    assert actual_plan_unavailable == plan_unavailable
    assert set(required["unavailable_paths"]) == required_unavailable

    eb_result = _plan_entry(plan, "EB")["condition_results"][0]
    assert eb_result["matched"] is eb_matched

    # 원본 합성 요약표 파일은 변경되지 않는다.
    assert _file_sha256(SYNTHETIC_SUMMARY) == synthetic_summary_sha


def test_G_eb_zero_with_missing_other_keeps_missing_path(synthetic_summary):
    summary = deepcopy(synthetic_summary)
    _chain(_set("core/EB/left", 0), _delete("core/EB/right"))(summary)

    _, _, _, plan = _pipeline(summary)
    eb = _plan_entry(plan, "EB")
    result = eb["condition_results"][0]

    # 조건 충족(True)과 별도로 결측 경로가 유지된다.
    assert result["matched"] is True
    assert result["unavailable_paths"] == ["core.EB.right"]
    assert eb["unavailable_paths"] == ["core.EB.right"]
    assert "core.EB.right" not in eb["evidence"]


# ===========================================================================
# H. 기존 운영 기능 회귀 확인 (전체 회귀는 ai-server 전체 pytest로 수행)
# ===========================================================================

def test_H_default_report_prompt_version_is_v12():
    from app import report_prompts

    assert report_prompts.REPORT_PROMPT_VERSION == 12
    assert report_prompts.PROMPT_VERSION == "v12"


@pytest.mark.parametrize("version", range(1, 11))
def test_H_report_prompt_versions_load(version):
    from app.report_prompts import load_report_prompt

    prompts_dir = Path(__file__).resolve().parents[1] / "prompts"
    prompt = load_report_prompt(prompts_dir, version)

    assert prompt.version == version
    assert prompt.text


def test_H_rule_engine_still_runs_on_synthetic_summary(synthetic_summary):
    from app.interpretation_rules import evaluate_control

    results = evaluate_control(synthetic_summary)

    assert [r.rule_id for r in results] == [
        "CONTROL_001", "CONTROL_002", "CONTROL_003", "CONTROL_004", "CONTROL_005",
    ]


def test_H_evidence_policy_still_loads():
    from app.report_evidence import load_control_evidence_policy

    policy = load_control_evidence_policy()

    assert [e["knowledge_id"] for e in policy["entries"]] == [
        "CONTROL_CONTEXT_001", "CONTROL_CONTEXT_002", "CONTROL_CONTEXT_003",
    ]


def test_H_knowledge_files_not_modified_by_module(raw_policy, raw_context):
    before = {p: _file_sha256(p) for p in sorted(KNOWLEDGE_DIR.glob("*.json"))}

    load_control_interpretation_policy()
    build_control_interpretation_plan(
        load_control_interpretation_policy(),
        ri._read_json(CONTEXT_FILE),
        dict(VALID_EVIDENCE),
    )

    after = {p: _file_sha256(p) for p in sorted(KNOWLEDGE_DIR.glob("*.json"))}
    assert before == after
