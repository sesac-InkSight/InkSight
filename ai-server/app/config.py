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
    # 반응 하나의 부호 제안에 쓰는 전체 시간(초, 다시 요청·다시 묻기 포함). 백엔드의 timeout-seconds(200)보다 작아야 한다.
    # 넘기면 Spring이 먼저 끊고 분석 전체가 실패한다
    budget: float = 180.0


def _int(name, default):
    return int(os.getenv(name) or default)


def _float(name, default):
    return float(os.getenv(name) or default)


def key_var(provider: str) -> str:
    """회사별 API 키 환경 변수 이름. 예: openai → AI_API_KEY_OPENAI"""
    return f"AI_API_KEY_{provider.upper()}"


def _company_env(prefix: str, provider: str) -> str:
    """회사별 값(AI_MODEL_OPENAI 등). 없으면 예전 한 개짜리 이름(AI_MODEL)을 쓴다.
    예전 이름은 AI_PROVIDER와 같은 회사일 때만 쓴다(다른 회사 키를 잘못 보내지 않게)."""
    v = os.getenv(f"{prefix}_{provider.upper()}")
    if v:
        return v
    if provider == (os.getenv("AI_PROVIDER") or "fake").lower():
        return os.getenv(prefix, "")
    return ""


def load_settings(**override) -> Settings:
    """AI_PROVIDER: 서비스가 기본으로 쓰는 회사(anthropic | openai | fake).
    키·모델은 회사마다 따로 둔다(AI_API_KEY_OPENAI, AI_MODEL_ANTHROPIC 등). 그래서 평가 스크립트는
    --provider만 바꿔 두 회사를 같은 .env로 부를 수 있다."""
    provider = (override.pop("provider", None) or os.getenv("AI_PROVIDER") or "fake").lower()
    if provider not in DEFAULT_MODELS:
        raise ValueError(f"AI_PROVIDER는 {', '.join(DEFAULT_MODELS)} 중 하나여야 합니다: {provider}")
    api_key = "" if provider == "fake" else _company_env("AI_API_KEY", provider)
    model = "" if provider == "fake" else _company_env("AI_MODEL", provider)
    values = dict(
        provider=provider,
        model=override.pop("model", None) or model or DEFAULT_MODELS[provider],
        api_key=api_key,
        prompt_version=_int("AI_PROMPT_VERSION", 7),
        prompts_dir=ROOT / "prompts",
        private_data_dir=Path(os.getenv("PRIVATE_DATA_PATH") or ROOT.parent / "private-data").resolve(),
        max_tokens=_int("AI_MAX_TOKENS", 4000),
        effort=os.getenv("AI_EFFORT", "medium"),
        llm_timeout=_float("AI_LLM_TIMEOUT_SECONDS", 60),
        max_attempts=_int("AI_MAX_ATTEMPTS", 3),
        backoff=_float("AI_RETRY_BACKOFF_SECONDS", 1.0),
        budget=_float("AI_CODING_BUDGET_SECONDS", 180),
    )
    values.update(override)
    return Settings(**values)
