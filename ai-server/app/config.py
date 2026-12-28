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
    "gemini": "gemini-2.5-pro",  # 사진 읽기(OCR) 전용. 부호 제안에는 쓰지 않는다
    "fake": "fake-coder",
}

# 검사지 사진 읽기(OCR). Haiku는 손글씨를 자신 있게 틀려서(몸→봄, 한 줄 누락) 기본을 Sonnet으로 올렸다. AI_OCR_MODEL_{회사}로 바꾼다
DEFAULT_OCR_MODELS = {
    "anthropic": "claude-sonnet-5-5",
    "openai": "gpt-6.1-terra",
    "gemini": "gemini-2.5-pro",  # 모델 이름은 Google의 최신 목록에서 확인해 AI_OCR_MODEL_GEMINI로 바꾼다
    "fake": "fake-ocr",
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
    ocr_provider: str = ""  # 사진 읽기에 쓰는 회사. 비우면 provider와 같다(AI_OCR_PROVIDER)
    ocr_model: str = ""  # 사진 읽기에 쓰는 모델
    ocr_effort: str = ""  # Gemini 사진 읽기의 추론 강도. 비우면 모델 기본값
    # 한 장에서 읽을 수 있는 분량의 상한. 반응 한 행이 출력 약 200토큰이라 한 장에 70행 안팎까지 들어간다
    ocr_max_tokens: int = 16000
    # 사진 한 장을 읽는 데 쓸 수 있는 전체 시간(초). 백엔드의 ocr-timeout-seconds(200)보다 작아야 한다.
    # 넘으면 읽기를 실패 처리한다
    ocr_budget: float = 170.0
    # 모델이 스스로 "확실"이라 해도 신뢰도가 이 값 미만이면 확인 필요로 본다(몸→봄 같은 자신 있는 오독을 잡으려는 것). 0이면 끔, 1이면 사실상 전 행
    ocr_review_confidence: float = 0.95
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
    explicit = override.get("provider") is not None  # 사진 읽기용 설정은 회사를 직접 넘겨 부른다
    provider = (override.pop("provider", None) or os.getenv("AI_PROVIDER") or "fake").lower()
    if provider not in DEFAULT_MODELS:
        raise ValueError(f"AI_PROVIDER는 {', '.join(DEFAULT_MODELS)} 중 하나여야 합니다: {provider}")
    if provider == "gemini" and not explicit:
        raise ValueError("AI_PROVIDER는 gemini가 될 수 없습니다. Gemini는 사진 읽기 전용이라 AI_OCR_PROVIDER=gemini로 지정하세요")
    api_key = "" if provider == "fake" else _company_env("AI_API_KEY", provider)
    model = "" if provider == "fake" else _company_env("AI_MODEL", provider)
    # 부호 제안은 openai, 사진 읽기는 anthropic(Haiku)처럼 따로 쓸 수 있다
    ocr_provider = (os.getenv("AI_OCR_PROVIDER") or provider).lower()
    if ocr_provider not in DEFAULT_MODELS:
        raise ValueError(f"AI_OCR_PROVIDER는 {', '.join(DEFAULT_MODELS)} 중 하나여야 합니다: {ocr_provider}")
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
        ocr_provider=ocr_provider,
        ocr_model=override.pop("ocr_model", None)
        or ("" if ocr_provider == "fake" else _company_env("AI_OCR_MODEL", ocr_provider))
        or DEFAULT_OCR_MODELS[ocr_provider],
        ocr_effort=os.getenv("AI_OCR_EFFORT", ""),
        ocr_max_tokens=_int("AI_OCR_MAX_TOKENS", 16000),
        ocr_budget=_float("AI_OCR_BUDGET_SECONDS", 170),
        budget=_float("AI_CODING_BUDGET_SECONDS", 180),
        ocr_review_confidence=_float("AI_OCR_REVIEW_CONFIDENCE", 0.95),
    )
    values.update(override)
    return Settings(**values)
