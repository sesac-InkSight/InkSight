"""Judge 추가 검토 정책(build_review_status) 독립 시험.

검증 대상: app/report_judge.py
- 기존 조건: REQUIRED_EVIDENCE_CHECK_FAILED, CRITICAL_ISSUES_DETECTED, NO_APPLICABLE_CRITERIA
- 신규 조건: LOW_NORMALIZED_SCORE(종합 75점 미만), LOW_CRITERION_SCORE(적용 항목 중 2점 미만)

이 기준은 임상적으로 검증된 기준이 아니라 잠정적 품질 관리 기준이다.

입력 구분
- 정상 입력: LLMJudgeOutput.model_validate()를 통과하는(스키마가 허용하는) 입력
- 비정상 입력: model_construct()로 스키마 검증을 우회해 만든 입력(방어 로직 확인용)

실제 평가 파일, 사용자 Desktop 경로, 외부 API에 의존하지 않는다.
이 모듈의 시험 동안 외부 소켓 연결은 차단된다.
"""

import copy
import itertools
import socket
from fractions import Fraction

import pytest
from pydantic import ValidationError

from app import report_judge
from app.report_judge import (
    ALWAYS_APPLICABLE_CRITERIA,
    CRITICAL_ISSUE_CRITERIA,
    MIN_JUDGE_CRITERION_SCORE,
    MIN_JUDGE_NORMALIZED_SCORE,
    build_review_status,
    calculate_judge_score,
    validate_judge_output,
)
from app.report_judge_schemas import (
    CRITERION_IDS,
    JudgeCriterionResult,
    JudgeFinding,
    LLMJudgeOutput,
)


REPORT_TEXT = "시험용 합성 보고서 본문입니다. 실제 내담자 자료가 아닙니다."
EXCERPT = "시험용 합성 보고서 본문입니다."

PASSED = {"passed": True}
FAILED = {"passed": False}

EXPECTED_KEYS = [
    "additional_review_required",
    "review_reasons",
    "critical_issue_count",
    "clinical_review_required",
]

# 기존 조건 → 신규 조건 순서(운영 코드의 판단 순서)
REASON_ORDER = [
    "REQUIRED_EVIDENCE_CHECK_FAILED",
    "CRITICAL_ISSUES_DETECTED",
    "NO_APPLICABLE_CRITERIA",
    "LOW_NORMALIZED_SCORE",
    "LOW_CRITERION_SCORE",
]

# 정상 파이프라인(validate_judge_output)에서 N/A가 될 수 있는 항목
OPTIONAL_CRITERIA = tuple(
    c for c in CRITERION_IDS if c not in ALWAYS_APPLICABLE_CRITERIA
)


# ---------------------------------------------------------------------------
# 외부 네트워크 차단
# ---------------------------------------------------------------------------

@pytest.fixture(autouse=True)
def _block_network(monkeypatch):
    def refuse(*args, **kwargs):
        raise RuntimeError("이 시험에서는 외부 네트워크 연결을 허용하지 않습니다.")

    monkeypatch.setattr(socket.socket, "connect", refuse)
    monkeypatch.setattr(socket.socket, "connect_ex", refuse)
    monkeypatch.setattr(socket, "create_connection", refuse)


# ---------------------------------------------------------------------------
# 입력 생성 도구
# ---------------------------------------------------------------------------

def _finding() -> dict:
    return {
        "finding_type": "strength",
        "report_excerpt": EXCERPT,
        "knowledge_ids": [],
        "rule_ids": [],
        "indicator_paths": [],
        "description": "합성 판단 근거",
    }


def _criterion(criterion_id: str, score: int | None) -> dict:
    """score가 None이면 N/A 항목."""
    applicable = score is not None
    return {
        "criterion_id": criterion_id,
        "applicable": applicable,
        "score": score,
        "reason": "합성 판단 사유",
        "findings": [_finding()] if applicable else [],
    }


