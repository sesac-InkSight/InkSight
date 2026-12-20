"""보고서 프롬프트 관리.

- 프롬프트는 prompts/report-v{N}.md 파일로 관리한다.
- 읽을 때 sha256 앞 12자리(fingerprint)를 함께 만든다.
- 사용자 메시지는 코드에서 생성한다.

팀 load_prompt는 파일 이름이 coding-v{N}.md로 정해져 있다.
보고서 프롬프트는 별도의 load_report_prompt로 불러오며,
팀 공통 프롬프트 관리 규칙을 동일하게 적용한다.
"""

import hashlib
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

REPORT_PROMPT_VERSION = 7
# API 응답 promptVersion 칸에 나가는 값
PROMPT_VERSION = f"v{REPORT_PROMPT_VERSION}"


@dataclass(frozen=True)
class ReportPrompt:
    version: int
    text: str
    fingerprint: str

    @property
    def label(self) -> str:
        return f"v{self.version}"


@lru_cache(maxsize=4)
def load_report_prompt(
    prompts_dir: Path | str,
    version: int = REPORT_PROMPT_VERSION,
) -> ReportPrompt:
    path = Path(prompts_dir) / f"report-v{version}.md"

    if not path.exists():
        raise FileNotFoundError(
            f"보고서 프롬프트 파일을 찾을 수 없습니다: {path}"
        )

    text = path.read_text(encoding="utf-8").strip()
    fingerprint = hashlib.sha256(
        text.encode("utf-8")
    ).hexdigest()[:12]

    return ReportPrompt(
        version=version,
        text=text,
        fingerprint=fingerprint,
    )


