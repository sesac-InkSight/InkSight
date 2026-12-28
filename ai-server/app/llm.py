"""LLM 회사별 호출. 모두 "시스템 지시문 + 사용자 메시지 → JSON 글"을 돌려준다.

- 재요청은 여기서 하지 않는다(SDK 자동 재시도도 끈다). app/coding.py가 명세서의 규칙대로 한 곳에서 한다.
- 오류는 RetryableLLMError(다시 요청) / FatalLLMError(다시 요청하지 않음)로 바꿔 던진다.
- 로그에 반응 원문을 남기지 않는다. 사용량(토큰)만 돌려준다.
"""
import base64
import json
from dataclasses import dataclass, field

from .config import Settings, key_var
from .symbols import OUTPUT_SCHEMA


class RetryableLLMError(Exception):
    """429, 5xx, 시간 초과, 연결 오류. 기다렸다가 다시 요청한다."""

    def __init__(self, message: str, rate_limited: bool = False, retry_after: float = 0.0):
        super().__init__(message)
        self.rate_limited = rate_limited  # 429. 분당 한도라 다른 오류보다 오래 기다린다
        self.retry_after = retry_after  # 회사가 알려 준 대기 시간(초). 없으면 0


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

    async def read_image(self, jpeg: bytes | None, prompt: str) -> LLMResult:  # pragma: no cover
        """사진 한 장 + 지시문 → 글(JSON이어야 하나 형식 검사는 부르는 쪽이 한다). 모델은 self.ocr_model.
        jpeg가 None이면 지시문(문서에서 뽑은 글 포함)만 보낸다(불러오기)."""
        raise NotImplementedError


def _ocr_timeout(timeout_cls, s: Settings):
    """사진 읽기 1번의 시간 제한. 글이 많은 사진은 llm_timeout(60초)을 넘길 수 있고 답은 다 만든 뒤에야 오므로,
    짧게 끊으면 매번 처음부터 다시 요청한다. 전체 시간은 ocr.read의 예산(ocr_budget)이 지킨다. 연결 대기는 그대로 둔다."""
    return timeout_cls(max(s.llm_timeout, s.ocr_budget), connect=s.llm_timeout)