def _issue(code: str) -> dict:
    return {
        "code": code,
        "criterion_id": CRITICAL_ISSUE_CRITERIA[code],
        "report_excerpt": EXCERPT,
        "knowledge_ids": [],
        "rule_ids": [],
        "indicator_paths": [],
        "description": "합성 중대 오류",
    }


def make_output(scores: dict[str, int | None] | None = None,
                default: int | None = 4,
                issues: list[str] = ()) -> LLMJudgeOutput:
    """정상 입력: 스키마 검증을 통과한 LLMJudgeOutput."""
    scores = dict(scores or {})
    unknown = set(scores) - set(CRITERION_IDS)
    assert not unknown, unknown
    data = {
        "criteria": [
            _criterion(cid, scores.get(cid, default)) for cid in CRITERION_IDS
        ],
        "critical_issues": [_issue(code) for code in issues],
        "strengths": [],
        "improvements": [],
    }
    return LLMJudgeOutput.model_validate(data)


def make_unvalidated_output(criteria: list[dict], issues: list[dict] = ()) -> LLMJudgeOutput:
    """비정상 입력: 스키마 검증을 우회해 만든 객체(방어 로직 확인용)."""
    built = [
        JudgeCriterionResult.model_construct(
            criterion_id=c["criterion_id"],
            applicable=c["applicable"],
            score=c["score"],
            reason="합성 판단 사유",
            findings=[JudgeFinding.model_construct(**_finding())],
        )
        for c in criteria
    ]
    return LLMJudgeOutput.model_construct(
        criteria=built,
        critical_issues=list(issues),
        strengths=[],
        improvements=[],
    )


def scores_with_total(n_applicable: int, total: int, floor: int = 0) -> list[int]:
    """합계가 total이고 각 점수가 floor~4인 n개 점수(앞에서부터 채움)."""
    assert floor * n_applicable <= total <= 4 * n_applicable
    scores = [floor] * n_applicable
    remain = total - floor * n_applicable
    for i in range(n_applicable):
        add = min(4 - floor, remain)
        scores[i] += add
        remain -= add
    assert sum(scores) == total
    return scores


def output_from_list(applicable_ids: tuple[str, ...], values: list[int]) -> LLMJudgeOutput:
    scores = {cid: None for cid in CRITERION_IDS}
    scores.update(dict(zip(applicable_ids, values)))
    return make_output(scores)


def reasons(output, check=PASSED) -> list[str]:
    return build_review_status(output, check)["review_reasons"]


# ---------------------------------------------------------------------------
# 1. 정책 상수
# ---------------------------------------------------------------------------

def test_policy_constants():
    assert MIN_JUDGE_NORMALIZED_SCORE == 75.0
    assert isinstance(MIN_JUDGE_NORMALIZED_SCORE, float)
    assert MIN_JUDGE_CRITERION_SCORE == 2
    assert isinstance(MIN_JUDGE_CRITERION_SCORE, int)


def test_policy_marked_as_provisional_not_clinical():
    source = open(report_judge.__file__, encoding="utf-8").read()
    assert "잠정적 품질 관리 기준" in source
    assert "임상적 타당성이 검증된 진단 기준이 아니다" in source


# ---------------------------------------------------------------------------
# 2. 종합 점수 경계(75 미만 / 정확히 75 / 75 초과)
# ---------------------------------------------------------------------------

@pytest.mark.parametrize(
    "total, expected_score, low",
    [
        (23, 71.88, True),    # 75 미만
        (24, 75.0, False),    # 정확히 75
        (25, 78.12, False),   # 75 초과
    ],
)
def test_normalized_score_boundary_8_criteria(total, expected_score, low):
    # 모든 항목 2점 이상 → 개별 항목 조건과 분리
    output = output_from_list(CRITERION_IDS, scores_with_total(8, total, floor=2))
    assert calculate_judge_score(output)["normalized_score"] == expected_score
    assert ("LOW_NORMALIZED_SCORE" in reasons(output)) is low
    assert "LOW_CRITERION_SCORE" not in reasons(output)


