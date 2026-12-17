"""로르샤흐 구조적 요약표의 해석 규칙을 처리하는 모듈.

구조적 요약표에 포함된 지표를 바탕으로 해석 조건을 판단한다.
판단 결과와 근거 지표를 AI 보고서 생성에 활용한다.
제공된 점수를 임의로 변경하거나 재계산하지 않는다.
"""

from dataclasses import dataclass
from typing import Any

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

def evaluate_control_001(
    adj_d: int | None,
    cdi: int | None,
) -> RuleResult:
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
