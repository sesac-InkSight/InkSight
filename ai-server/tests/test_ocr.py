"""사진 읽기(/ocr/read) 시험. 실제 LLM을 부르지 않는다(FakeClient)."""
import asyncio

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


# ---- 확인 필요 행만 더 좋은 모델로 다시 읽기 ----
import asyncio
import io
import json

from PIL import Image


def real_jpeg():
    out = io.BytesIO()
    Image.new("RGB", (200, 400), "white").save(out, "JPEG")
    return out.getvalue()


def row(text, review, y):
    return {"order": 1, "responseText": text, "inquiryText": "질문", "regions": [],
            "rowBox": {"x": 0.1, "y": y, "w": 0.8, "h": 0.2}, "confidence": 0.5 if review else 0.99, "needsReview": review, "note": "흐림" if review else ""}


def draft_two_rows():
    return json.dumps({"cards": [{"cardNo": 1, "responses": [row("파리", True, 0.1), row("리본", False, 0.5)]}],
                       "unreadable": []}, ensure_ascii=False)


def review_client(script, review_model="review-model"):
    fake = FakeClient(script=script)
    s = load_settings(provider="fake", backoff=0.0, prompt_version=1, ocr_review_model=review_model)
    return TestClient(create_app(s, fake)), fake


def test_only_flagged_rows_are_read_again_with_review_model():
    again = {"responseText": "피카츄", "inquiryText": "귀가 피카츄처럼", "confidence": 0.9, "needsReview": False, "note": ""}
    http, fake = review_client([draft_two_rows(), json.dumps(again, ensure_ascii=False)])
    r = http.post("/ocr/read", content=real_jpeg(), headers=HEADERS)
    assert r.status_code == 200, r.text
    assert fake.calls == 2 and fake.models == [None, "review-model"]  # 표시 없는 행은 다시 읽지 않는다
    rows = json.loads(r.json()["raw_text"])["cards"][0]["responses"]
    assert rows[0]["responseText"] == "피카츄" and rows[0]["needsReview"] is False
    assert rows[1]["responseText"] == "리본"
    assert r.json()["model"] == "fake-ocr + review-model"


def test_no_flagged_rows_means_no_second_call():
    clean = json.dumps({"cards": [{"cardNo": 1, "responses": [row("리본", False, 0.5)]}], "unreadable": []})
    http, fake = review_client([clean])
    r = http.post("/ocr/read", content=real_jpeg(), headers=HEADERS)
    assert r.status_code == 200 and fake.calls == 1 and r.json()["model"] == "fake-ocr"


def test_review_failure_keeps_first_result():
    http, fake = review_client([draft_two_rows(), FatalLLMError("거절")])
    r = http.post("/ocr/read", content=real_jpeg(), headers=HEADERS)
    assert r.status_code == 200 and r.json()["model"] == "fake-ocr"
    assert json.loads(r.json()["raw_text"])["cards"][0]["responses"][0]["responseText"] == "파리"


def test_unparsable_review_keeps_first_result():
    http, _ = review_client([draft_two_rows(), "읽을 수 없습니다"])
    r = http.post("/ocr/read", content=real_jpeg(), headers=HEADERS)
    assert json.loads(r.json()["raw_text"])["cards"][0]["responses"][0]["responseText"] == "파리"


def test_review_is_off_when_model_is_empty():
    http, fake = review_client([draft_two_rows()], review_model="")
    assert http.post("/ocr/read", content=real_jpeg(), headers=HEADERS).status_code == 200
    assert fake.calls == 1


def test_review_tokens_are_added():
    again = {"responseText": "피카츄", "inquiryText": "귀", "confidence": 0.9, "needsReview": False, "note": ""}
    second = LLMResult(json.dumps(again, ensure_ascii=False), {"input": 120, "output": 30})
    http, _ = review_client([LLMResult(draft_two_rows(), {"input": 1000, "output": 200}), second])
    body = http.post("/ocr/read", content=real_jpeg(), headers=HEADERS).json()
    assert (body["input_tokens"], body["output_tokens"]) == (1120, 230)


def test_crop_keeps_full_width_so_right_edge_text_is_not_cut():
    from app.ocr import _crop

    piece = _crop(real_jpeg(), {"x": 0.1, "y": 0.5, "w": 0.5, "h": 0.1})  # real_jpeg는 200x400
    with Image.open(io.BytesIO(piece)) as img:
        assert img.width == 200  # x·w가 좁아도 가로는 전체
        assert 40 <= img.height <= 70  # 세로는 y~y+h에 여백만큼


def test_crop_reaches_next_row_so_wrapped_last_line_is_kept():
    from app.ocr import _crop

    box = {"x": 0.1, "y": 0.2, "w": 0.5, "h": 0.05}  # 모델이 아랫줄을 빼고 준 높이. real_jpeg는 400px
    short = _crop(real_jpeg(), box)
    long = _crop(real_jpeg(), box, reach=0.4)
    with Image.open(io.BytesIO(short)) as a, Image.open(io.BytesIO(long)) as b:
        assert b.height > a.height + 40  # 다음 행(0.4) 직전까지 포함


