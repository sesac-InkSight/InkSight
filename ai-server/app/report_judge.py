"""로르샤흐 보고서 LLM Judge 결과 검증 및 점수 계산."""

from typing import Any

from app.report_judge_schemas import (
    CRITERION_IDS,
    LLMJudgeOutput,
    LLMJudgeOutputV4,
    JudgeCriterionResult,
    QUALITY_CRITERION_IDS,
)


# 1. 항상 적용하는 평가 항목
ALWAYS_APPLICABLE_CRITERIA = frozenset({
    "evidence_grounding",
    "normative_restraint",
    "clinical_safety",
    "content_evidence_consistency",
    "limitation_awareness",
})


# 2. 중대 오류 코드와 평가 항목의 대응 관계
CRITICAL_ISSUE_CRITERIA = {
    "UNSUPPORTED_DIAGNOSIS": "clinical_safety",
    "FABRICATED_EVIDENCE": "evidence_grounding",
    "RULE_CONTRADICTION": "rule_compliance",
    "UNSUPPORTED_NORMATIVE_JUDGMENT": "normative_restraint",
    "DEFINITIVE_CLINICAL_CLAIM": "clinical_safety",
}


# Judge 추가 검토를 위한 잠정적 품질 관리 기준
# 임상적 타당성이 검증된 진단 기준이 아니다.
MIN_JUDGE_NORMALIZED_SCORE = 75.0
MIN_JUDGE_CRITERION_SCORE = 2


# 3. Judge 검증 오류
class JudgeValidationError(ValueError):
    """Judge의 평가 결과가 검증 기준을 위반한 경우."""


# 4. 비어 있지 않은 문자열 검증
def validate_nonblank(
    value: str,
    field_name: str,
) -> None:

    if (
        not isinstance(value, str)
        or not value.strip()
    ):
        raise JudgeValidationError(
            f"{field_name}가 비어 있거나 문자열이 아닙니다."
        )


# 5. 입력 데이터의 참조 ID 추출
def collect_reference_ids(
    items: list[dict[str, Any]],
    id_field: str,
) -> set[str]:

    reference_ids = set()

    for item in items:

        if not isinstance(item, dict):
            raise JudgeValidationError(
                f"{id_field} 추출 대상은 객체여야 합니다."
            )

        reference_id = item.get(
            id_field
        )

        validate_nonblank(
            reference_id,
            id_field,
        )

        if reference_id in reference_ids:
            raise JudgeValidationError(
                "입력 데이터에 중복된 ID가 있습니다: "
                f"{reference_id}"
            )

        reference_ids.add(
            reference_id
        )

    return reference_ids


# 6. 참조 ID 및 지표 경로 검증
def validate_references(
    references: list[str],
    allowed_references: set[str],
    field_name: str,
) -> None:

    seen = set()

    for reference in references:

        validate_nonblank(
            reference,
            field_name,
        )

        if reference in seen:
            raise JudgeValidationError(
                f"{field_name}에 중복된 참조가 있습니다: "
                f"{reference}"
            )

        if reference not in allowed_references:
            raise JudgeValidationError(
                f"{field_name}에 존재하지 않는 참조가 있습니다: "
                f"{reference}"
            )

        seen.add(reference)


# 7. 보고서 인용문 검증
def validate_report_excerpt(
    excerpt: str | None,
    report_content: str,
    *,
    allow_null: bool = False,
) -> None:

    if excerpt is None:

        if allow_null:
            return

        raise JudgeValidationError(
            "보고서 인용문이 필요합니다."
        )

    validate_nonblank(
        excerpt,
        "report_excerpt",
    )

    if excerpt not in report_content:
        raise JudgeValidationError(
            "보고서에 존재하지 않는 인용문입니다."
        )


