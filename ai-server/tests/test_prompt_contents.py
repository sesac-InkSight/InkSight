"""서비스 기본 부호화 프롬프트와 그 뒤 버전에는 반응내용 기호의 뜻(rules/content-rules.md)이 들어 있다."""
from pathlib import Path

import pytest

from app import rules
from app.config import load_settings
from app.prompts import load_prompt
from app.symbols import ROMAN

ROOT = Path(__file__).resolve().parents[1]


def test_default_prompt_explains_content_codes(monkeypatch):
    monkeypatch.delenv("AI_PROMPT_VERSION", raising=False)
    s = load_settings(provider="fake")

    assert "## 반응내용 (cont)" in load_prompt(s.prompts_dir, s.private_data_dir, s.prompt_version).text
    # .env.example를 그대로 복사해 쓰므로 코드의 기본값과 같아야 한다
    assert f"AI_PROMPT_VERSION={s.prompt_version}\n" in (ROOT / ".env.example").read_text(encoding="utf-8")


@pytest.mark.parametrize("version", [10, 12])
def test_later_versions_keep_them(version):
    s = load_settings(provider="fake")

    assert "## 반응내용 (cont)" in load_prompt(s.prompts_dir, s.private_data_dir, version).text


def test_v13_tells_the_model_the_rules_the_program_checks():
    """app/rules.py가 어기면 다시 묻는 규칙은 처음부터 알려 준다."""
    s = load_settings(provider="fake")
    text = load_prompt(s.prompts_dir, s.private_data_dir, 13).text

    cards = ", ".join(c for c in ROMAN if c in rules.ACHROMATIC_CARDS)
    for told in (f"카드 {cards}는 무채색", "FC, CF, C, Cn을 쓰지 않습니다", "Fr, rF를 주면 pair는 false",
                 "Cn은 다른 결정인과 섞지 않습니다", "F는 다른 결정인과 섞지 않습니다", "dq가 v면 fq에 +를 쓰지 않습니다"):
        assert told in text
    assert "## 반응내용 (cont)" in text