def test_exactly_75_with_all_threes_requires_no_review():
    output = make_output(default=3)
    status = build_review_status(output, PASSED)
    assert calculate_judge_score(output)["normalized_score"] == 75.0
    assert status["review_reasons"] == []
    assert status["additional_review_required"] is False
    assert status["clinical_review_required"] is True


def test_perfect_score_requires_no_review():
    status = build_review_status(make_output(default=4), PASSED)
    assert status["review_reasons"] == []
    assert status["additional_review_required"] is False


@pytest.mark.parametrize("n_applicable", range(1, 9))
def test_normalized_threshold_exhaustive_over_applicable_counts(n_applicable):
    """적용 항목 1~8개, 가능한 모든 합계에 대해 정확한 분수 비교와 일치해야 한다."""
    applicable_ids = CRITERION_IDS[:n_applicable]
    for total in range(0, 4 * n_applicable + 1):
        output = output_from_list(applicable_ids, scores_with_total(n_applicable, total))
        expected_low = Fraction(total, 4 * n_applicable) < Fraction(3, 4)
        assert ("LOW_NORMALIZED_SCORE" in reasons(output)) is expected_low, (n_applicable, total)


def test_rounding_cannot_lift_score_to_threshold():
    """가능한 모든 (합계, 만점) 조합에서 75 미만이면서 반올림 후 75 이상인 경우가 없다."""
    for n in range(1, 9):
        for total in range(0, 4 * n + 1):
            exact = Fraction(total * 100, 4 * n)
            rounded = round(total / (4 * n) * 100, 2)
            if exact < 75:
                assert rounded < 75, (n, total)


# ---------------------------------------------------------------------------
# 3. 개별 항목 점수 0~4
# ---------------------------------------------------------------------------

@pytest.mark.parametrize("criterion_id", CRITERION_IDS)
@pytest.mark.parametrize(
    "score, low", [(0, True), (1, True), (2, False), (3, False), (4, False)]
)
def test_single_criterion_score_levels(criterion_id, score, low):
    output = make_output({criterion_id: score}, default=4)
    got = reasons(output)
    assert ("LOW_CRITERION_SCORE" in got) is low
    # 나머지 7개가 4점이라 최소 28/32=87.5 → 종합 점수 조건은 발생하지 않는다.
    assert "LOW_NORMALIZED_SCORE" not in got


def test_high_total_but_one_low_criterion():
    output = make_output({"clinical_safety": 0}, default=4)
    summary = calculate_judge_score(output)
    assert summary["normalized_score"] == 87.5
    status = build_review_status(output, PASSED)
    assert status["review_reasons"] == ["LOW_CRITERION_SCORE"]
    assert status["additional_review_required"] is True


def test_low_total_with_all_criteria_at_two():
    output = make_output(default=2)
    assert calculate_judge_score(output)["normalized_score"] == 50.0
    assert reasons(output) == ["LOW_NORMALIZED_SCORE"]


# ---------------------------------------------------------------------------
# 4. N/A 항목
# ---------------------------------------------------------------------------

def test_na_criteria_excluded_from_score_calculation():
    output = make_output(
        {"knowledge_fidelity": None, "rule_compliance": None}, default=3
    )
    summary = calculate_judge_score(output)
    assert summary["applicable_count"] == 6
    assert summary["max_score"] == 24
    assert summary["total_score"] == 18
    assert summary["normalized_score"] == 75.0
    assert summary["not_applicable_ids"] == ["knowledge_fidelity", "rule_compliance"]
    assert reasons(output) == []


