"""보고서 RAG: 임베딩 모듈(app/report_embeddings.py) 보완 시험.

tests/test_report_embeddings.py(22개)는 정상 요청·빈 입력·index 순서 재정렬만 본다.
여기서는 그 파일이 보지 않는 것만 확인한다(중복 없음).

1. 응답 검증(_validate_embedding_response): 개수 누락·초과, 잘못된 index, 중복·범위 밖·음수 index
   → ValueError, 요청은 정확히 1번(재요청 없음), 잘못된 벡터를 일부라도 돌려주지 않음
2. 코사인 유사도: 값 계산, 빈 벡터·차원 불일치·0벡터
3. API 예외 분류: 한도 초과 / 재시도 가능(429·5xx·시간 초과·연결) / 재시도 불가(4xx)
4. API 키 누락 처리(create_embedding_client)

실제 OpenAI는 부르지 않는다(가짜 embeddings.create, SDK 응답 자료형만 사용).
"""
import asyncio
import math
from types import SimpleNamespace
from unittest.mock import AsyncMock

import httpx
import openai
import pytest
from openai.types import CreateEmbeddingResponse, Embedding
from openai.types.create_embedding_response import Usage

from app.llm import FatalLLMError, QuotaExceededError, RetryableLLMError
from app.report_embeddings import (
    EMBEDDING_MODEL,
    _validate_embedding_response,
    cosine_similarity,
    create_embedding_client,
    embed_text,
    embed_texts,
)

COUNT_MSG = "응답 개수가 요청 개수와 일치하지 않습니다"
INDEX_MSG = "응답 인덱스가 요청 순서와 일치하지 않습니다"


def vec(seed: int) -> list[float]:
    return [float(seed), seed + 0.25, -float(seed)]


def response_with_indices(indices: list[int]) -> CreateEmbeddingResponse:
    """index 목록을 그대로 담은 SDK 응답(벡터는 index별로 구분된다)."""
    return CreateEmbeddingResponse(
        data=[Embedding(embedding=vec(i), index=i, object="embedding") for i in indices],
        model=EMBEDDING_MODEL,
        object="list",
        usage=Usage(prompt_tokens=1, total_tokens=1),
    )


def fake_client(result=None, error=None) -> SimpleNamespace:
    create = AsyncMock(side_effect=error) if error is not None else AsyncMock(return_value=result)
    return SimpleNamespace(embeddings=SimpleNamespace(create=create))


# ---- 1. 응답 검증 ----

@pytest.mark.parametrize("indices, message", [
    ([], COUNT_MSG),           # 누락
    ([0, 1], COUNT_MSG),       # 초과
    ([0, 0], COUNT_MSG),       # 초과(같은 index 중복)
    ([1], INDEX_MSG),          # 개수는 맞지만 index가 0이 아님
    ([-1], INDEX_MSG),         # 음수
    ([5], INDEX_MSG),          # 범위 밖
], ids=["missing", "extra", "extra-dup", "wrong-index-1", "negative", "out-of-range"])
def test_embed_text_rejects_bad_single_response(indices, message):
    client = fake_client(response_with_indices(indices))
    with pytest.raises(ValueError, match=message):
        asyncio.run(embed_text(client, "검색 문장"))
    assert client.embeddings.create.await_count == 1  # 응답이 이상해도 다시 요청하지 않는다


TEXTS3 = ["영", "일", "이"]


@pytest.mark.parametrize("indices, message", [
    ([0, 1], COUNT_MSG),             # 누락(마지막)
    ([1, 2], COUNT_MSG),             # 누락(처음)
    ([], COUNT_MSG),                 # 전부 누락
    ([0, 1, 2, 3], COUNT_MSG),       # 초과
    ([0, 1, 2, 2], COUNT_MSG),       # 초과(중복)
    ([0, 0, 2], INDEX_MSG),          # 개수는 같고 중복 index
    ([2, 1, 1], INDEX_MSG),          # 순서 섞인 중복
    ([0, 1, 3], INDEX_MSG),          # 범위 밖
    ([1, 2, 3], INDEX_MSG),          # 1부터 시작(한 칸 밀림)
    ([-1, 0, 1], INDEX_MSG),         # 음수
    ([0, 1, -2], INDEX_MSG),         # 음수(마지막)
], ids=["missing-last", "missing-first", "missing-all", "extra", "extra-dup", "dup",
        "dup-shuffled", "out-of-range", "shifted", "negative", "negative-last"])
