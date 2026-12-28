"""사진 읽기(/ocr/read) 시험. 실제 LLM을 부르지 않는다(FakeClient)."""
import asyncio
import json

import pytest
from fastapi.testclient import TestClient

from app import ocr
from app.config import load_settings
from app.llm import FakeClient, LLMResult, FatalLLMError, OutputTooLongError, QuotaExceededError, RetryableLLMError, make_client
from app.main import create_app

JPEG = b"\xff\xd8\xff\xe0fake-jpeg"
HEADERS = {"Content-Type": "image/jpeg"}
DRAFT = '{"cards":[{"cardNo":1,"responses":[]}],"unreadable":[]}'


def client_with(script):
    fake = FakeClient(script=script)
    s = load_settings(provider="fake", backoff=0.0, prompt_version=1)
    return TestClient(create_app(s, fake)), fake


def test_returns_model_text_as_is():
    http, fake = client_with([DRAFT])
    r = http.post("/ocr/read", content=JPEG, headers=HEADERS)
    assert r.status_code == 200, r.text
    assert r.json()["raw_text"] == DRAFT and r.json()["model"] == "fake-ocr"
    assert fake.calls == 1


def test_default_fake_answer_is_json_draft():
    http, _ = client_with([])
    r = http.post("/ocr/read", content=JPEG, headers=HEADERS)
    assert r.status_code == 200 and '"cards"' in r.json()["raw_text"]


def test_retries_then_succeeds():
    http, fake = client_with([RetryableLLMError("429"), DRAFT])
    assert http.post("/ocr/read", content=JPEG, headers=HEADERS).status_code == 200
    assert fake.calls == 2


def test_gives_up_after_max_attempts():
    http, fake = client_with([RetryableLLMError("429")] * 3)
    r = http.post("/ocr/read", content=JPEG, headers=HEADERS)
    assert r.status_code == 502 and fake.calls == 3


def test_too_long_is_422_without_retry():
    http, fake = client_with([OutputTooLongError("cut"), DRAFT])
    r = http.post("/ocr/read", content=JPEG, headers=HEADERS)
    assert r.status_code == 422 and "카드별로 나누어" in r.json()["message"] and fake.calls == 1


def test_refusal_is_502_and_quota_is_503():
    http, _ = client_with([FatalLLMError("답변 거절")])
    assert http.post("/ocr/read", content=JPEG, headers=HEADERS).status_code == 502
    http, _ = client_with([QuotaExceededError("quota")])
    assert http.post("/ocr/read", content=JPEG, headers=HEADERS).status_code == 503


def test_empty_body_is_422():
    http, fake = client_with([DRAFT])
    assert http.post("/ocr/read", content=b"", headers=HEADERS).status_code == 422
    assert fake.calls == 0


def test_ocr_provider_can_differ_from_coding_provider(monkeypatch):
    monkeypatch.setenv("AI_OCR_PROVIDER", "anthropic")
    s = load_settings(provider="fake")
    assert s.provider == "fake" and s.ocr_provider == "anthropic"
    assert s.ocr_model == "claude-sonnet-5-5"  # 사진 읽기 기본 모델


# ---- 신뢰도가 낮은 행은 "확인 필요" ----
def row(text, review, confidence):
    return {"order": 1, "responseText": text, "inquiryText": "질문", "confidence": confidence, "needsReview": review,
            "note": ""}


def test_prompt_does_not_ask_model_to_make_text_natural():
    assert "자연스러운 한국어가 되도록" not in ocr.PROMPT  # 글을 매끄럽게 고치라고 하면 없는 말을 지어낸다
    assert "덧붙이지" in ocr.PROMPT and "띄어쓰기만" in ocr.PROMPT and "애매한 경우" in ocr.PROMPT


def test_confident_looking_but_low_confidence_row_is_flagged():
    draft = {"cards": [{"cardNo": 1, "responses": [row("봄이고", False, 0.8), row("리본", False, 0.99)]}],
             "unreadable": []}
    http, fake = client_with([draft])
    got = json.loads(http.post("/ocr/read", content=JPEG, headers=HEADERS).json()["raw_text"])["cards"][0]["responses"]
    assert got[0]["needsReview"] is True and got[1]["needsReview"] is False and fake.calls == 1


# ---- 사진 읽기 시간 상한 ----
def test_first_read_over_budget_fails_fast():
    class Slow(FakeClient):
        async def read_image(self, jpeg, prompt):
            await asyncio.sleep(5)

    s = load_settings(provider="fake", backoff=0.0, prompt_version=1, ocr_budget=0.2)
    r = TestClient(create_app(s, Slow())).post("/ocr/read", content=JPEG, headers=HEADERS)
    assert r.status_code == 502 and "오래 걸렸습니다" in r.json()["message"]


# ---- 업로드 크기 한도(10MB): 다 받기 전에 끊는다 ----
def test_oversized_body_is_rejected_by_content_length():
    from app.main import MAX_IMAGE_BYTES

    http, fake = client_with([DRAFT])
    r = http.post("/ocr/read", content=b"x" * (MAX_IMAGE_BYTES + 1), headers=HEADERS)
    assert r.status_code == 413 and fake.calls == 0