def test_na_criteria_change_normalized_result():
    """같은 점수 구성이라도 N/A 처리 여부에 따라 종합 점수 판단이 달라진다."""
    # 8개 적용: 4,4,4,4,4,1,1,1 = 23/32 = 71.88 → 미달
    base = dict(zip(CRITERION_IDS, [4, 4, 4, 4, 4, 1, 1, 1]))
    output_all = make_output(base)
    assert "LOW_NORMALIZED_SCORE" in reasons(output_all)

    # 앞의 3개(선택 항목, 4점)를 N/A로 → 남은 5개: 4,4,1,1,1 = 11/20 = 55
    with_na = dict(base, **{cid: None for cid in OPTIONAL_CRITERIA})
    output_na = make_output(with_na)
    summary = calculate_judge_score(output_na)
    assert summary["applicable_count"] == 5
    assert summary["normalized_score"] == 55.0
    assert "LOW_NORMALIZED_SCORE" in reasons(output_na)


@pytest.mark.parametrize("na_ids", [
    ("knowledge_fidelity",),
    ("rule_compliance",),
    ("joint_indicator_review",),
    ("knowledge_fidelity", "rule_compliance"),
    OPTIONAL_CRITERIA,
])
def test_na_criteria_never_trigger_low_criterion(na_ids):
    """정상 입력에서 N/A 항목(score=None)은 개별 항목 조건 대상이 아니다."""
    output = make_output({cid: None for cid in na_ids}, default=4)
    assert reasons(output) == []


def test_na_with_score_bypassing_schema_is_still_excluded():
    """비정상 입력: applicable=False인데 score=0인 객체도 개별 항목 조건에서 제외된다."""
    criteria = [{"criterion_id": c, "applicable": True, "score": 4} for c in CRITERION_IDS]
    criteria[0] = {"criterion_id": CRITERION_IDS[0], "applicable": False, "score": 0}
    output = make_unvalidated_output(criteria)
    summary = calculate_judge_score(output)
    assert summary["applicable_count"] == 7
    assert summary["normalized_score"] == 100.0
    assert reasons(output) == []


@pytest.mark.parametrize("n_applicable", [5, 6, 7, 8])
def test_threshold_across_pipeline_valid_applicable_counts(n_applicable):
    """정상 파이프라인에서 가능한 적용 항목 수(5~8)별 정확히 75점 / 바로 아래."""
    na_count = 8 - n_applicable
    na_ids = OPTIONAL_CRITERIA[:na_count]
    applicable_ids = tuple(c for c in CRITERION_IDS if c not in na_ids)
    exact = 3 * n_applicable                 # 정확히 75
    below = exact - 1                        # 75 미만

    out_exact = output_from_list(applicable_ids, scores_with_total(n_applicable, exact, floor=2))
    out_below = output_from_list(applicable_ids, scores_with_total(n_applicable, below, floor=2))

    assert calculate_judge_score(out_exact)["normalized_score"] == 75.0
    assert reasons(out_exact) == []
    assert calculate_judge_score(out_below)["normalized_score"] < 75.0
    assert reasons(out_below) == ["LOW_NORMALIZED_SCORE"]


# ---------------------------------------------------------------------------
# 5. 적용 가능한 항목이 없는 경우
# ---------------------------------------------------------------------------

def test_all_na_is_schema_valid_and_handled():
    """정상(스키마 허용) 입력: 8개 모두 N/A."""
    output = make_output(default=None)
    summary = calculate_judge_score(output)
    assert summary["normalized_score"] is None
    assert summary["max_score"] == 0
    status = build_review_status(output, PASSED)
    assert status["review_reasons"] == ["NO_APPLICABLE_CRITERIA"]
    assert "LOW_NORMALIZED_SCORE" not in status["review_reasons"]
    assert "LOW_CRITERION_SCORE" not in status["review_reasons"]
    assert status["additional_review_required"] is True
    assert status["clinical_review_required"] is True


