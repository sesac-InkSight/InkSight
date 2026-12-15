"""보고서 프롬프트 시험. (기존 tests/test_prompts.py)"""
from app.config import ROOT
from app.report_prompts import (
    PROMPT_VERSION,
    build_user_prompt,
    load_report_prompt,
)

SYSTEM_PROMPT = load_report_prompt(ROOT / "prompts").text


def test_prompt_version():
    assert PROMPT_VERSION == "v1"


def test_system_prompt():
    assert "내담자" in SYSTEM_PROMPT
    assert "content" in SYSTEM_PROMPT
    assert "evidenceScores" in SYSTEM_PROMPT


def test_build_user_prompt():
    summary = "R: 20, Lambda: 0.5"

    result = build_user_prompt(summary)

    assert summary in result
    assert "보고서 초안" in result
    assert "근거 점수" in result


# 추가: 프롬프트를 코드 → prompts/report-v1.md로 옮기면서 문구가 바뀌지 않았는지.
# 기존 app/prompts.py SYSTEM_PROMPT.strip()의 sha256 앞 12자리. v1 문구를 바꾸려면 report-v2.md를 만든다
def test_prompt_v1_text_unchanged():
    prompt = load_report_prompt(ROOT / "prompts")
    assert prompt.version == 1 and prompt.label == "v1"
    assert prompt.fingerprint == "219b7afc451f"