def test_embed_texts_rejects_bad_batch_response(indices, message):
    client = fake_client(response_with_indices(indices))
    with pytest.raises(ValueError, match=message):
        asyncio.run(embed_texts(client, list(TEXTS3)))
    assert client.embeddings.create.await_count == 1


@pytest.mark.parametrize("expected_count, indices", [
    (1, [0]),
    (3, [2, 0, 1]),
    (4, [3, 2, 1, 0]),
])
def test_validate_accepts_exact_index_set_and_sorts(expected_count, indices):
    """정상 응답: 검증 함수가 index 순서로 정렬해 벡터만 돌려준다(원래 응답 객체는 바꾸지 않는다)."""
    resp = response_with_indices(indices)
    before = [item.index for item in resp.data]
    assert _validate_embedding_response(resp, expected_count) == [vec(i) for i in range(expected_count)]
    assert [item.index for item in resp.data] == before


def test_validate_zero_expected_with_empty_response_is_empty():
    assert _validate_embedding_response(response_with_indices([]), 0) == []


# ---- 2. 코사인 유사도 ----

@pytest.mark.parametrize("a, b, expected", [
    ([1.0, 0.0], [1.0, 0.0], 1.0),
    ([1.0, 2.0, 3.0], [2.0, 4.0, 6.0], 1.0),          # 크기만 다르면 1
    ([1.0, 0.0], [-1.0, 0.0], -1.0),
    ([1.0, 0.0], [0.0, 1.0], 0.0),
    ([1.0, 2.0], [3.0, 4.0], 11 / (math.sqrt(5) * 5)),
    ([1, 1], [1, 0], 1 / math.sqrt(2)),               # 정수도 계산
    ([0.0, -3.0, 4.0], [0.0, 3.0, -4.0], -1.0),
], ids=["same", "scaled", "opposite", "orthogonal", "known", "int", "opposite-3d"])
def test_cosine_similarity_values(a, b, expected):
    assert cosine_similarity(a, b) == pytest.approx(expected, abs=1e-12)
    assert cosine_similarity(b, a) == pytest.approx(expected, abs=1e-12)


def test_cosine_similarity_does_not_modify_inputs():
    a, b = [1.0, 2.0], [3.0, 4.0]
    cosine_similarity(a, b)
    assert (a, b) == ([1.0, 2.0], [3.0, 4.0])


@pytest.mark.parametrize("a, b, message", [
    ([], [1.0], "비어 있습니다"),
    ([1.0], [], "비어 있습니다"),
    ([], [], "비어 있습니다"),
    ([1.0, 2.0], [1.0, 2.0, 3.0], "차원이 일치하지 않습니다"),
    ([1.0], [1.0, 0.0], "차원이 일치하지 않습니다"),
    ([0.0, 0.0], [1.0, 2.0], "크기가 0"),
    ([1.0, 2.0], [0.0, 0.0], "크기가 0"),
    ([0, 0, 0], [0, 0, 0], "크기가 0"),
], ids=["empty-a", "empty-b", "both-empty", "dim-2-3", "dim-1-2", "zero-a", "zero-b", "zero-both"])
def test_cosine_similarity_rejects_invalid_vectors(a, b, message):
    with pytest.raises(ValueError, match=message):
        cosine_similarity(a, b)


# ---- 3. API 예외 분류 ----

REQ = httpx.Request("POST", "https://invalid.local/v1/embeddings")


def status_error(status: int, body=None) -> openai.APIStatusError:
    return openai.APIStatusError("api error", response=httpx.Response(status, request=REQ), body=body)


QUOTA_BODY = {"error": {"code": "insufficient_quota", "type": "insufficient_quota",
                        "message": "You exceeded your current quota"}}