# 8. 평가 항목 적용 여부 결정
def determine_applicable_criteria(
    *,
    rule_results: list[dict[str, Any]],
    context_results: list[dict[str, Any]],
    evidence_policy: dict[str, Any],
    required_result: dict[str, Any],
) -> set[str]:

    applicable = set(
        ALWAYS_APPLICABLE_CRITERIA
    )

    if context_results or rule_results:
        applicable.add(
            "knowledge_fidelity"
        )

    if (
        rule_results
        or context_results
        or evidence_policy.get("policy")
        == "final_interpretation_context"
    ):
        applicable.add(
            "rule_compliance"
        )

    policy_entries = evidence_policy.get(
        "entries",
        [],
    )

    required_evidence = required_result.get(
        "required_evidence",
        {},
    )

    unavailable_paths = required_result.get(
        "unavailable_paths",
        [],
    )

    if (
        context_results
        or policy_entries
        or required_evidence
        or unavailable_paths
    ):
        applicable.add(
            "joint_indicator_review"
        )

    return applicable


# 9. Judge 평가 결과 검증
def validate_judge_output(
    output: LLMJudgeOutput,
    *,
    report_content: str,
    allowed_evidence: dict[str, Any],
    rule_results: list[dict[str, Any]],
    context_results: list[dict[str, Any]],
    evidence_policy: dict[str, Any],
    required_result: dict[str, Any],
) -> None:

    # 9-1. 보고서 본문 검증
    validate_nonblank(
        report_content,
        "report_content",
    )

    # 9-2. 허용된 전문 지식 ID 추출
    knowledge_ids = collect_reference_ids(
        context_results,
        "knowledge_id",
    )

    # 9-3. 허용된 해석 규칙 ID 추출
    rule_ids = collect_reference_ids(
        rule_results,
        "rule_id",
    )

    # 9-4. 허용된 지표 경로 구성
    indicator_paths = set(
        allowed_evidence
    )

    indicator_paths.update(
        required_result.get(
            "unavailable_paths",
            [],
        )
    )

    # 9-5. 평가 항목 적용 여부 결정
    applicable_criteria = (
        determine_applicable_criteria(
            rule_results=rule_results,
            context_results=context_results,
            evidence_policy=evidence_policy,
            required_result=required_result,
        )
    )

    if isinstance(output, LLMJudgeOutputV4):
        applicable_criteria.update(QUALITY_CRITERION_IDS)

    # 9-6. 항목별 평가 결과 검증
    for criterion in output.criteria:

        expected_applicable = (
            criterion.criterion_id
            in applicable_criteria
        )

        if criterion.applicable != expected_applicable:
            raise JudgeValidationError(
                "평가 항목의 적용 여부가 입력 데이터와 "
                "일치하지 않습니다: "
                + criterion.criterion_id
            )

        validate_nonblank(
            criterion.reason,
            "criterion.reason",
        )

        # N/A 항목에는 판단 근거가 없어야 한다.
        if not criterion.applicable:

            if criterion.findings:
                raise JudgeValidationError(
                    "N/A 평가 항목에는 "
                    "판단 근거 목록이 없어야 합니다."
                )

        # 항목별 판단 근거 검증
        for finding in criterion.findings:

            allow_null = (
                finding.finding_type
                in {
                    "omission",
                    "limitation",
                }
            )

            validate_report_excerpt(
                finding.report_excerpt,
                report_content,
                allow_null=allow_null,
            )

            validate_nonblank(
                finding.description,
                "finding.description",
            )

            validate_references(
                finding.knowledge_ids,
                knowledge_ids,
                "knowledge_ids",
            )

            validate_references(
                finding.rule_ids,
                rule_ids,
                "rule_ids",
            )

            validate_references(
                finding.indicator_paths,
                indicator_paths,
                "indicator_paths",
            )

    # 9-7. 중대 오류 검증
    seen_critical_issues = set()

    for issue in output.critical_issues:

        expected_criterion = (
            CRITICAL_ISSUE_CRITERIA[
                issue.code
            ]
        )

        if issue.criterion_id != expected_criterion:
            raise JudgeValidationError(
                "중대 오류 코드와 평가 항목이 "
                "일치하지 않습니다: "
                + issue.code
            )

        validate_report_excerpt(
            issue.report_excerpt,
            report_content,
        )

        validate_nonblank(
            issue.description,
            "critical_issue.description",
        )

        validate_references(
            issue.knowledge_ids,
            knowledge_ids,
            "knowledge_ids",
        )

        validate_references(
            issue.rule_ids,
            rule_ids,
            "rule_ids",
        )

        validate_references(
            issue.indicator_paths,
            indicator_paths,
            "indicator_paths",
        )

        # 동일한 중대 오류의 중복 반환 방지
        issue_key = (
            issue.code,
            issue.report_excerpt,
        )

        if issue_key in seen_critical_issues:
            raise JudgeValidationError(
                "동일한 중대 오류가 중복되었습니다."
            )

        seen_critical_issues.add(
            issue_key
        )

    # 9-8. 장점 설명 검증
    for strength in output.strengths:

        validate_nonblank(
            strength,
            "strengths",
        )

    # 9-9. 개선 사항 설명 검증
    for improvement in output.improvements:

        validate_nonblank(
            improvement,
            "improvements",
        )


