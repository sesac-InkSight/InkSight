"""분당 요청 한도(429)는 1초로 안 풀린다. 더 오래 기다렸다가 다시 요청한다."""
import asyncio

import httpx
import openai
import pytest

from app import report
from app.llm import FakeClient, OpenAIClient, RetryableLLMError


@pytest.mark.parametrize("error, low, high", [
    (("HTTP 429", True), 10, 12.5),
    (("HTTP 429", True, 30.0), 30, 37.5),
    (("HTTP 429", True, 600.0), 60, 75),  # Spring 시간 제한(200초)을 넘기지 않게 60초까지만
    (("HTTP 500",), 1, 1),
])
def test_wait_before_retry(monkeypatch, error, low, high):
    waits = []

    async def sleep(seconds):
        waits.append(seconds)

    monkeypatch.setattr(report.asyncio, "sleep", sleep)
    s = report.report_settings(provider="fake", backoff=1.0)
    client = FakeClient(s, script=[RetryableLLMError(*error), "초안"])
    assert asyncio.run(report.call_llm(client, s, "s", "u")) == "초안"
    assert len(waits) == 1 and low <= waits[0] <= high


@pytest.mark.parametrize("headers, seconds", [
    ({"retry-after-ms": "1500"}, 1.5), ({"retry-after": "20"}, 20.0), ({"retry-after": "Wed"}, 0.0), ({}, 0.0),
])
def test_openai_429_carries_retry_after(headers, seconds):
    response = httpx.Response(429, headers=headers, request=httpx.Request("POST", "http://test"))

    async def create(**_):
        raise openai.RateLimitError("rate limit", response=response, body=None)

    client = OpenAIClient(report.report_settings(provider="openai", api_key="k"))
    client._client = type("C", (), {"responses": type("R", (), {"create": staticmethod(create)})})()
    with pytest.raises(RetryableLLMError) as e:
        asyncio.run(client.complete("s", "u"))
    assert e.value.rate_limited and e.value.retry_after == seconds
