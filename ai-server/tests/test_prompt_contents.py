"""서비스 기본 부호화 프롬프트와 그 뒤 버전에는 반응내용 기호의 뜻(rules/content-rules.md)이 들어 있다."""
from pathlib import Path

import pytest

from app.config import load_settings
from app.prompts import load_prompt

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