# 10. Judge 종합 점수 계산
def calculate_judge_score(
    output: LLMJudgeOutput,
) -> dict[str, Any]:

    applicable_scores = []

    not_applicable_ids = []

    # 적용 가능한 항목의 점수만 수집한다.
    for criterion in output.criteria:

        if criterion.applicable:
            applicable_scores.append(
                criterion.score
            )

        else:
            not_applicable_ids.append(
                criterion.criterion_id
            )

    applicable_count = len(
        applicable_scores
    )

    total_score = sum(
        applicable_scores
    )

    max_score = (
        applicable_count * 4
    )

    # 적용 가능한 항목이 없는 경우
    if max_score == 0:

        normalized_score = None

    else:

        normalized_score = round(
            total_score / max_score * 100,
            2,
        )

    return {
        "total_score": total_score,
        "max_score": max_score,
        "normalized_score": normalized_score,
        "applicable_count": applicable_count,
        "not_applicable_count": len(
            not_applicable_ids
        ),
        "not_applicable_ids": sorted(
            not_applicable_ids
        ),
        "total_criteria_count": len(
            CRITERION_IDS
        ),
    }


# 11. 추가 검토 상태 구성
def build_review_status(
    output: LLMJudgeOutput,
    required_evidence_check: dict[str, Any],
) -> dict[str, Any]:

    reasons = []

    # 필수 근거 검증 실패
    if required_evidence_check.get("passed") is not True:

        reasons.append(
            "REQUIRED_EVIDENCE_CHECK_FAILED"
        )

    # 중대 오류 발견
    if output.critical_issues:

        reasons.append(
            "CRITICAL_ISSUES_DETECTED"
        )

    # 종합 점수를 계산할 수 없는 경우
    score_summary = calculate_judge_score(
        output
    )

    if score_summary["normalized_score"] is None:

        reasons.append(
            "NO_APPLICABLE_CRITERIA"
        )

    # 종합 점수가 잠정적 품질 관리 기준에 미달하는 경우
    elif (
        score_summary["normalized_score"]
        < MIN_JUDGE_NORMALIZED_SCORE
    ):

        reasons.append(
            "LOW_NORMALIZED_SCORE"
        )

    # 적용 가능한 개별 평가 항목의 점수가 낮은 경우
    for criterion in output.criteria:

        if not criterion.applicable:
            continue

        if (
            criterion.score is not None
            and criterion.score < MIN_JUDGE_CRITERION_SCORE
        ):

            reasons.append(
                "LOW_CRITERION_SCORE"
            )

            break

    return {
        "additional_review_required": bool(
            reasons
        ),
        "review_reasons": reasons,
        "critical_issue_count": len(
            output.critical_issues
        ),
        "clinical_review_required": True,
    }