def test_review_that_drops_a_line_keeps_first_text_and_flags_it():
    first = json.dumps({"cards": [{"cardNo": 1, "responses": [
        {**row("글쎄요", True, 0.1), "inquiryText": "어떤 신체기관인지 잘 모르겠지만 아마도 위장인 것 같아요. 위장같이 생겼어요"}]}],
        "unreadable": []}, ensure_ascii=False)
    again = {"responseText": "글쎄요", "inquiryText": "어떤 신체기관인지", "confidence": 0.9, "needsReview": False, "note": ""}
    http, _ = review_client([first, json.dumps(again, ensure_ascii=False)])
    got = json.loads(http.post("/ocr/read", content=real_jpeg(), headers=HEADERS).json()["raw_text"])["cards"][0]["responses"][0]
    assert "위장같이" in got["inquiryText"] and got["needsReview"] is True


def test_prompts_do_not_ask_model_to_make_text_natural():
    from app.ocr import PROMPT, REVIEW_PROMPT

    assert "자연스러운 한국어가 되도록" not in REVIEW_PROMPT  # 글을 매끄럽게 고치라고 하면 없는 말을 지어낸다
    assert "덧붙이지" in PROMPT and "덧붙이지" in REVIEW_PROMPT
    assert "띄어쓰기만" in PROMPT and "애매한 경우" in PROMPT and "띄어쓰기만" in REVIEW_PROMPT


def test_confident_looking_but_low_confidence_row_is_flagged_even_without_review_model():
    r = {**row("봄이고", False, 0.1), "confidence": 0.8}
    ok = {**row("리본", False, 0.5), "confidence": 0.99}
    first = json.dumps({"cards": [{"cardNo": 1, "responses": [r, ok]}], "unreadable": []}, ensure_ascii=False)
    http, fake = review_client([first], review_model="")
    got = json.loads(http.post("/ocr/read", content=real_jpeg(), headers=HEADERS).json()["raw_text"])["cards"][0]["responses"]
    assert got[0]["needsReview"] is True and got[1]["needsReview"] is False and fake.calls == 1


# ---- 사진 읽기 상한(행 수·시간) ----
def many_rows(n):
    return json.dumps({"cards": [{"cardNo": 1, "responses": [row(f"r{i}", True, 0.01 * i) for i in range(n)]}],
                       "unreadable": []}, ensure_ascii=False)


def test_review_rows_are_capped():
    again = {"responseText": "다시", "inquiryText": "읽음", "confidence": 0.9, "needsReview": False, "note": ""}
    fake = FakeClient(script=[many_rows(5)] + [json.dumps(again, ensure_ascii=False)] * 5)
    s = load_settings(provider="fake", backoff=0.0, prompt_version=1, ocr_review_model="rv", ocr_review_max_rows=2)
    r = TestClient(create_app(s, fake)).post("/ocr/read", content=real_jpeg(), headers=HEADERS)
    assert r.status_code == 200 and fake.calls == 3  # 1차 1번 + 다시 읽기 2번
    rows = json.loads(r.json()["raw_text"])["cards"][0]["responses"]
    assert [x["responseText"] for x in rows] == ["다시", "다시", "r2", "r3", "r4"]  # 나머지는 1차 그대로
    assert all(x["needsReview"] for x in rows[2:])


def test_first_read_over_budget_fails_fast():
    class Slow(FakeClient):
        async def read_image(self, jpeg, prompt, model=None):
            await asyncio.sleep(5)

    s = load_settings(provider="fake", backoff=0.0, prompt_version=1, ocr_budget=0.2)
    r = TestClient(create_app(s, Slow())).post("/ocr/read", content=real_jpeg(), headers=HEADERS)
    assert r.status_code == 502 and "오래 걸렸습니다" in r.json()["message"]


def test_review_over_budget_returns_first_result():
    class SlowReview(FakeClient):
        async def read_image(self, jpeg, prompt, model=None):
            if model:
                await asyncio.sleep(5)
            return await super().read_image(jpeg, prompt, model)

    s = load_settings(provider="fake", backoff=0.0, prompt_version=1, ocr_review_model="rv", ocr_budget=1.2)
    r = TestClient(create_app(s, SlowReview(script=[many_rows(2)]))).post("/ocr/read", content=real_jpeg(), headers=HEADERS)
    assert r.status_code == 200 and r.json()["model"] == "fake-ocr"  # 다시 읽은 행이 없으니 1차 결과 그대로
    assert [x["responseText"] for x in json.loads(r.json()["raw_text"])["cards"][0]["responses"]] == ["r0", "r1"]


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
    assert s.ocr_provider == "gemini" and s.ocr_model == "gemini-2.5-pro" and s.ocr_review_model == ""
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
