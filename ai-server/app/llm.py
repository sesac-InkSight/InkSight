"""LLM 회사별 호출. 모두 "시스템 지시문 + 사용자 메시지 → JSON 글"을 돌려준다.

- 재요청은 여기서 하지 않는다(SDK 자동 재시도도 끈다). app/coding.py가 명세서의 규칙대로 한 곳에서 한다.
- 오류는 RetryableLLMError(다시 요청) / FatalLLMError(다시 요청하지 않음)로 바꿔 던진다.
- 로그에 반응 원문을 남기지 않는다. 사용량(토큰)만 돌려준다.
"""
import json
from dataclasses import dataclass, field

from .config import Settings, key_var
from .symbols import OUTPUT_SCHEMA


class RetryableLLMError(Exception):
    """429, 5xx, 시간 초과, 연결 오류. 기다렸다가 다시 요청한다."""

    def __init__(self, message: str, rate_limited: bool = False, retry_after: float = 0.0,
                 usage: dict | None = None):
        super().__init__(message)
        self.rate_limited = rate_limited  # 429. 분당 한도라 다른 오류보다 오래 기다린다
        self.retry_after = retry_after  # 회사가 알려 준 대기 시간(초). 없으면 0
        self.usage = usage or {}  # 답이 중간에 끊겨도 돈은 나간다


class FatalLLMError(Exception):
    """400, 401, 403, 404, 답변 거절. 다시 보내도 결과가 같다."""


class OutputTooLongError(FatalLLMError):
    """사진 한 장의 글이 한 번에 낼 수 있는 분량을 넘었다. 다시 보내도 같다."""


class QuotaExceededError(FatalLLMError):
    """사용 한도·잔액 초과. 429로 오지만 기다려도 풀리지 않으므로 다시 요청하지 않고 분석 전체를 멈춘다(12-12 실제 흐름 시험)."""


_QUOTA_WORDS = ("quota", "spend_limit", "billing", "credit balance")


def _is_quota(e) -> bool:
    """회사 응답 본문의 오류 코드·종류·메시지에 한도·잔액 낱말이 있으면 한도 초과로 본다."""
    body = getattr(e, "body", None)
    err = body.get("error", body) if isinstance(body, dict) else {}
    text = " ".join(str(err.get(k) or "") for k in ("code", "type", "message")).lower() if isinstance(err, dict) else ""
    return any(w in text for w in _QUOTA_WORDS)


def _rate_limited(e) -> RetryableLLMError:
    """429 응답의 retry-after-ms(OpenAI) 또는 retry-after(초) 헤더를 읽는다. 날짜 형식이나 잘못된 값은 버린다."""
    for name, per_second in (("retry-after-ms", 1000), ("retry-after", 1)):
        try:
            seconds = float(e.response.headers[name]) / per_second
        except (KeyError, ValueError):
            continue
        if seconds > 0:
            return RetryableLLMError("HTTP 429", True, seconds)
    return RetryableLLMError("HTTP 429", True)


@dataclass
class LLMResult:
    text: str
    usage: dict = field(default_factory=dict)  # input/output/cache_read/cache_write 토큰


class LLMClient:
    model: str

    async def complete(self, system: str, user: str, schema: dict = OUTPUT_SCHEMA) -> LLMResult:  # pragma: no cover
        raise NotImplementedError

class AnthropicClient(LLMClient):
    def __init__(self, s: Settings):
        import anthropic

        if not s.api_key:
            raise FatalLLMError(f"{key_var(s.provider)} 환경 변수가 비어 있습니다")
        self._anthropic = anthropic
        self._client = anthropic.AsyncAnthropic(api_key=s.api_key, max_retries=0, timeout=s.llm_timeout)
        self.model = s.model
        self._max_tokens = s.max_tokens
        self._effort = s.effort

    async def complete(self, system: str, user: str, schema: dict = OUTPUT_SCHEMA) -> LLMResult:
        a = self._anthropic
        output_config = {"format": {"type": "json_schema", "schema": schema}}
        if self._effort:
            output_config["effort"] = self._effort
        try:
            msg = await self._client.messages.create(
                model=self.model,
                max_tokens=self._max_tokens,
                # 시스템 지시문은 매번 같으므로 캐시한다(비용·지연 절감)
                system=[{"type": "text", "text": system, "cache_control": {"type": "ephemeral"}}],
                messages=[{"role": "user", "content": user}],
                output_config=output_config,
            )
        except a.APIStatusError as e:
            if _is_quota(e):
                raise QuotaExceededError(f"HTTP {e.status_code} 사용 한도 초과") from e
            if e.status_code == 429:
                raise _rate_limited(e) from e
            if isinstance(e, a.InternalServerError):
                raise RetryableLLMError(type(e).__name__) from e
            if e.status_code >= 500:
                raise RetryableLLMError(f"HTTP {e.status_code}") from e
            raise FatalLLMError(f"HTTP {e.status_code}") from e
        except (a.APITimeoutError, a.APIConnectionError) as e:
            raise RetryableLLMError(type(e).__name__) from e
        if msg.stop_reason == "refusal":
            raise FatalLLMError("답변 거절")
        if msg.stop_reason == "max_tokens":
            raise RetryableLLMError("출력이 max_tokens에서 잘림")
        text = next((b.text for b in msg.content if b.type == "text"), "")
        u = msg.usage
        return LLMResult(text, {
            "input": u.input_tokens, "output": u.output_tokens,
            "cache_read": getattr(u, "cache_read_input_tokens", 0) or 0,
            "cache_write": getattr(u, "cache_creation_input_tokens", 0) or 0,
        })


