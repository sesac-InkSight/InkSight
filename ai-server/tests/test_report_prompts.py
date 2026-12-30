"""보고서 프롬프트 시험. (기존 tests/test_prompts.py)"""
import pytest

from app.config import ROOT
from app.report_prompts import (
    PROMPT_VERSION,
    build_user_prompt,
    load_report_prompt,
)

SYSTEM_PROMPT = load_report_prompt(ROOT / "prompts").text


def test_prompt_version():
    # v3: 근거 점수 name을 요약표 전체 경로로 쓰게 했다(app/report.py validate_evidence_scores와 같은 규칙)
    # v4: 실제 백엔드 요약표(최상위 평평한 지표 + 상단부 중첩)에 맞춰 name·value 규칙을 보완했다
    # v5: 첫 실제 API 응답이 중첩 경로를 section/name으로 나눠 써서 해석 제한·경로 규칙을 보강했다
    # v6: v5 실제 응답이 배열 원소를 근거 점수로 써서 서버 허용 목록을 사용자 메시지에 넣었다
    # v7: 해석 규칙 판단 결과와 전문 지식 검색 결과(RAG)를 사용자 메시지에 넣었다
    # v8~v11: 서술·필수 근거·해석 계획을 차례로 보강했다(기본값으로 쓰지는 않았다)
    # v12: 서버가 단계별로 판정한 최종 해석 결과와 필수 근거만 넘긴다. 기본값을 v7에서 v12로 바꿨다
    # v13~v16: 본문 수치·재평가 이유·대체 소견 구분을 보강했다. 기본값을 v16으로 바꿨다
    assert PROMPT_VERSION == "v16"


def test_current_prompt_is_loaded_by_default():
    prompt = load_report_prompt(ROOT / "prompts")
    assert prompt.label == PROMPT_VERSION
    # 검증 규칙(전체 경로)과 같은 내용을 지시하는지
    assert "전체 경로" in prompt.text


def test_system_prompt():
    assert "내담자" in SYSTEM_PROMPT
    assert "content" in SYSTEM_PROMPT
    assert "evidenceScores" in SYSTEM_PROMPT


def test_build_user_prompt():
    summary = "R: 20, Lambda: 0.5"

    result = build_user_prompt(summary, "{\"R\": 20}")

    assert summary in result
    assert "보고서 초안" in result
    assert "근거 점수" in result


# 추가: 프롬프트를 코드 → prompts/report-v1.md로 옮기면서 문구가 바뀌지 않았는지.
# 기존 app/prompts.py SYSTEM_PROMPT.strip()의 sha256 앞 12자리. v1 문구를 바꾸려면 report-v2.md를 만든다
def test_prompt_v1_text_unchanged():
    # 현재 버전과 상관없이 v1 파일 자체가 그대로인지 본다
    prompt = load_report_prompt(ROOT / "prompts", 1)
    assert prompt.version == 1 and prompt.label == "v1"
    assert prompt.fingerprint == "219b7afc451f"


# ---- 이전 버전 보존과 v4 규칙 ----

# 버전 파일은 한 번 만들면 고치지 않는다. 고치려면 다음 번호 파일을 만든다.
@pytest.mark.parametrize(
    "version, fingerprint",
    [
        (1, "219b7afc451f"),
        (2, "2d14e8800af7"),
        (3, "48659303843e"),
        (4, "4d98f9c908b7"),
    ],
)
def test_prompt_versions_are_preserved(version, fingerprint):
    prompt = load_report_prompt(ROOT / "prompts", version)
    assert prompt.label == f"v{version}"
    assert prompt.fingerprint == fingerprint


def test_v3_prompt_still_has_old_rules():
    # v4를 만들면서 v3 파일을 덮어쓰지 않았는지(문구 수준)
    v3 = load_report_prompt(ROOT / "prompts", 3).text
    assert "예: affect.FC:CF+C" in v3
    assert '"value": "제공된 지표 값"' in v3


V4 = load_report_prompt(ROOT / "prompts", 4).text


def test_v4_keeps_clinical_principles_and_prohibitions():
    # v3의 [작성 원칙]·[금지 사항]은 한 글자도 바꾸지 않았다
    v3 = load_report_prompt(ROOT / "prompts", 3).text

    def section(text, start, end):
        return text[text.index(start):text.index(end)]

    assert section(V4, "[작성 원칙]", "[출력 형식]") == section(v3, "[작성 원칙]", "[출력 형식]")
    assert "정신질환의 진단명을 부여하지 않습니다." in V4
    assert "단정적인 해석을 하지 않습니다." in V4
    assert "근거 없는 임상적 판단을 하지 않습니다." in V4
    assert V4.endswith("생성된 보고서는 임상심리사의 검토를 위한 초안입니다.")


def test_v4_output_example_does_not_force_string_value():
    # v3 예시는 value를 따옴표로 감싸 문자열만 되는 것처럼 보였다
    assert '"value": "제공된 지표 값"' not in V4
    assert '"value": <지표 값>' in V4


def test_v4_name_rules():
    # 평평한 지표는 원본 이름 그대로, 중첩 지표는 실제 상위 항목을 마침표로 연결
    assert 'name은 "FC:CF+C"' in V4
    assert '"상단부.반응영역.W+D"' in V4
    # 원본에 없는 접두어 금지(v3 예시 affect.FC:CF+C를 하지 말라는 예로 바꿈)
    assert "접두어를 덧붙이지 않습니다" in V4
    assert '"affect.FC:CF+C"나' in V4
    assert "대소문자, 공백, 특수문자를 바꾸지 않습니다" in V4
    for name in ('"Adj D"', '"SumC\'"', '"X-%"', '"3r+(2)/R"', '"H:(H)+Hd+(Hd)"'):
        assert name in V4


def test_v4_value_type_rules():
    assert "숫자 10은 숫자 10으로" in V4
    assert '문자열 "0"은 문자열 "0"으로' in V4
    assert '문자열 "-"는 문자열 "-"로' in V4
    assert "숫자를 문자열로, 문자열을 숫자로 바꾸지 않습니다" in V4
    assert "참거짓 true와 false, 값 없음 null도 원래 자료형 그대로" in V4