class AnthropicClient(LLMClient):
    def __init__(self, s: Settings):
        import anthropic

        if not s.api_key:
            raise FatalLLMError(f"{key_var(s.provider)} 환경 변수가 비어 있습니다")
        self._anthropic = anthropic
        self._client = anthropic.AsyncAnthropic(api_key=s.api_key, max_retries=0, timeout=s.llm_timeout)
        self._ocr_timeout = _ocr_timeout(anthropic.Timeout, s)
        self.model = s.model
        self.ocr_model = s.ocr_model
        self.ocr_effort = "medium"
        self._max_tokens = s.max_tokens
        self._ocr_max_tokens = s.ocr_max_tokens
        self._effort = s.effort

    async def read_image(self, jpeg: bytes, prompt: str) -> LLMResult:
        a = self._anthropic
        images = [] if jpeg is None else [{"type": "image", "source": {
            "type": "base64", "media_type": "image/jpeg", "data": base64.b64encode(jpeg).decode()}}]
        try:
            msg = await self._client.messages.create(
                model=self.ocr_model,
                max_tokens=self._ocr_max_tokens,
                timeout=self._ocr_timeout,
                output_config={"effort": self.ocr_effort},
                messages=[{"role": "user", "content": [*images, {"type": "text", "text": prompt}]}],
            )
        except a.APIStatusError as e:
            if _is_quota(e):
                raise QuotaExceededError(f"HTTP {e.status_code} 사용 한도 초과") from e
            if e.status_code == 429:
                raise _rate_limited(e) from e
            if isinstance(e, a.InternalServerError) or e.status_code >= 500:
                raise RetryableLLMError(f"HTTP {e.status_code}") from e
            raise FatalLLMError(f"HTTP {e.status_code}") from e
        except (a.APITimeoutError, a.APIConnectionError) as e:
            raise RetryableLLMError(type(e).__name__) from e
        if msg.stop_reason == "refusal":
            raise FatalLLMError("답변 거절")
        if msg.stop_reason == "max_tokens":
            raise OutputTooLongError("출력이 max_tokens에서 잘림")
        text = "".join(b.text for b in msg.content if b.type == "text")
        return LLMResult(text, {"input": msg.usage.input_tokens, "output": msg.usage.output_tokens})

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
        self._ocr_timeout = _ocr_timeout(openai.Timeout, s)
        self.model = s.model
        self.ocr_model = s.ocr_model
        self.ocr_effort = ""  # 사진 읽기에는 reasoning을 보내지 않는다
        self._max_tokens = s.max_tokens
        self._ocr_max_tokens = s.ocr_max_tokens
        self._effort = s.effort

    # 주의: 실제 OpenAI 호출로는 아직 시험하지 못했다(키 없이 짠 코드). 쓰기 전에 eval/check_openai_ocr.py로
    # 가짜 데이터 사진 한 장을 읽어 확인한다(시험하면 이 주의 문구와 main.py의 시작 경고를 지운다).
    async def read_image(self, jpeg: bytes, prompt: str) -> LLMResult:
        o = self._openai
        images = [] if jpeg is None else [
            {"type": "input_image", "image_url": "data:image/jpeg;base64," + base64.b64encode(jpeg).decode()}]
        try:
            r = await self._client.responses.create(
                model=self.ocr_model,
                input=[{"role": "user", "content": [*images, {"type": "input_text", "text": prompt}]}],
                max_output_tokens=self._ocr_max_tokens,
                timeout=self._ocr_timeout,
                store=False,  # 사진을 OpenAI 쪽에 저장하지 않는다
            )
        except o.APIStatusError as e:
            if _is_quota(e):
                raise QuotaExceededError(f"HTTP {e.status_code} 사용 한도 초과") from e
            if e.status_code == 429:
                raise _rate_limited(e) from e
            if isinstance(e, o.InternalServerError) or e.status_code >= 500:
                raise RetryableLLMError(f"HTTP {e.status_code}") from e
            raise FatalLLMError(f"HTTP {e.status_code}") from e
        except (o.APITimeoutError, o.APIConnectionError) as e:
            raise RetryableLLMError(type(e).__name__) from e
        for item in r.output or []:
            for c in getattr(item, "content", None) or []:
                if getattr(c, "type", "") == "refusal":
                    raise FatalLLMError("답변 거절")
        if r.status == "incomplete":
            # 내용 필터 등 다른 이유로 끊기면 사진을 나눠 찍어도 소용없으므로 "너무 많다"고 안내하지 않는다
            reason = getattr(r.incomplete_details, "reason", None)
            if reason == "max_output_tokens":
                raise OutputTooLongError("출력이 중간에 끊김")
            raise FatalLLMError(f"출력이 중간에 끊김({reason})")
        u = r.usage
        return LLMResult(r.output_text, {"input": u.input_tokens, "output": u.output_tokens})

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
        if r.status == "incomplete":
            raise RetryableLLMError("출력이 중간에 끊김")
        u = r.usage
        cached = getattr(getattr(u, "input_tokens_details", None), "cached_tokens", 0) or 0
        return LLMResult(r.output_text, {
            "input": u.input_tokens - cached, "output": u.output_tokens, "cache_read": cached, "cache_write": 0,
        })