def test_all_na_is_rejected_by_pipeline_validation():
    """8개 모두 N/A는 스키마는 허용하지만 validate_judge_output은 거부한다(항상 적용 항목 존재)."""
    output = make_output(default=None)
    with pytest.raises(report_judge.JudgeValidationError):
        validate_judge_output(
            output,
            report_content=REPORT_TEXT,
            allowed_evidence={},
            rule_results=[],
            context_results=[],
            evidence_policy={},
            required_result={},
        )


def test_empty_criteria_bypassing_schema():
    """비정상 입력: criteria가 빈 목록."""
    output = make_unvalidated_output([])
    status = build_review_status(output, PASSED)
    assert status["review_reasons"] == ["NO_APPLICABLE_CRITERIA"]
    assert status["clinical_review_required"] is True


def test_all_na_with_failed_evidence_keeps_order():
    output = make_output(default=None)
    assert reasons(output, FAILED) == [
        "REQUIRED_EVIDENCE_CHECK_FAILED",
        "NO_APPLICABLE_CRITERIA",
    ]


# ---------------------------------------------------------------------------
# 6. 스키마 경계와 비정상 점수
# ---------------------------------------------------------------------------

@pytest.mark.parametrize("bad_score", [-1, 5, 2.0, True, "2"])
def test_schema_rejects_out_of_range_or_wrong_type_score(bad_score):
    data = make_output().model_dump()
    data["criteria"][0]["score"] = bad_score
    with pytest.raises(ValidationError):
        LLMJudgeOutput.model_validate(data)


def test_schema_rejects_applicable_without_score():
    data = make_output().model_dump()
    data["criteria"][0]["score"] = None
    with pytest.raises(ValidationError):
        LLMJudgeOutput.model_validate(data)


def test_negative_score_bypassing_schema_triggers_low_criterion():
    """비정상 입력: score=-1."""
    criteria = [{"criterion_id": c, "applicable": True, "score": 4} for c in CRITERION_IDS]
    criteria[3]["score"] = -1
    assert "LOW_CRITERION_SCORE" in reasons(make_unvalidated_output(criteria))


def test_applicable_with_none_score_bypassing_schema_raises():
    """비정상 입력: applicable=True, score=None.

    build_review_status에는 `score is not None` 방어 조건이 있으나, 그보다 먼저 호출되는
    calculate_judge_score가 None을 합산하면서 TypeError가 발생한다(현재 동작 고정).
    스키마를 통과한 정상 입력에서는 발생하지 않는다.
    """
    criteria = [{"criterion_id": c, "applicable": True, "score": 4} for c in CRITERION_IDS]
    criteria[0]["score"] = None
    with pytest.raises(TypeError):
        build_review_status(make_unvalidated_output(criteria), PASSED)


# ---------------------------------------------------------------------------
# 7. 기존 조건: 필수 근거 검증 실패, 중대 오류
# ---------------------------------------------------------------------------

@pytest.mark.parametrize("check, failed", [
    ({"passed": True}, False),
    ({"passed": False}, True),
    ({}, True),                        # 키 누락
    ({"passed": None}, True),
    ({"passed": "true"}, True),        # 문자열은 통과로 보지 않는다
    ({"passed": 1}, True),             # True와 같은 값이라도 bool True가 아니면 실패
    ({"passed": True, "missing_paths": ["core.R"]}, False),  # passed만 본다
])
def test_required_evidence_check_condition(check, failed):
    got = reasons(make_output(default=4), check)
    assert ("REQUIRED_EVIDENCE_CHECK_FAILED" in got) is failed
    assert got == (["REQUIRED_EVIDENCE_CHECK_FAILED"] if failed else [])


@pytest.mark.parametrize("code", sorted(CRITICAL_ISSUE_CRITERIA))
def test_each_critical_issue_code_triggers_review(code):
    status = build_review_status(make_output(default=4, issues=[code]), PASSED)
    assert status["review_reasons"] == ["CRITICAL_ISSUES_DETECTED"]
    assert status["critical_issue_count"] == 1
    assert status["additional_review_required"] is True