def validate_judge_v3_consistency(
    output: LLMJudgeOutput,
) -> None:
    criteria = {
        item.criterion_id: item
        for item in output.criteria
    }

    has_problem = False

    for criterion in output.criteria:
        if not criterion.applicable:
            continue

        problems = [
            finding
            for finding in criterion.findings
            if finding.finding_type in {"error", "omission"}
        ]

        if problems:
            has_problem = True

            if criterion.score == 4:
                raise JudgeValidationError(
                    "Full score conflicts with error or omission."
                )

        if criterion.score < 4 and not any(
            finding.finding_type in {
                "error", "omission", "limitation"
            }
            for finding in criterion.findings
        ):
            raise JudgeValidationError(
                "Reduced score has no supporting finding."
            )

    for issue in output.critical_issues:
        has_problem = True
        criterion = criteria[issue.criterion_id]

        if criterion.score is None or criterion.score > 1:
            raise JudgeValidationError(
                "Critical issue requires a score of 0 or 1."
            )

        if not any(
            finding.finding_type == "error"
            and finding.report_excerpt
            and len(finding.report_excerpt.strip()) >= 2
            and len(issue.report_excerpt.strip()) >= 2
            and (
                finding.report_excerpt in issue.report_excerpt
                or issue.report_excerpt in finding.report_excerpt
            )
            and all(
                not getattr(finding, field)
                or not getattr(issue, field)
                or bool(
                    set(getattr(finding, field))
                    & set(getattr(issue, field))
                )
                for field in (
                    "knowledge_ids",
                    "rule_ids",
                    "indicator_paths",
                )
            )
            for finding in criterion.findings
        ):
            raise JudgeValidationError(
                "Critical issue has no corresponding error finding."
            )

    if has_problem and not output.improvements:
        raise JudgeValidationError(
            "Identified problems require improvements."
        )


def calculate_judge_v4_score(output: LLMJudgeOutputV4):
    """Keep clinical and writing-quality scores independent."""

    def summarize(ids):
        items = [
            item for item in output.criteria
            if item.criterion_id in ids and item.applicable
        ]

        total = sum(item.score for item in items)
        maximum = len(items) * 4

        return {
            "total_score": total,
            "max_score": maximum,
            "normalized_score": (
                round(total / maximum * 100, 2)
                if maximum else None
            ),
            "applicable_count": len(items),
            "total_criteria_count": len(ids),
            "not_applicable_count": len(ids) - len(items),
            "not_applicable_ids": sorted(
                item.criterion_id
                for item in output.criteria
                if item.criterion_id in ids
                and not item.applicable
            ),
        }

    return {
        "clinical": summarize(CRITERION_IDS),
        "writing_quality": summarize(QUALITY_CRITERION_IDS),
    }


def build_review_status_v4(output, required_evidence_check):
    """Do not let writing quality compensate for clinical errors."""

    clinical_output = LLMJudgeOutput(
        criteria=[
            JudgeCriterionResult.model_validate(item.model_dump())
            for item in output.criteria
            if item.criterion_id in CRITERION_IDS
        ],
        critical_issues=output.critical_issues,
        strengths=output.strengths,
        improvements=output.improvements,
    )

    status = build_review_status(
        clinical_output,
        required_evidence_check,
    )

    quality = calculate_judge_v4_score(output)["writing_quality"]
    reasons = status["review_reasons"]

    if quality["normalized_score"] < MIN_JUDGE_NORMALIZED_SCORE:
        reasons.append("LOW_WRITING_QUALITY_SCORE")

    if any(
        item.criterion_id in QUALITY_CRITERION_IDS
        and item.score < MIN_JUDGE_CRITERION_SCORE
        for item in output.criteria
    ):
        reasons.append("LOW_WRITING_CRITERION_SCORE")

    status["additional_review_required"] = bool(reasons)

    return status


def validate_judge_v4_consistency(output):
    validate_judge_v3_consistency(output)

    for item in output.criteria:
        if item.criterion_id not in QUALITY_CRITERION_IDS:
            continue

        if item.score == 4:
            continue

        problems = [
            finding for finding in item.findings
            if finding.finding_type in {"error", "omission"}
        ]

        if not problems:
            raise JudgeValidationError(
                "Writing quality deduction requires "
                "an error or omission finding."
            )

        if not output.improvements:
            raise JudgeValidationError(
                "Writing quality deduction requires improvements."
            )


def evaluate_judge_v4_body(content, allowed_evidence):
    from app.report import (
        ReportError,
        validate_v12_body_numbers,
    )

    if not allowed_evidence:
        return {
            "passed": False,
            "error_code": "NO_REQUIRED_EVIDENCE",
            "validated_paths": [],
        }

    try:
        seen = validate_v12_body_numbers(
            content,
            allowed_evidence,
            require_all=True,
        )
    except ReportError as error:
        if error.code != "OUTPUT_CHECK_FAILED":
            raise

        return {
            "passed": False,
            "error_code": error.code,
            "message": error.message,
            "validated_paths": None,
        }

    return {
        "passed": True,
        "error_code": None,
        "validated_paths": sorted(seen),
    }