API_ERRORS = [
    (status_error(429, QUOTA_BODY), QuotaExceededError, "HTTP 429 사용 한도 초과"),
    (status_error(400, {"error": {"type": "billing_hard_limit"}}), QuotaExceededError, "HTTP 400 사용 한도 초과"),
    (status_error(429, {"error": {"code": "rate_limit_exceeded"}}), RetryableLLMError, "HTTP 429"),
    (status_error(500), RetryableLLMError, "HTTP 500"),
    (status_error(503), RetryableLLMError, "HTTP 503"),
    (openai.APITimeoutError(request=REQ), RetryableLLMError, "APITimeoutError"),
    (openai.APIConnectionError(request=REQ), RetryableLLMError, "APIConnectionError"),
    (status_error(400), FatalLLMError, "HTTP 400"),
    (status_error(401), FatalLLMError, "HTTP 401"),
    (status_error(403), FatalLLMError, "HTTP 403"),
    (status_error(404), FatalLLMError, "HTTP 404"),
    (status_error(422), FatalLLMError, "HTTP 422"),
]
API_ERROR_IDS = ["quota-429", "quota-400-billing", "rate-limit-429", "500", "503", "timeout", "connection",
                 "400", "401", "403", "404", "422"]


@pytest.mark.parametrize("call", ["single", "batch"])
@pytest.mark.parametrize("error, expected_type, message", API_ERRORS, ids=API_ERROR_IDS)
def test_api_errors_are_classified(error, expected_type, message, call):
    client = fake_client(error=error)
    coro = embed_text(client, "문장") if call == "single" else embed_texts(client, ["문장1", "문장2"])
    with pytest.raises(expected_type) as caught:
        asyncio.run(coro)
    assert type(caught.value) is expected_type  # FatalLLMError 하위(QuotaExceededError)와 구분
    assert str(caught.value) == message
    assert caught.value.__cause__ is error
    assert client.embeddings.create.await_count == 1  # 이 모듈은 재시도하지 않는다


def test_non_api_exception_is_not_wrapped():
    boom = RuntimeError("SDK 밖 오류")
    client = fake_client(error=boom)
    with pytest.raises(RuntimeError) as caught:
        asyncio.run(embed_texts(client, ["문장"]))
    assert caught.value is boom


# ---- 4. API 키 ----

KEY_VARS = ("AI_API_KEY_OPENAI", "AI_API_KEY", "AI_PROVIDER", "OPENAI_API_KEY")


@pytest.fixture
def no_keys(monkeypatch):
    for name in KEY_VARS:
        monkeypatch.delenv(name, raising=False)
    return monkeypatch


def test_missing_api_key_raises_fatal_with_variable_name(no_keys):
    with pytest.raises(FatalLLMError, match="AI_API_KEY_OPENAI 환경 변수가 비어 있습니다"):
        create_embedding_client()


@pytest.mark.parametrize("env", [
    {"AI_API_KEY_OPENAI": ""},                              # 비어 있음
    {"OPENAI_API_KEY": "sk-other"},                         # SDK 기본 변수는 쓰지 않는다
    {"AI_PROVIDER": "anthropic", "AI_API_KEY": "sk-legacy"},  # 다른 회사용 예전 키는 쓰지 않는다
], ids=["empty", "sdk-default-var", "other-provider-legacy"])
def test_unusable_key_settings_still_fatal(no_keys, env):
    for name, value in env.items():
        no_keys.setenv(name, value)
    with pytest.raises(FatalLLMError, match="AI_API_KEY_OPENAI"):
        create_embedding_client()


@pytest.mark.parametrize("env", [
    {"AI_API_KEY_OPENAI": "sk-test-embedding"},
    {"AI_PROVIDER": "openai", "AI_API_KEY": "sk-test-embedding"},
], ids=["company-var", "legacy-same-provider"])
def test_key_present_builds_client_without_sdk_retries(no_keys, env):
    for name, value in env.items():
        no_keys.setenv(name, value)
    no_keys.setenv("AI_LLM_TIMEOUT_SECONDS", "12")
    client = create_embedding_client()  # 생성만 한다(요청 없음)
    assert isinstance(client, openai.AsyncOpenAI)
    assert client.api_key == "sk-test-embedding"
    assert client.max_retries == 0
    assert client.timeout == 12.0