def test_multiple_critical_issues_single_reason_and_count():
    codes = sorted(CRITICAL_ISSUE_CRITERIA)
    status = build_review_status(make_output(default=4, issues=codes), PASSED)
    assert status["review_reasons"] == ["CRITICAL_ISSUES_DETECTED"]
    assert status["critical_issue_count"] == len(codes)


# ---------------------------------------------------------------------------
# 8. 동시 발생, 중복 방지, 순서
# ---------------------------------------------------------------------------

def test_all_conditions_together_in_order():
    output = make_output(
        {"normative_restraint": 0, "clinical_safety": 1},
        default=2,
        issues=["UNSUPPORTED_NORMATIVE_JUDGMENT"],
    )
    status = build_review_status(output, FAILED)
    assert status["review_reasons"] == [
        "REQUIRED_EVIDENCE_CHECK_FAILED",
        "CRITICAL_ISSUES_DETECTED",
        "LOW_NORMALIZED_SCORE",
        "LOW_CRITERION_SCORE",
    ]
    assert status["critical_issue_count"] == 1


def test_every_low_criterion_produces_single_reason():
    output = make_output(default=0)
    got = reasons(output)
    assert got.count("LOW_CRITERION_SCORE") == 1
    assert got == ["LOW_NORMALIZED_SCORE", "LOW_CRITERION_SCORE"]


@pytest.mark.parametrize("low_count", range(1, 9))
def test_low_criterion_reason_not_duplicated(low_count):
    scores = {cid: (1 if i < low_count else 4) for i, cid in enumerate(CRITERION_IDS)}
    got = reasons(make_output(scores))
    assert got.count("LOW_CRITERION_SCORE") == 1
    assert len(got) == len(set(got))


# 가능한 조합: 근거 실패 여부 × 중대 오류 여부 × 종합 점수 미달 여부 × 개별 항목 미달 여부
_SCORE_CASES = {
    # (low_normalized, low_criterion): 8개 점수
    (False, False): [4] * 8,                    # 100
    (False, True): [4] * 7 + [1],               # 90.62, 1점 존재
    (True, False): [2] * 8,                     # 50, 모두 2점
    (True, True): [1] * 8,                      # 25, 모두 1점
}


@pytest.mark.parametrize(
    "evidence_failed, has_issue, low_norm, low_crit",
    list(itertools.product([False, True], repeat=4)),
)
def test_all_16_combinations_order_and_structure(evidence_failed, has_issue, low_norm, low_crit):
    values = _SCORE_CASES[(low_norm, low_crit)]
    scores = dict(zip(CRITERION_IDS, values))
    issues = []
    if has_issue:
        # 중대 오류가 걸릴 항목(clinical_safety)은 적용 항목이어야 한다.
        issues = ["DEFINITIVE_CLINICAL_CLAIM"]
    output = make_output(scores, issues=issues)
    status = build_review_status(output, FAILED if evidence_failed else PASSED)

    expected = []
    if evidence_failed:
        expected.append("REQUIRED_EVIDENCE_CHECK_FAILED")
    if has_issue:
        expected.append("CRITICAL_ISSUES_DETECTED")
    if low_norm:
        expected.append("LOW_NORMALIZED_SCORE")
    if low_crit:
        expected.append("LOW_CRITERION_SCORE")

    assert list(status) == EXPECTED_KEYS
    assert status["review_reasons"] == expected
    assert status["additional_review_required"] is bool(expected)
    assert status["critical_issue_count"] == (1 if has_issue else 0)
    assert status["clinical_review_required"] is True
    # 사유는 항상 정의된 순서의 부분 수열이다.
    assert status["review_reasons"] == [r for r in REASON_ORDER if r in status["review_reasons"]]


