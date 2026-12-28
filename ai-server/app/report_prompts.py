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


# 실제 운영 기본 버전
REPORT_PROMPT_VERSION = 16

# 현재 지원하는 최대 프롬프트 버전
MAX_REPORT_PROMPT_VERSION = 16

# API 응답 promptVersion 칸에 나가는 기본값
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
    required_result: str | None = None,
    interpretation_plan: str | None = None,
    control_context: str | None = None,
    writing_request: str | None = None,
) -> str:

    # 기존 함수 호출 방식과의 호환성을 유지한다.
    if version is None:
        if rule_results is not None or context_results is not None:
            version = 7

        elif allowed_evidence is not None:
            version = 6

        else:
            version = 5

    # 지원하는 보고서 프롬프트 버전인지 검증한다.
    if (
        type(version) is not int
        or not 1 <= version <= MAX_REPORT_PROMPT_VERSION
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

    # v12 uses the final server interpretation context.
    if version in (12, 13, 14, 15, 16):
        required_inputs = (
            ("사용 가능한 근거 지표", allowed_evidence),
            ("최종 단계별 해석 결과", control_context),
        )

        for name, value in required_inputs:
            if not isinstance(value, str) or not value.strip():
                raise ValueError(
                    f"v12 사용자 프롬프트에 {name}이(가) 필요합니다."
                )

        if writing_request is None:
            writing_request = """서버가 허용한 해석 결과를 종합하여
내담자의 심리적 기능에 관한 임상적 소견을 작성하세요.

최종 해석 상태와 각 소견의 적용 범위를 준수하세요.
지표의 정의나 검토 필요성만 반복하지 마세요.
필수 근거를 본문과 evidenceScores에 반영하세요.
제공되지 않은 근거나 개인력을 추정하지 마세요.

시스템 프롬프트의 JSON 출력 계약을 준수하세요."""

        return f"""
다음은 서버에서 검증한 로르샤흐 검사 해석 결과입니다.

[사용 가능한 근거 지표]
{allowed_evidence}

[최종 단계별 해석 결과]
{control_context}

[보고서 작성 요청]
{writing_request}
"""


    if version == 11:
        required_inputs = (
            ("구조적 요약표", summary),
            ("사용 가능한 근거 지표", allowed_evidence),
            ("해석 규칙 판단 결과", rule_results),
            ("전문 지식 검색 결과", context_results),
            ("필수 근거 추출 결과", required_result),
            ("서버 검증 해석 계획", interpretation_plan),
        )

        for name, value in required_inputs:
            if not isinstance(value, str) or not value.strip():
                raise ValueError(
                    f"v11 보고서 프롬프트에는 {name}이(가) 필요합니다."
                )

        return f"""
다음은 내담자의 로르샤흐 검사 구조적 요약표와
보고서 작성에 필요한 전문 지식, 필수 근거 및
서버 검증 해석 계획입니다.

[구조적 요약표]
{summary}

[사용 가능한 근거 지표]
{allowed_evidence}

[해석 규칙 판단 결과]
{rule_results}

[전문 지식 검색 결과]
{context_results}

[필수 근거 추출 결과]
{required_result}

[서버 검증 해석 계획]
{interpretation_plan}

[보고서 작성 요청]
시스템 프롬프트의 작성 절차와 해석 제한을 따르세요.

사용 가능한 근거 지표에 존재하는 값만 사용하세요.
원본 요약표에 존재하더라도 제외된 값은 사용하지 마세요.

서버의 규칙 및 조건 판단 결과를 다시 계산하거나
변경하지 마세요.

해석 계획의 정의, 검토 사항, 조건 판단 결과,
해석 제한 및 규준 정책을 구분하여 적용하세요.

조건이 충족되지 않았다는 사실만으로
반대되는 임상적 결론을 도출하지 마세요.

required_evidence에 포함된 모든 지표를
실제 값과 함께 본문에서 검토하고
evidenceScores에도 빠짐없이 포함하세요.

unavailable_paths 및 unavailable_indicators에
포함된 지표의 값을 추측하지 마세요.

관련 지표를 단순히 나열하지 말고
제공된 범위 안에서 검토 목적과 관계를 설명하세요.

근거 없는 규준 판단이나 반응 수의 충분성 판단을
수행하지 마세요.

검토 사항과 내담자에 대한 임상적 결론을 구분하세요.

본문에는 임상적 표시 명칭을 사용하고
내부 지표 경로, 규칙 ID, 지식 ID, 정책 ID,
조건 ID 및 내부 필드명을 노출하지 마세요.

evidenceScores에는 전체 경로와 원본 값을
자료형까지 그대로 유지하세요.

동일한 근거 경로를 중복하여 반환하지 마세요.

임상심리사의 추가 검토가 필요한 보고서 초안을
지정된 JSON 형식으로 반환하세요.
"""

    # v10에서는 서버가 추출한 필수 근거를 함께 전달한다.
    if version == 10:
        if allowed_evidence is None:
            raise ValueError(
                "v10 보고서 프롬프트에는 근거 지표 허용 목록이 필요합니다."
            )

        if rule_results is None:
            raise ValueError(
                "v10 보고서 프롬프트에는 해석 규칙 판단 결과가 필요합니다."
            )

        if context_results is None:
            raise ValueError(
                "v10 보고서 프롬프트에는 전문 지식 검색 결과가 필요합니다."
            )

        if required_result is None:
            raise ValueError(
                "v10 보고서 프롬프트에는 필수 근거 추출 결과가 필요합니다."
            )

        return f"""
다음은 내담자의 로르샤흐 검사 구조적 요약표와
보고서 작성에 필요한 전문 지식 및 필수 근거입니다.

[구조적 요약표]
{summary}

[사용 가능한 근거 지표]
{allowed_evidence}

[해석 규칙 판단 결과]
{rule_results}

[전문 지식 검색 결과]
{context_results}

[필수 근거 추출 결과]
{required_result}

[보고서 작성 요청]
시스템 프롬프트의 작성 절차와 해석 제한을 따르세요.

required_evidence에 포함된 모든 지표를
실제 값과 함께 본문에서 검토하고
evidenceScores에도 빠짐없이 포함하세요.

unavailable_paths에 포함된 지표의 값을 추측하지 말고
해당 지표에 의존하는 해석의 제한을 명시하세요.

필수 지표의 검토와 임상적 결론을 구분하세요.
전문 지식의 정의, 조건 및 검토 방향을 임의로 확대하지 마세요.

추가 근거는 실제 검토에 필요한 경우에만 선택하세요.

본문에는 표시 명칭을 사용하고,
evidenceScores에는 전체 경로와 원본 값을
자료형까지 그대로 유지하세요.

임상심리사의 추가 검토가 필요한 보고서 초안을
지정된 JSON 형식으로 반환하세요.
"""

    # v9에서는 전문 지식 충실성과 해석 안전성을 강화한다.
    if version == 9:
        if allowed_evidence is None:
            raise ValueError(
                "v9 보고서 프롬프트에는 근거 지표 허용 목록이 필요합니다."
            )

        if rule_results is None:
            raise ValueError(
                "v9 보고서 프롬프트에는 해석 규칙 판단 결과가 필요합니다."
            )

        if context_results is None:
            raise ValueError(
                "v9 보고서 프롬프트에는 전문 지식 검색 결과가 필요합니다."
            )

        return f"""
다음은 내담자의 로르샤흐 검사 구조적 요약표와
보고서 작성에 필요한 전문 지식입니다.

[구조적 요약표]
{summary}

[사용 가능한 근거 지표]
{allowed_evidence}

[해석 규칙 판단 결과]
{rule_results}

[전문 지식 검색 결과]
{context_results}

[보고서 작성 지침]
구조적 요약표의 점수를 단순히 반복하지 마세요.

조건이 충족된 해석 규칙과 관련 전문 지식을 바탕으로
해석에 필요한 근거 지표를 선택하세요.

전문 지식의 정의, 적용 조건, 공동 검토 지표,
제한 사항을 구분하여 확인하세요.

해석 가설, 실제 근거 점수, 관련 지표 간 관계,
추가 검토 사항 및 해석의 제한을 자연스럽게 작성하세요.

해석 영역별로 제목과 문단을 구분하세요.

[전문 지식 활용 지침]
임상적 검토가 완료되지 않은 자료는 검토용 참고 자료로만
사용하고 확정적인 임상적 판단을 내리지 마세요.

조건이 충족되지 않았거나 판단할 수 없는 규칙으로부터
새로운 해석이나 반대되는 해석을 추론하지 마세요.

서버에서 판단한 규칙의 matched 값을 변경하지 마세요.

검색 유사도를 임상적 정확도나 신뢰도로 사용하지 마세요.
누락된 지표의 값을 추측하지 마세요.

해석 기준이 제공되지 않은 영역은 임의로 해석하지 말고,
해석의 제한을 명시하세요.

해당 영역의 모든 점수를 나열하지 말고,
필요한 경우에만 객관적인 점수를 기술하세요.

[전문 지식 충실성 지침]
지표의 정의를 제공된 전문 지식의 범위 내에서 설명하세요.

특정 개념과 관련된다는 설명을 해당 개념을 직접
측정하거나 확정한다는 설명으로 변경하지 마세요.

전문 지식에서 구분하도록 명시한 개념을
하나의 지표가 모두 나타내는 것처럼 설명하지 마세요.

함께 고려하도록 안내된 개념을 지표의 정의에
임의로 추가하지 마세요.

전문 지식이 추가 검토 방향만 제공하는 경우,
이를 확정적인 해석 결과로 바꾸지 마세요.

제공되지 않은 지표 간 관계의 방향, 강도 또는
인과관계를 임의로 생성하지 마세요.

[관련 지표 공동 검토 지침]
전문 지식에서 함께 검토하도록 명시한 지표를 확인하세요.

해당 전문 지식을 해석에 활용하는 경우,
함께 검토하도록 명시된 유효한 지표를 빠뜨리지 마세요.

공동 검토 지표의 실제 값을 본문에 반영하고,
제공된 전문 지식의 범위 내에서 관계를 검토하세요.

관련 지표 목록에 있다는 이유만으로
모든 지표를 기계적으로 선택하지 마세요.

필요한 지표가 누락되었거나 유효하지 않은 경우,
해당 지표에 의존하는 해석을 제한하세요.

[조건별 해석 지침]
전문 지식에 명시된 조건을 실제 근거 점수로 확인하세요.

조건이 충족된 경우에만 해당 조건에 따른
해석이나 주의 사항을 적용하세요.

조건이 충족되지 않았다는 이유만으로
반대되는 임상적 결론을 도출하지 마세요.

조건을 판단할 수 없는 경우에는
조건의 충족 여부를 추측하지 마세요.

조건 확인 결과가 해석 가설의 적용 범위나
타당성 검토에 중요한 경우 본문에 반영하세요.

적용되지 않는 모든 조건을 나열하지 마세요.

[규준 적용 제한 지침]
적용 가능한 판단 기준이 제공되지 않은 경우
점수의 상대적 수준을 판단하지 마세요.

연령별 규준이 필요한 경우에는 연령과 해당 규준이
모두 제공되지 않으면 규준 평가를 하지 마세요.

automatic_normative_interpretation이 false인
전문 지식에 대해서는 자동 규준 평가를 하지 마세요.

근거 없이 상대적으로 높거나 낮다고 평가하지 마세요.
가능성이나 경향 등의 표현으로 완화하더라도
근거 없는 상대적 평가는 허용되지 않습니다.

조건이 충족된 해석 규칙에 명시된 초기 해석 가설과
개별 점수에 대한 새로운 규준 평가를 구분하세요.

본문의 해석과 마지막 제한 사항이
서로 모순되지 않도록 작성하세요.

[핵심 근거 지표 선택 지침]
사용 가능한 근거 지표 목록은 허용 목록입니다.
목록에 존재하는 모든 지표를 사용할 필요는 없습니다.

지표의 값이 0인지 여부가 아니라
해석과 검토에 필요한 관련성을 기준으로 선택하세요.

해석에 필요한 지표를 임의로 생략하지 마세요.
근거 지표의 개수를 줄이는 것 자체를 목표로 하지 마세요.

null, 결측값 표시, 산출 불가 표시 등을
유효한 임상적 점수로 해석하지 마세요.

본문에서 실제 사용한 지표는 evidenceScores에 포함하고,
본문에서 사용하지 않은 지표는 evidenceScores에서 제외하세요.

[본문 표시 명칭 지침]
보고서 본문에는 지표의 표시 명칭 또는
원래 임상적 약어를 사용하세요.

내부 데이터 경로, 규칙 ID, 지식 ID, 검색 방식,
검색 유사도 등의 내부 구현 정보를 노출하지 마세요.

예를 들어 본문에서는 EA로 표현하고,
evidenceScores의 name에는 core.EA를 사용하세요.

위 예시는 표시 형식만 설명하며,
해당 지표가 실제 입력에 존재하는 경우에만 사용하세요.

구성값을 가진 지표는 각 구성값을 구분하여 표현하세요.

지표의 약어를 임의로 확장하거나 번역하지 마세요.

[근거 점수 작성 지침]
본문과 evidenceScores에는 사용 가능한 근거 지표 목록에
존재하는 지표와 값만 사용하세요.

배열과 객체 자체를 근거 점수로 사용하지 마세요.
null을 해석 근거로 사용하지 마세요.
점수를 임의로 변경하거나 재계산하지 마세요.

name에는 허용 목록의 전체 경로를 그대로 작성하세요.
value에는 해당 값을 자료형까지 그대로 작성하세요.

동일한 영역 안에서 동일한 근거 지표를
중복하여 반환하지 마세요.

[최종 검토 지침]
최종 응답을 반환하기 전에 다음 사항을 확인하세요.

- 전문 지식의 정의를 임의로 확대하지 않았는가?
- 구분하도록 명시된 개념을 혼동하지 않았는가?
- 함께 검토하도록 명시된 유효한 지표를 빠뜨리지 않았는가?
- 조건별 해석 지침을 실제 점수에 맞게 적용했는가?
- 적용 가능한 규준 없이 상대적 수준을 판단하지 않았는가?
- 본문에 내부 데이터 경로를 노출하지 않았는가?
- 본문과 evidenceScores의 근거 지표가 일치하는가?
- 근거 지표의 이름, 값, 자료형이 원본과 일치하는가?
- 본문의 해석과 제한 사항이 서로 모순되지 않는가?

문제가 발견되면 수정한 후 최종 응답을 반환하세요.
검토 과정 자체는 응답에 출력하지 마세요.

제공된 전문 지식을 활용하여 보고서 초안을 작성하고,
해석에 실제 사용한 근거 점수를 함께 제시하세요.

해석의 제한 사항과 임상심리사의 추가 검토가
필요함을 명시하세요.
"""

    # v8에서는 전문 지식 기반 해석과 핵심 근거 선택을 우선한다.
    if version == 8:
        if allowed_evidence is None:
            raise ValueError(
                "v8 보고서 프롬프트에는 근거 지표 허용 목록이 필요합니다."
            )

        if rule_results is None:
            raise ValueError(
                "v8 보고서 프롬프트에는 해석 규칙 판단 결과가 필요합니다."
            )

        if context_results is None:
            raise ValueError(
                "v8 보고서 프롬프트에는 전문 지식 검색 결과가 필요합니다."
            )

        return f"""
다음은 내담자의 로르샤흐 검사 구조적 요약표와
보고서 작성에 필요한 전문 지식입니다.

[구조적 요약표]
{summary}

[사용 가능한 근거 지표]
{allowed_evidence}

[해석 규칙 판단 결과]
{rule_results}

[전문 지식 검색 결과]
{context_results}

[보고서 작성 지침]
구조적 요약표의 점수를 단순히 반복하지 마세요.

조건이 충족된 해석 규칙과 관련 전문 지식을 바탕으로
해석에 필요한 근거 지표를 선택하세요.

전문 지식에서 함께 검토하도록 안내한 지표는
제공된 지식의 범위 내에서 그 의미와 관계를 검토하세요.

전문 지식이 추가 검토 방향만 제공하는 경우,
이를 확정적인 해석 결과로 바꾸지 마세요.

해석 가설, 실제 근거 점수, 관련 지표 간 관계,
추가 검토 사항 및 해석의 제한을 자연스럽게 작성하세요.

해석 영역별로 제목과 문단을 구분하세요.

[전문 지식 활용 지침]
임상적 검토가 완료되지 않은 자료는 검토용 참고 자료로만
사용하고 확정적인 임상적 판단을 내리지 마세요.

조건이 충족되지 않았거나 판단할 수 없는 규칙으로부터
새로운 해석이나 반대되는 해석을 추론하지 마세요.

검색 유사도를 임상적 정확도나 신뢰도로 사용하지 마세요.
누락된 지표의 값을 추측하지 마세요.

내부 규칙 ID, 지식 ID, 검색 방식, 검색 유사도 등
내부 구현 정보를 보고서 본문에 노출하지 마세요.

해석 기준이 제공되지 않은 영역은 임의로 해석하지 말고,
해석의 제한을 명시하세요.

해당 영역의 모든 점수를 나열하지 말고,
필요한 경우에만 객관적인 점수를 기술하세요.

[핵심 근거 지표 선택 지침]
사용 가능한 근거 지표 목록은 허용 목록입니다.
목록에 존재하는 모든 지표를 사용할 필요는 없습니다.

지표의 값이 0인지 여부가 아니라
해석과 검토에 필요한 관련성을 기준으로 선택하세요.

해석에 필요한 지표를 임의로 생략하지 마세요.
근거 지표의 개수를 줄이는 것 자체를 목표로 하지 마세요.

본문에서 실제 사용한 지표는 evidenceScores에 포함하고,
본문에서 사용하지 않은 지표는 evidenceScores에서 제외하세요.

[근거 점수 작성 지침]
본문과 evidenceScores에는 사용 가능한 근거 지표 목록에
존재하는 지표와 값만 사용하세요.

배열과 객체 자체를 근거 점수로 사용하지 마세요.
null을 해석 근거로 사용하지 마세요.
점수를 임의로 변경하거나 재계산하지 마세요.

name에는 허용 목록의 전체 경로를 그대로 작성하세요.
value에는 해당 값을 자료형까지 그대로 작성하세요.

동일한 영역 안에서 동일한 근거 지표를
중복하여 반환하지 마세요.

제공된 전문 지식을 활용하여 보고서 초안을 작성하고,
해석에 실제 사용한 근거 점수를 함께 제시하세요.

해석의 제한 사항과 임상심리사의 추가 검토가
필요함을 명시하세요.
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