def test_oversized_chunked_body_without_length_is_rejected():
    from app.main import MAX_IMAGE_BYTES

    def pieces():  # 길이 헤더 없이 조각으로 보낸다(Transfer-Encoding: chunked)
        for _ in range(MAX_IMAGE_BYTES // 65536 + 2):
            yield b"x" * 65536

    http, fake = client_with([DRAFT])
    r = http.post("/ocr/read", content=pieces(), headers=HEADERS)
    assert r.status_code == 413 and fake.calls == 0


def test_body_at_the_limit_is_accepted_and_chunks_are_joined():
    from app.main import MAX_IMAGE_BYTES

    def pieces():
        yield JPEG
        yield b"y" * (MAX_IMAGE_BYTES - len(JPEG))

    http, fake = client_with([DRAFT])
    r = http.post("/ocr/read", content=pieces(), headers=HEADERS)
    assert r.status_code == 200 and fake.calls == 1
    assert len(fake.images[0]) == MAX_IMAGE_BYTES and fake.images[0].startswith(JPEG)


def test_empty_body_is_rejected():
    http, _ = client_with([DRAFT])
    assert http.post("/ocr/read", content=b"", headers=HEADERS).status_code == 422


# ---- Gemini ----
def gemini(handler, **kw):
    import httpx
    from app.llm import GeminiClient

    s = load_settings(provider="gemini", api_key="k", ocr_model="gem-test", **kw)
    c = GeminiClient(s)
    c._client = httpx.AsyncClient(transport=httpx.MockTransport(handler))
    return c


def test_gemini_reads_image_and_sends_key_in_header_not_url():
    import httpx

    seen = {}

    def handler(req):
        seen["url"], seen["key"], seen["body"] = str(req.url), req.headers.get("x-goog-api-key"), json.loads(req.content)
        return httpx.Response(200, json={"candidates": [{"content": {"parts": [{"text": "{\"cards\": []}"}]}, "finishReason": "STOP"}],
                                         "usageMetadata": {"promptTokenCount": 7, "candidatesTokenCount": 3, "thoughtsTokenCount": 2}})

    r = asyncio.run(gemini(handler).read_image(b"\xff\xd8jpeg", "읽어"))
    assert r.text == '{"cards": []}' and r.usage == {"input": 7, "output": 5}
    assert "k" not in seen["url"].split("?")[-1] and seen["key"] == "k" and "gem-test:generateContent" in seen["url"]
    part = seen["body"]["contents"][0]["parts"]
    assert part[0]["inline_data"]["mime_type"] == "image/jpeg" and part[1]["text"] == "읽어"


def test_gemini_sends_thinking_level_only_when_ocr_effort_set(monkeypatch):
    import httpx

    bodies = []

    def handler(req):
        bodies.append(json.loads(req.content))
        return httpx.Response(200, json={"candidates": [{"content": {"parts": [{"text": "{}"}]}}]})

    for value in ("", "low"):
        monkeypatch.setenv("AI_OCR_EFFORT", value)
        asyncio.run(gemini(handler).read_image(b"j", "p"))
    assert "thinkingConfig" not in bodies[0]["generationConfig"]
    assert bodies[1]["generationConfig"]["thinkingConfig"] == {"thinkingLevel": "low"}


def test_ocr_model_label_shows_effort():
    from app import ocr

    for effort, label in (("medium", "gem-test · Effort medium"), ("", "gem-test · Effort 기본값")):
        client = gemini(lambda req: __import__("httpx").Response(
            200, json={"candidates": [{"content": {"parts": [{"text": "{}"}]}}]}), ocr_effort=effort)
        s = load_settings(provider="gemini", api_key="k")
        assert asyncio.run(ocr.read(b"j", client, s)).model == label


def test_gemini_error_mapping():
    import httpx
    import pytest

    from app.llm import OutputTooLongError, QuotaExceededError, RetryableLLMError

    def run(status, body):
        return asyncio.run(gemini(lambda req: httpx.Response(status, json=body)).read_image(b"j", "p"))

    with pytest.raises(RetryableLLMError):
        run(429, {"error": {"status": "RESOURCE_EXHAUSTED", "message": "quota exceeded for metric PerMinute"}})
    with pytest.raises(QuotaExceededError):
        run(429, {"error": {"status": "RESOURCE_EXHAUSTED", "message": "quota exceeded for metric PerDay"}})
    with pytest.raises(RetryableLLMError):
        run(503, {})
    with pytest.raises(FatalLLMError):
        run(400, {"error": {"message": "bad"}})
    with pytest.raises(FatalLLMError):
        run(200, {"candidates": [{"finishReason": "SAFETY"}]})
    with pytest.raises(OutputTooLongError):
        run(200, {"candidates": [{"finishReason": "MAX_TOKENS", "content": {"parts": [{"text": "{"}]}}]})


def test_gemini_is_ocr_only(monkeypatch):
    import pytest

    monkeypatch.setenv("AI_PROVIDER", "gemini")
    with pytest.raises(ValueError):
        load_settings()
    monkeypatch.setenv("AI_PROVIDER", "fake")
    monkeypatch.setenv("AI_OCR_PROVIDER", "gemini")
    monkeypatch.delenv("AI_OCR_MODEL_GEMINI", raising=False)  # 개발자의 .env 값에 흔들리지 않게
    s = load_settings()
    assert s.ocr_provider == "gemini" and s.ocr_model == "gemini-2.5-pro"
    with pytest.raises(FatalLLMError):
        asyncio.run(gemini(lambda r: None).complete("s", "u"))


def test_gemini_read_timeout_is_not_shorter_than_ocr_budget():
    from app.llm import GeminiClient

    s = load_settings(provider="gemini", api_key="k", llm_timeout=60, ocr_budget=170)
    assert GeminiClient(s)._client.timeout.read == 170


@pytest.mark.parametrize("provider", ["anthropic", "openai"])
def test_ocr_call_waits_as_long_as_the_budget_but_coding_call_does_not(monkeypatch, provider):
    # 글이 많은 사진은 답이 60초를 넘는다. 60초에서 끊으면 처음부터 다시 요청하다 시간 예산을 다 쓴다
    s = load_settings(provider=provider, api_key="k", llm_timeout=60, ocr_budget=170)
    llm = make_client(s)
    api = llm._client.messages if provider == "anthropic" else llm._client.responses
    sent = []

    async def stop(**kwargs):
        sent.append(kwargs.get("timeout", llm._client.timeout))
        raise RuntimeError("stop")

    monkeypatch.setattr(api, "create", stop)
    for call in (llm.read_image(JPEG, "읽기"), llm.complete("system", "user")):
        with pytest.raises(RuntimeError):
            asyncio.run(call)
    ocr_timeout, coding_timeout = sent
    assert ocr_timeout.read == 170 and ocr_timeout.connect == 60
    assert coding_timeout == 60


def rate_limited_read(monkeypatch, provider, headers, **settings):
    """SDK가 429를 던지는 실제 클라이언트로 사진을 읽고, 기다린 시간을 돌려준다"""
    import importlib

    import httpx

    sdk = importlib.import_module(provider)
    s = load_settings(provider=provider, api_key="k", backoff=1.0, **settings)
    llm = make_client(s)

    async def raise_429(**kwargs):
        resp = httpx.Response(429, headers=headers, request=httpx.Request("POST", "https://invalid.local/v1"))
        raise sdk.RateLimitError("rate limit", response=resp, body={"error": {"code": "rate_limit_exceeded"}})

    monkeypatch.setattr(llm._client.messages if provider == "anthropic" else llm._client.responses, "create", raise_429)
    waits = []

    async def record(seconds):
        waits.append(seconds)

    monkeypatch.setattr(ocr.asyncio, "sleep", record)
    with pytest.raises(ocr.OcrFailed):
        asyncio.run(ocr.read(JPEG, llm, s))
    return waits


@pytest.mark.parametrize("provider", ["openai", "anthropic"])
@pytest.mark.parametrize("headers,low", [
    ({"retry-after": "30"}, (30, 30)),
    ({}, (10, 20)),                        # 알려 주지 않으면 10초, 20초
    ({"retry-after": "3600"}, (60, 60)),   # 너무 긴 값은 60초까지만
])
def test_rate_limit_waits_before_reading_again(monkeypatch, provider, headers, low):
    waits = rate_limited_read(monkeypatch, provider, headers)
    assert len(waits) == 2
    assert all(base <= w <= base * 1.25 for w, base in zip(waits, low))


def test_rate_limit_gives_up_instead_of_waiting_past_the_budget(monkeypatch):
    # 예산을 넘겨 기다리면 Spring이 먼저 끊는다
    assert rate_limited_read(monkeypatch, "openai", {"retry-after": "60"}, ocr_budget=30) == []


@pytest.mark.parametrize("code,expected", [(429, True), (500, False)])
def test_gemini_429_is_marked_as_rate_limit(code, expected):
    import httpx

    from app.llm import GeminiClient

    with pytest.raises(RetryableLLMError) as e:
        GeminiClient._raise_for_status(httpx.Response(code, json={"error": {"message": "slow down"}}))
    assert e.value.rate_limited is expected


@pytest.mark.parametrize("reason,error", [
    ("max_output_tokens", OutputTooLongError),  # 사진을 나눠 찍으라고 안내한다
    ("content_filter", FatalLLMError),          # 나눠 찍어도 소용없다
    (None, FatalLLMError),
])
def test_openai_incomplete_answer_is_too_long_only_at_the_output_limit(monkeypatch, reason, error):
    from types import SimpleNamespace

    llm = make_client(load_settings(provider="openai", api_key="k"))

    async def cut_off(**kwargs):
        details = SimpleNamespace(reason=reason) if reason else None
        return SimpleNamespace(status="incomplete", incomplete_details=details, output=[])

    monkeypatch.setattr(llm._client.responses, "create", cut_off)
    with pytest.raises(FatalLLMError) as e:
        asyncio.run(llm.read_image(JPEG, "읽기"))
    assert type(e.value) is error
