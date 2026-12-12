"""AI 서버 설정. 모든 값은 환경 변수(.env)로 받는다. API 키는 코드나 파일에 쓰지 않는다."""
import os
from dataclasses import dataclass
from pathlib import Path

from dotenv import load_dotenv

ROOT = Path(__file__).resolve().parent.parent
load_dotenv(ROOT / ".env")

DEFAULT_MODELS = {
    "anthropic": "claude-sonnet-5-5",
    "openai": "gpt-6.1-terra",
    "fake": "fake-coder",
}


@dataclass(frozen=True)
class Settings:
    provider: str  # anthropic | openai | fake
    model: str
    api_key: str
    prompt_version: int
    prompts_dir: Path
    private_data_dir: Path
    max_tokens: int
    effort: str  # 비우면 모델 기본값
    llm_timeout: float  # LLM 요청 1번의 시간 제한(초)
    max_attempts: int  # 처음 요청 포함 최대 횟수
    backoff: float  # 다시 요청 전 기다리는 시간(초). 시도마다 2배씩 늘린다


def _int(name, default):
    return int(os.getenv(name) or default)


def _float(name, default):
    return float(os.getenv(name) or default)


def load_settings(**override) -> Settings:
    provider = (override.pop("provider", None) or os.getenv("AI_PROVIDER") or "fake").lower()
    if provider not in DEFAULT_MODELS:
        raise ValueError(f"AI_PROVIDER는 {', '.join(DEFAULT_MODELS)} 중 하나여야 합니다: {provider}")
    # 회사를 바꿔 부를 때(평가 스크립트)는 그 회사의 기본 모델을 쓴다
    env_model = os.getenv("AI_MODEL") if provider == (os.getenv("AI_PROVIDER") or "fake").lower() else None
    values = dict(
        provider=provider,
        model=override.pop("model", None) or env_model or DEFAULT_MODELS[provider],
        api_key=os.getenv("AI_API_KEY", ""),
        prompt_version=_int("AI_PROMPT_VERSION", 4),
        prompts_dir=ROOT / "prompts",
        private_data_dir=Path(os.getenv("PRIVATE_DATA_PATH") or ROOT.parent / "private-data").resolve(),
        max_tokens=_int("AI_MAX_TOKENS", 4000),
        effort=os.getenv("AI_EFFORT", "medium"),
        llm_timeout=_float("AI_LLM_TIMEOUT_SECONDS", 60),
        max_attempts=_int("AI_MAX_ATTEMPTS", 3),
        backoff=_float("AI_RETRY_BACKOFF_SECONDS", 1.0),
    )
    values.update(override)
    return Settings(**values)
