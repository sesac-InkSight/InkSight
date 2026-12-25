"""회사별 키·모델 환경 변수(AI_API_KEY_OPENAI 등)를 읽는지. 실제 키는 쓰지 않는다."""
import os

import pytest

from app import config
from app.config import key_var, load_settings
from app.llm import FatalLLMError, make_client

NAMES = ["AI_PROVIDER", "AI_MODEL", "AI_API_KEY", "AI_MODEL_OPENAI", "AI_MODEL_ANTHROPIC",
         "AI_API_KEY_OPENAI", "AI_API_KEY_ANTHROPIC"]


@pytest.fixture
def env(monkeypatch):
    for n in NAMES:
        monkeypatch.delenv(n, raising=False)
    return monkeypatch


def test_each_company_uses_its_own_key_and_model(env):
    env.setenv("AI_PROVIDER", "openai")
    env.setenv("AI_API_KEY_OPENAI", "test-openai")
    env.setenv("AI_API_KEY_ANTHROPIC", "test-anthropic")
    env.setenv("AI_MODEL_ANTHROPIC", "claude-haiku-5-5")

    o = load_settings()
    assert (o.provider, o.model, o.api_key) == ("openai", "gpt-6.1-terra", "test-openai")
    a = load_settings(provider="anthropic")
    assert (a.provider, a.model, a.api_key) == ("anthropic", "claude-haiku-5-5", "test-anthropic")


def test_model_override_wins(env):
    env.setenv("AI_MODEL_OPENAI", "gpt-6.1-terra")
    assert load_settings(provider="openai", model="gpt-6-luna").model == "gpt-6-luna"


def test_old_single_names_only_for_default_company(env):
    env.setenv("AI_PROVIDER", "openai")
    env.setenv("AI_API_KEY", "test-old")
    env.setenv("AI_MODEL", "gpt-6-luna")
    assert load_settings().api_key == "test-old"
    assert load_settings().model == "gpt-6-luna"
    a = load_settings(provider="anthropic")  # 예전 키를 다른 회사로 보내지 않는다
    assert a.api_key == "" and a.model == config.DEFAULT_MODELS["anthropic"]


def test_fake_needs_no_key(env):
    s = load_settings(provider="fake")
    assert s.api_key == "" and s.model == "fake-coder"


def test_missing_key_message_names_company_variable(env):
    assert key_var("anthropic") == "AI_API_KEY_ANTHROPIC"
    with pytest.raises(FatalLLMError, match="AI_API_KEY_ANTHROPIC"):
        make_client(load_settings(provider="anthropic"))


@pytest.mark.parametrize("provider", ["anthropic", "openai"])
def test_copied_env_example_keeps_review_off(monkeypatch, provider):
    # README대로 .env.example을 복사해도 코드 기본값(다시 읽기 끔)이 바뀌면 안 된다. 켜지면 사진 한 장에 호출이 더 나간다
    for name in [n for n in os.environ if n.startswith("AI_")]:
        monkeypatch.delenv(name)
    for line in (config.ROOT / ".env.example").read_text(encoding="utf-8").splitlines():
        if line.startswith("AI_"):
            monkeypatch.setenv(*line.split("=", 1))
    assert load_settings(provider=provider).ocr_review_model == ""
