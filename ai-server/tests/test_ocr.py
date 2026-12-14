"""사진 읽기(/ocr/read) 시험. 실제 LLM을 부르지 않는다(FakeClient)."""
from fastapi.testclient import TestClient

from app.config import load_settings
from app.llm import FakeClient, FatalLLMError, OutputTooLongError, QuotaExceededError, RetryableLLMError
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
    assert s.ocr_model == "claude-haiku-5-5"  # 사진 읽기 기본 모델