class OpenAIClient(LLMClient):
    def __init__(self, s: Settings):
        import openai

        if not s.api_key:
            raise FatalLLMError(f"{key_var(s.provider)} 환경 변수가 비어 있습니다")
        self._openai = openai
        self._client = openai.AsyncOpenAI(api_key=s.api_key, max_retries=0, timeout=s.llm_timeout)
        self.model = s.model
        self._max_tokens = s.max_tokens
        self._effort = s.effort

    async def complete(self, system: str, user: str, schema: dict = OUTPUT_SCHEMA) -> LLMResult:
        o = self._openai
        kwargs = {}
        if self._effort:
            kwargs["reasoning"] = {"effort": self._effort}
        try:
            r = await self._client.responses.create(
                model=self.model,
                instructions=system,  # 앞부분이 같으면 OpenAI가 자동으로 캐시한다
                input=user,
                max_output_tokens=self._max_tokens,
                prompt_cache_key="inksight-coding",
                store=False,  # 요청 내용을 OpenAI 쪽에 저장하지 않는다
                text={"format": {"type": "json_schema", "name": "rorschach_code",
                                 "schema": schema, "strict": True}},
                **kwargs,
            )
        except o.APIStatusError as e:
            if _is_quota(e):
                raise QuotaExceededError(f"HTTP {e.status_code} 사용 한도 초과") from e
            if e.status_code == 429:
                raise _rate_limited(e) from e
            if isinstance(e, o.InternalServerError):
                raise RetryableLLMError(type(e).__name__) from e
            if e.status_code >= 500:
                raise RetryableLLMError(f"HTTP {e.status_code}") from e
            raise FatalLLMError(f"HTTP {e.status_code}") from e
        except (o.APITimeoutError, o.APIConnectionError) as e:
            raise RetryableLLMError(type(e).__name__) from e
        for item in r.output or []:
            for c in getattr(item, "content", None) or []:
                if getattr(c, "type", "") == "refusal":
                    raise FatalLLMError("답변 거절")
        u = r.usage
        details = getattr(u, "input_tokens_details", None)
        cached = getattr(details, "cached_tokens", 0) or 0
        written = getattr(details, "cache_write_tokens", 0) or 0
        usage = {
            "input": u.input_tokens - cached - written, "output": u.output_tokens,
            "cache_read": cached, "cache_write": written,
        } if u else {}
        if r.status == "incomplete":
            raise RetryableLLMError("출력이 중간에 끊김", usage=usage)
        return LLMResult(r.output_text, usage)


class FakeClient(LLMClient):
    """API 키 없이 흐름을 시험하는 가짜 LLM. 정확도를 기대하지 않는다.

    시험에서 동작을 바꾸려면 script에 차례로 돌려줄 값(글 또는 예외)을 넣는다.
    """

    def __init__(self, s: Settings | None = None, script: list | None = None):
        self.model = s.model if s else "fake-coder"
        self.script = list(script or [])
        self.calls = 0

    async def complete(self, system: str, user: str, schema: dict = OUTPUT_SCHEMA) -> LLMResult:
        self.calls += 1
        self.last_user = user
        if self.script:
            nxt = self.script.pop(0)
            if isinstance(nxt, Exception):
                raise nxt
            return LLMResult(nxt if isinstance(nxt, str) else json.dumps(nxt, ensure_ascii=False))
        whole = "영역: W" in user
        out = {"dq": "o", "det": ["F"], "fq": "o", "pair": False, "cont": ["A"], "p": False,
               "z": "ZW" if whole else "none", "sp": [], "s": False,
               "evidence": "가짜 LLM: 형태만 보고 판단", "confidence": 0.3}
        return LLMResult(json.dumps(out, ensure_ascii=False), {"input": len(system) + len(user), "output": 60})


def make_client(s: Settings) -> LLMClient:
    if s.provider == "anthropic":
        return AnthropicClient(s)
    if s.provider == "openai":
        return OpenAIClient(s)
    return FakeClient(s)