def test_return_structure_and_types():
    status = build_review_status(make_output(default=1), FAILED)
    assert list(status) == EXPECTED_KEYS
    assert isinstance(status["additional_review_required"], bool)
    assert isinstance(status["review_reasons"], list)
    assert all(isinstance(r, str) for r in status["review_reasons"])
    assert isinstance(status["critical_issue_count"], int)
    assert status["clinical_review_required"] is True


def test_function_signature_unchanged():
    import inspect
    params = list(inspect.signature(build_review_status).parameters)
    assert params == ["output", "required_evidence_check"]


def test_reason_list_is_fresh_each_call():
    output = make_output(default=1)
    first = build_review_status(output, FAILED)
    first["review_reasons"].append("TAMPERED")
    second = build_review_status(output, FAILED)
    assert "TAMPERED" not in second["review_reasons"]


# ---------------------------------------------------------------------------
# 9. clinical_review_required는 항상 True
# ---------------------------------------------------------------------------

@pytest.mark.parametrize("default", [None, 0, 1, 2, 3, 4])
@pytest.mark.parametrize("check", [PASSED, FAILED, {}])
def test_clinical_review_always_true(default, check):
    status = build_review_status(make_output(default=default), check)
    assert status["clinical_review_required"] is True


# ---------------------------------------------------------------------------
# 10. 입력 불변성
# ---------------------------------------------------------------------------

def test_inputs_not_mutated():
    output = make_output(
        {"knowledge_fidelity": None, "clinical_safety": 0},
        default=2,
        issues=["DEFINITIVE_CLINICAL_CLAIM"],
    )
    check = {"passed": False, "missing_paths": ["core.R"], "covered_paths": ["core.L"]}
    output_before = copy.deepcopy(output.model_dump())
    check_before = copy.deepcopy(check)
    criteria_ids_before = [id(c) for c in output.criteria]

    build_review_status(output, check)
    build_review_status(output, check)

    assert output.model_dump() == output_before
    assert check == check_before
    assert [id(c) for c in output.criteria] == criteria_ids_before


def test_repeated_calls_are_deterministic():
    output = make_output({"rule_compliance": 1}, default=3, issues=["RULE_CONTRADICTION"])
    results = [build_review_status(output, FAILED) for _ in range(5)]
    assert all(r == results[0] for r in results)


# ---------------------------------------------------------------------------
# 11. 정상 파이프라인 정합성(validate_judge_output 통과 입력)
# ---------------------------------------------------------------------------

def test_pipeline_valid_input_with_optional_na():
    """RAG/규칙 결과가 없으면 선택 항목 3개가 N/A여야 하고, 그 입력이 정책에서도 정상 처리된다."""
    output = make_output({cid: None for cid in OPTIONAL_CRITERIA}, default=3)
    validate_judge_output(
        output,
        report_content=REPORT_TEXT,
        allowed_evidence={},
        rule_results=[],
        context_results=[],
        evidence_policy={},
        required_result={},
    )
    summary = calculate_judge_score(output)
    assert summary["applicable_count"] == 5
    assert summary["normalized_score"] == 75.0
    assert build_review_status(output, PASSED)["review_reasons"] == []


# ---------------------------------------------------------------------------
# 12. 실제 v8~v11 평가 결과와 동일한 점수 구성 재현(파일 의존 없음)
# ---------------------------------------------------------------------------