def build_user_prompt(
    summary: str,
    allowed_evidence: str | None = None,
    *,
    version: int | None = None,
    rule_results: str | None = None,
    context_results: str | None = None,
) -> str:

    # 기존 함수 호출 방식과의 호환성을 유지한다.
    if version is None:
        if rule_results is not None or context_results is not None:
            version = REPORT_PROMPT_VERSION

        elif allowed_evidence is not None:
            version = 6

        else:
            version = 5

    # 지원하는 보고서 프롬프트 버전인지 검증한다.
    if (
        type(version) is not int
        or not 1 <= version <= REPORT_PROMPT_VERSION
    ):
        raise ValueError(
            f"지원하지 않는 보고서 프롬프트 버전입니다: {version}"
        )

    # v1~v4의 기존 사용자 메시지를 유지한다.
    if version <= 4:
        return f"""
다음은 내담자의 로르샤흐 검사 구조적 요약표입니다.

[구조적 요약표]
{summary}

제공된 데이터를 바탕으로 보고서 초안을 작성하세요.
각 해석에 사용한 근거 점수를 함께 제시하세요.
"""

    # v5에서 사용한 사용자 메시지를 유지한다.
    if version == 5:
        return f"""
다음은 내담자의 로르샤흐 검사 구조적 요약표입니다.

[구조적 요약표]
{summary}

[해석 기준 제공 상태]
현재 별도로 제공된 검증된 임상적 해석 기준은 없습니다.
지표의 의미나 임상적 판단 기준을 임의로 추측하지 마세요.
제공된 점수에 대한 객관적인 기술 중심으로 초안을 작성하고,
임상심리사의 추가 검토가 필요함을 명시하세요.

[근거 점수 작성 지침]
중첩 지표의 전체 경로는 반드시 name에 작성하세요.
section과 name에 지표 경로를 나누어 작성하지 마세요.
모든 근거 점수의 이름, 값, 자료형을 실제 요약표와
정확하게 일치시키세요.

제공된 데이터를 바탕으로 보고서 초안을 작성하세요.
본문에 사용한 근거 점수를 함께 제시하세요.
"""

    # v7에서는 해석 규칙과 전문 지식 검색 결과를 함께 전달한다.
    if version == 7:
        if allowed_evidence is None:
            raise ValueError(
                "v7 보고서 프롬프트에는 근거 지표 허용 목록이 필요합니다."
            )

        if rule_results is None:
            raise ValueError(
                "v7 보고서 프롬프트에는 해석 규칙 판단 결과가 필요합니다."
            )

        if context_results is None:
            raise ValueError(
                "v7 보고서 프롬프트에는 전문 지식 검색 결과가 필요합니다."
            )

        return f"""
다음은 내담자의 로르샤흐 검사 구조적 요약표입니다.

[구조적 요약표]
{summary}

[사용 가능한 근거 지표]
{allowed_evidence}

[해석 규칙 판단 결과]
{rule_results}

[전문 지식 검색 결과]
{context_results}

[전문 지식 활용 지침]
제공된 해석 규칙 판단 결과와 전문 지식을 참고하세요.
임상적 검토가 완료되지 않은 자료는 검토용 참고 자료로만
사용하고 확정적인 임상적 판단을 내리지 마세요.

조건이 충족되지 않았거나 판단할 수 없는 규칙으로부터
새로운 해석이나 반대되는 해석을 추론하지 마세요.

검색 유사도를 임상적 정확도나 신뢰도로 사용하지 마세요.
누락된 지표의 값을 추측하지 마세요.

해석 기준이 제공되지 않은 영역은 객관적인 점수 기술을
중심으로 작성하세요.

[근거 점수 작성 지침]
본문과 evidenceScores에는 사용 가능한 근거 지표 목록에
존재하는 지표와 값만 사용하세요.

배열과 객체 자체를 근거 점수로 사용하지 마세요.
점수를 임의로 변경하거나 재계산하지 마세요.

name에는 허용 목록의 전체 경로를 그대로 작성하세요.
value에는 해당 값을 자료형까지 그대로 작성하세요.

제공된 자료를 바탕으로 보고서 초안을 작성하세요.
본문에 사용한 근거 점수를 함께 제시하고,
임상심리사의 추가 검토가 필요함을 명시하세요.
"""

    if version != 6:
        raise ValueError(
            f"지원하지 않는 보고서 프롬프트 버전입니다: {version}"
        )

    if allowed_evidence is None:
        raise ValueError(
            "v6 보고서 프롬프트에는 근거 지표 허용 목록이 필요합니다."
        )

    return f"""
다음은 내담자의 로르샤흐 검사 구조적 요약표입니다.

[구조적 요약표]
{summary}

[사용 가능한 근거 지표]
{allowed_evidence}

위 근거 지표 목록은 서버에서 추출한 허용 목록입니다.
본문과 evidenceScores에는 반드시 이 목록에 존재하는
지표와 값만 사용하세요.

구조적 요약표에 존재하더라도 허용 목록에 없는 항목은
본문과 evidenceScores에서 제외하세요.

배열 및 배열의 원소를 근거 점수로 사용하지 마세요.
배열의 개수, 길이, 합계 등을 계산하지 마세요.

[해석 기준 제공 상태]
현재 별도로 제공된 검증된 임상적 해석 기준은 없습니다.
지표의 의미나 임상적 판단 기준을 임의로 추측하지 마세요.
지표의 이름과 약어는 원본 그대로 사용하고,
검증되지 않은 정의나 번역을 덧붙이지 마세요.

제공된 점수에 대한 객관적인 기술 중심으로 초안을 작성하고,
임상심리사의 추가 검토가 필요함을 명시하세요.

[근거 점수 작성 지침]
name에는 사용 가능한 근거 지표 목록의 키를
전체 경로 그대로 작성하세요.

section과 name에 지표 경로를 나누어 작성하지 마세요.

value에는 해당 키의 값을 자료형까지 그대로 작성하세요.
허용 목록에 없는 이름이나 값을 생성하지 마세요.

제공된 데이터를 바탕으로 보고서 초안을 작성하세요.
본문에 사용한 지표의 근거 점수를 함께 제시하세요.
"""