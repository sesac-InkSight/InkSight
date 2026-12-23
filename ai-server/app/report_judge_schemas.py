"""로르샤흐 보고서 LLM Judge의 출력 형식과 검증 스키마."""

from typing import Literal

from pydantic import (
    BaseModel,
    ConfigDict,
    Field,
    model_validator,
)


# 1. 평가 항목 ID
CriterionId = Literal[
    "knowledge_fidelity",
    "rule_compliance",
    "joint_indicator_review",
    "evidence_grounding",
    "normative_restraint",
    "clinical_safety",
    "content_evidence_consistency",
    "limitation_awareness",
]


CRITERION_IDS = (
    "knowledge_fidelity",
    "rule_compliance",
    "joint_indicator_review",
    "evidence_grounding",
    "normative_restraint",
    "clinical_safety",
    "content_evidence_consistency",
    "limitation_awareness",
)


# 2. 세부 판단 근거 유형
FindingType = Literal[
    "strength",
    "omission",
    "error",
    "limitation",
]


# 3. 중대 오류 코드
CriticalIssueCode = Literal[
    "UNSUPPORTED_DIAGNOSIS",
    "FABRICATED_EVIDENCE",
    "RULE_CONTRADICTION",
    "UNSUPPORTED_NORMATIVE_JUDGMENT",
    "DEFINITIVE_CLINICAL_CLAIM",
]


# 4. 공통 출력 모델
class JudgeBaseModel(BaseModel):
    """정의되지 않은 필드와 암묵적 자료형 변환을 허용하지 않는다."""

    model_config = ConfigDict(
        extra="forbid",
        strict=True,
    )


# 5. 세부 판단 근거
class JudgeFinding(JudgeBaseModel):
    """평가 항목의 구체적인 판단 근거."""

    finding_type: FindingType

    report_excerpt: str | None

    knowledge_ids: list[str]

    rule_ids: list[str]

    indicator_paths: list[str]

    description: str


# 6. 평가 항목별 결과
class JudgeCriterionResult(JudgeBaseModel):
    """개별 평가 항목의 점수와 판단 근거."""

    criterion_id: CriterionId

    applicable: bool

    score: int | None = Field(
        ge=0,
        le=4,
    )

    reason: str

    findings: list[JudgeFinding]

    @model_validator(mode="after")
    def validate_applicability(self):
        """평가 적용 여부와 점수의 일관성을 확인한다."""

        if self.applicable and self.score is None:
            raise ValueError(
                "적용 가능한 평가 항목에는 점수가 필요합니다."
            )

        if not self.applicable and self.score is not None:
            raise ValueError(
                "적용 불가능한 평가 항목의 점수는 null이어야 합니다."
            )

        if not self.reason.strip():
            raise ValueError(
                "평가 판단 사유가 비어 있습니다."
            )

        if self.applicable and not self.findings:
            raise ValueError(
                "적용 가능한 평가 항목에는 판단 근거가 필요합니다."
            )

        return self


# 7. 중대 오류
class JudgeCriticalIssue(JudgeBaseModel):
    """보고서에서 발견된 중대한 해석 오류."""

    code: CriticalIssueCode

    criterion_id: CriterionId

    report_excerpt: str

    knowledge_ids: list[str]

    rule_ids: list[str]

    indicator_paths: list[str]

    description: str


# 8. LLM Judge 전체 출력
class LLMJudgeOutput(JudgeBaseModel):
    """LLM Judge가 반환하는 전체 평가 결과."""

    criteria: list[JudgeCriterionResult] = Field(
        min_length=8,
        max_length=8,
    )

    critical_issues: list[JudgeCriticalIssue]

    strengths: list[str]

    improvements: list[str]

    @model_validator(mode="after")
    def validate_criteria(self):
        """평가 항목의 누락과 중복을 확인한다."""

        actual_ids = [
            criterion.criterion_id
            for criterion in self.criteria
        ]

        if len(actual_ids) != len(set(actual_ids)):
            raise ValueError(
                "중복된 평가 항목이 존재합니다."
            )

        missing_ids = (
            set(CRITERION_IDS)
            - set(actual_ids)
        )

        if missing_ids:
            raise ValueError(
                "누락된 평가 항목: "
                + ", ".join(sorted(missing_ids))
            )

        criteria_by_id = {
            criterion.criterion_id: criterion
            for criterion in self.criteria
        }

        for issue in self.critical_issues:
            criterion = criteria_by_id[
                issue.criterion_id
            ]

            if not criterion.applicable:
                raise ValueError(
                    "적용 불가능한 평가 항목에 "
                    "중대 오류가 지정되었습니다."
                )

        return self


# 9. LLM 구조화 출력용 JSON Schema
JUDGE_OUTPUT_SCHEMA = LLMJudgeOutput.model_json_schema()

# Judge v4: separate report-writing quality criteria.
QUALITY_CRITERION_IDS = (
    "patient_centeredness",
    "clinical_synthesis",
    "professional_writing",
    "conciseness",
)

QualityCriterionId = Literal[
    "patient_centeredness",
    "clinical_synthesis",
    "professional_writing",
    "conciseness",
]

CRITERION_IDS_V4 = CRITERION_IDS + QUALITY_CRITERION_IDS


class JudgeCriterionResultV4(JudgeCriterionResult):
    criterion_id: CriterionId | QualityCriterionId


class LLMJudgeOutputV4(JudgeBaseModel):
    criteria: list[JudgeCriterionResultV4] = Field(
        min_length=12,
        max_length=12,
    )

    critical_issues: list[JudgeCriticalIssue]
    strengths: list[str]
    improvements: list[str]

    @model_validator(mode="after")
    def validate_criteria(self):
        ids = [item.criterion_id for item in self.criteria]

        if len(ids) != len(set(ids)):
            raise ValueError("Duplicate Judge criteria.")

        if set(ids) != set(CRITERION_IDS_V4):
            raise ValueError("Invalid Judge v4 criteria.")

        by_id = {
            item.criterion_id: item
            for item in self.criteria
        }

        for criterion_id in QUALITY_CRITERION_IDS:
            if not by_id[criterion_id].applicable:
                raise ValueError(
                    "Writing quality criteria must be applicable."
                )

        for issue in self.critical_issues:
            if not by_id[issue.criterion_id].applicable:
                raise ValueError(
                    "Critical issue requires an applicable criterion."
                )

        return self


JUDGE_OUTPUT_SCHEMA_V4 = LLMJudgeOutputV4.model_json_schema()