class GeminiClient(LLMClient):
    """Google Gemini로 사진 읽기(OCR)만 한다. REST를 직접 부른다(SDK를 더하지 않으려고. httpx는 anthropic·openai SDK가 이미 쓴다).
    주의: 실제 Gemini 호출로는 아직 시험하지 못했다(키 없이 짠 코드). 쓰기 전에 가짜 데이터 사진 한 장으로 확인한다."""

    URL = "https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
    # 안전·저작권 등으로 답을 막은 경우의 finishReason
    _BLOCKED = {"SAFETY", "RECITATION", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "IMAGE_SAFETY"}

    def __init__(self, s: Settings):
        import httpx

        if not s.api_key:
            raise FatalLLMError(f"{key_var(s.provider)} 환경 변수가 비어 있습니다")
        self._httpx = httpx
        # 한 장을 읽는 데는 60초(llm_timeout)를 넘길 수 있다(생각하는 모델 + 긴 JSON 출력). 응답은 다 만든 뒤에야 오므로
        # 읽기 시간 제한이 짧으면 매 시도가 끊기고 다시 요청이 반복된다. 전체 시간은 ocr.read의 예산(ocr_budget)이 지킨다
        self._client = httpx.AsyncClient(timeout=max(s.llm_timeout, s.ocr_budget))
        self._key = s.api_key
        self.model = s.model
        self.ocr_model = s.ocr_model
        self.ocr_effort = s.ocr_effort
        self._ocr_max_tokens = s.ocr_max_tokens

    async def read_image(self, jpeg: bytes, prompt: str) -> LLMResult:
        httpx = self._httpx
        images = [] if jpeg is None else [
            {"inline_data": {"mime_type": "image/jpeg", "data": base64.b64encode(jpeg).decode()}}]
        body = {
            "contents": [{"parts": [*images, {"text": prompt}]}],
            "generationConfig": {"maxOutputTokens": self._ocr_max_tokens, "responseMimeType": "application/json",
                                 "temperature": 0},
        }
        if self.ocr_effort:  # 받는 값은 모델마다 다르다. 틀린 값은 Gemini가 HTTP 400으로 알려 준다
            body["generationConfig"]["thinkingConfig"] = {"thinkingLevel": self.ocr_effort}
        try:  # 키는 주소가 아니라 헤더로 보낸다(주소는 로그에 남을 수 있다)
            r = await self._client.post(self.URL.format(model=self.ocr_model), json=body,
                                        headers={"x-goog-api-key": self._key})
        except (httpx.TimeoutException, httpx.TransportError) as e:
            raise RetryableLLMError(type(e).__name__) from e
        if r.status_code >= 400:
            self._raise_for_status(r)
        data = r.json()
        feedback = data.get("promptFeedback") or {}
        if feedback.get("blockReason"):
            raise FatalLLMError("답변 거절")
        cand = (data.get("candidates") or [{}])[0]
        reason = cand.get("finishReason", "")
        if reason in self._BLOCKED:
            raise FatalLLMError("답변 거절")
        if reason == "MAX_TOKENS":
            raise OutputTooLongError("출력이 max_tokens에서 잘림")
        text = "".join(p.get("text", "") for p in (cand.get("content") or {}).get("parts") or [] if not p.get("thought"))
        u = data.get("usageMetadata") or {}
        return LLMResult(text, {"input": u.get("promptTokenCount", 0),
                                "output": u.get("candidatesTokenCount", 0) + u.get("thoughtsTokenCount", 0)})

    @staticmethod
    def _raise_for_status(r) -> None:
        code = r.status_code
        try:
            err = r.json().get("error") or {}
        except ValueError:
            err = {}
        text = (str(err.get("status") or "") + " " + str(err.get("message") or "") + " " + str(err.get("details") or "")).lower()
        # 429는 분당 한도(기다리면 풀림)와 일일 한도·잔액 소진(기다려도 안 풀림)이 같이 온다. 뒤쪽만 한도 초과로 본다
        if code == 429 and any(w in text for w in ("perday", "per day", "billing", "depleted", "prepayment")):
            raise QuotaExceededError(f"HTTP {code} 사용 한도 초과")
        if code == 429 or code >= 500:
            raise RetryableLLMError(f"HTTP {code}", code == 429)
        raise FatalLLMError(f"HTTP {code}")

    async def complete(self, system: str, user: str, schema: dict = OUTPUT_SCHEMA) -> LLMResult:
        raise FatalLLMError("Gemini는 사진 읽기(OCR)에만 쓸 수 있습니다. AI_PROVIDER가 아니라 AI_OCR_PROVIDER로 지정하세요")


class FakeClient(LLMClient):
    """API 키 없이 흐름을 시험하는 가짜 LLM. 정확도를 기대하지 않는다.

    시험에서 동작을 바꾸려면 script에 차례로 돌려줄 값(글 또는 예외)을 넣는다.
    """

    def __init__(self, s: Settings | None = None, script: list | None = None):
        self.model = s.model if s else "fake-coder"
        self.ocr_model = s.ocr_model if s else "fake-ocr"
        self.script = list(script or [])
        self.calls = 0
        self.images = []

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


    async def read_image(self, jpeg: bytes, prompt: str) -> LLMResult:
        self.calls += 1
        self.images.append(jpeg)
        if self.script:
            nxt = self.script.pop(0)
            if isinstance(nxt, Exception):
                raise nxt
            if isinstance(nxt, LLMResult):
                return nxt
            return LLMResult(nxt if isinstance(nxt, str) else json.dumps(nxt, ensure_ascii=False))
        sample = {"cards": [{"cardNo": 1, "responses": [
            {"order": 1, "responseText": "박쥐 같아요", "inquiryText": "날개가 펼쳐진 모양이라서요",
             "rowBox": {"x": 0.05, "y": 0.12, "w": 0.9, "h": 0.08}, "confidence": 0.3, "needsReview": True,
             "note": "가짜 LLM: 사진을 보지 않은 예시"}]}], "unreadable": []}
        return LLMResult(json.dumps(sample, ensure_ascii=False), {"input": len(jpeg or prompt), "output": 60})


def make_client(s: Settings) -> LLMClient:
    if s.provider == "anthropic":
        return AnthropicClient(s)
    if s.provider == "openai":
        return OpenAIClient(s)
    if s.provider == "gemini":
        return GeminiClient(s)
    return FakeClient(s)