REAL_CASES = {
    "v8": {
        "scores": {
            "knowledge_fidelity": 1, "rule_compliance": 4, "joint_indicator_review": 2,
            "evidence_grounding": 2, "normative_restraint": 1, "clinical_safety": 3,
            "content_evidence_consistency": 4, "limitation_awareness": 3,
        },
        "issues": ["UNSUPPORTED_NORMATIVE_JUDGMENT"],
        "passed": False,
        "total": 20, "normalized": 62.5,
        "before": ["REQUIRED_EVIDENCE_CHECK_FAILED", "CRITICAL_ISSUES_DETECTED"],
        "after": ["REQUIRED_EVIDENCE_CHECK_FAILED", "CRITICAL_ISSUES_DETECTED",
                  "LOW_NORMALIZED_SCORE", "LOW_CRITERION_SCORE"],
    },
    "v9": {
        "scores": {
            "knowledge_fidelity": 2, "rule_compliance": 1, "joint_indicator_review": 2,
            "evidence_grounding": 1, "normative_restraint": 1, "clinical_safety": 1,
            "content_evidence_consistency": 4, "limitation_awareness": 3,
        },
        "issues": ["UNSUPPORTED_NORMATIVE_JUDGMENT"],
        "passed": False,
        "total": 15, "normalized": 46.88,
        "before": ["REQUIRED_EVIDENCE_CHECK_FAILED", "CRITICAL_ISSUES_DETECTED"],
        "after": ["REQUIRED_EVIDENCE_CHECK_FAILED", "CRITICAL_ISSUES_DETECTED",
                  "LOW_NORMALIZED_SCORE", "LOW_CRITERION_SCORE"],
    },
    "v10": {
        "scores": {
            "knowledge_fidelity": 2, "rule_compliance": 1, "joint_indicator_review": 2,
            "evidence_grounding": 1, "normative_restraint": 2, "clinical_safety": 2,
            "content_evidence_consistency": 4, "limitation_awareness": 2,
        },
        "issues": [],
        "passed": True,
        "total": 16, "normalized": 50.0,
        "before": [],
        "after": ["LOW_NORMALIZED_SCORE", "LOW_CRITERION_SCORE"],
    },
    "v11": {
        "scores": {
            "knowledge_fidelity": 1, "rule_compliance": 2, "joint_indicator_review": 2,
            "evidence_grounding": 2, "normative_restraint": 4, "clinical_safety": 4,
            "content_evidence_consistency": 4, "limitation_awareness": 3,
        },
        "issues": [],
        "passed": True,
        "total": 22, "normalized": 68.75,
        "before": [],
        "after": ["LOW_NORMALIZED_SCORE", "LOW_CRITERION_SCORE"],
    },
}

_LEGACY_REASONS = {"REQUIRED_EVIDENCE_CHECK_FAILED", "CRITICAL_ISSUES_DETECTED", "NO_APPLICABLE_CRITERIA"}


@pytest.mark.parametrize("version", sorted(REAL_CASES, key=lambda v: int(v[1:])))
def test_real_v8_to_v11_score_composition(version):
    case = REAL_CASES[version]
    output = make_output(case["scores"], issues=case["issues"])

    summary = calculate_judge_score(output)
    assert summary == {
        "total_score": case["total"],
        "max_score": 32,
        "normalized_score": case["normalized"],
        "applicable_count": 8,
        "not_applicable_count": 0,
        "not_applicable_ids": [],
        "total_criteria_count": 8,
    }

    status = build_review_status(output, {"passed": case["passed"]})
    assert status == {
        "additional_review_required": True,
        "review_reasons": case["after"],
        "critical_issue_count": len(case["issues"]),
        "clinical_review_required": True,
    }

    # 정책 변경 전 사유(기존 조건)는 그대로 유지되고, 신규 사유는 뒤에 붙는다.
    legacy = [r for r in status["review_reasons"] if r in _LEGACY_REASONS]
    assert legacy == case["before"]
    assert status["review_reasons"][: len(case["before"])] == case["before"]


def test_v10_v11_newly_flagged_by_policy():
    """v10·v11은 기존 조건으로는 추가 검토 대상이 아니었으나 신규 정책으로 대상이 된다."""
    for version in ("v10", "v11"):
        case = REAL_CASES[version]
        assert case["before"] == []
        status = build_review_status(
            make_output(case["scores"], issues=case["issues"]),
            {"passed": case["passed"]},
        )
        assert status["additional_review_required"] is True
