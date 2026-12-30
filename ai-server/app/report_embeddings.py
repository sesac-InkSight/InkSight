import math

from openai import (
    AsyncOpenAI,
    APIStatusError,
    APITimeoutError,
    APIConnectionError,
)
from openai.types import CreateEmbeddingResponse

from app.config import load_settings, key_var
from app.llm import (
    RetryableLLMError,
    FatalLLMError,
    QuotaExceededError,
    _is_quota,
)


EMBEDDING_MODEL = "text-embedding-3-small"


def create_embedding_client() -> AsyncOpenAI:
    settings = load_settings(provider="openai")

    if not settings.api_key:
        raise FatalLLMError(
            f"{key_var(settings.provider)} 환경 변수가 비어 있습니다"
        )

    return AsyncOpenAI(
        api_key=settings.api_key,
        timeout=settings.llm_timeout,
        max_retries=0,
    )


async def _request_embeddings(
    client: AsyncOpenAI,
    texts: str | list[str],
) -> CreateEmbeddingResponse:
    try:
        return await client.embeddings.create(
            model=EMBEDDING_MODEL,
            input=texts,
        )

    except APIStatusError as e:
        if _is_quota(e):
            raise QuotaExceededError(
                f"HTTP {e.status_code} 사용 한도 초과"
            ) from e

        if e.status_code == 429 or e.status_code >= 500:
            raise RetryableLLMError(
                f"HTTP {e.status_code}"
            ) from e

        raise FatalLLMError(
            f"HTTP {e.status_code}"
        ) from e

    except (APITimeoutError, APIConnectionError) as e:
        raise RetryableLLMError(
            type(e).__name__
        ) from e


def _validate_embedding_response(
    response: CreateEmbeddingResponse,
    expected_count: int,
) -> list[list[float]]:
    if len(response.data) != expected_count:
        raise ValueError(
            "임베딩 응답 개수가 요청 개수와 일치하지 않습니다."
        )

    sorted_data = sorted(
        response.data,
        key=lambda item: item.index,
    )

    actual_indices = [
        item.index for item in sorted_data
    ]

    expected_indices = list(range(expected_count))

    if actual_indices != expected_indices:
        raise ValueError(
            "임베딩 응답 인덱스가 요청 순서와 일치하지 않습니다."
        )

    return [
        item.embedding for item in sorted_data
    ]


async def embed_text(
    client: AsyncOpenAI,
    text: str,
) -> list[float]:
    if not text.strip():
        raise ValueError("임베딩할 텍스트가 비어 있습니다.")

    response = await _request_embeddings(client, text)

    vectors = _validate_embedding_response(
        response,
        expected_count=1,
    )

    return vectors[0]


async def embed_texts(
    client: AsyncOpenAI,
    texts: list[str],
) -> list[list[float]]:
    if not texts:
        return []

    for text in texts:
        if not text.strip():
            raise ValueError("임베딩할 텍스트가 비어 있습니다.")

    response = await _request_embeddings(client, texts)

    return _validate_embedding_response(
        response,
        expected_count=len(texts),
    )


def cosine_similarity(
    vector_a: list[float],
    vector_b: list[float],
) -> float:
    if not vector_a or not vector_b:
        raise ValueError("벡터가 비어 있습니다.")

    if len(vector_a) != len(vector_b):
        raise ValueError("벡터의 차원이 일치하지 않습니다.")

    # 유한하지 않은 숫자가 포함되어 있는지 확인한다.
    if not all(math.isfinite(a) for a in vector_a):
        raise ValueError("유효하지 않은 유사도입니다.")

    if not all(math.isfinite(b) for b in vector_b):
        raise ValueError("유효하지 않은 유사도입니다.")

    # 각 벡터에서 절댓값이 가장 큰 원소를 찾는다.
    scale_a = max(abs(a) for a in vector_a)
    scale_b = max(abs(b) for b in vector_b)

    if scale_a == 0 or scale_b == 0:
        raise ValueError("벡터의 크기가 0입니다.")

    # 방향을 유지하면서 벡터의 크기를 조정한다.
    scaled_a = [
        a / scale_a for a in vector_a
    ]

    scaled_b = [
        b / scale_b for b in vector_b
    ]

    # 크기를 조정한 벡터로 내적과 크기를 계산한다.
    dot_product = math.fsum(
        a * b for a, b in zip(scaled_a, scaled_b)
    )

    norm_a = math.sqrt(
        math.fsum(a * a for a in scaled_a)
    )

    norm_b = math.sqrt(
        math.fsum(b * b for b in scaled_b)
    )

    similarity = dot_product / (norm_a * norm_b)

    # 부동소수점 오차로 유사도 범위를 벗어나지 않도록 한다.
    return max(-1.0, min(1.0, similarity))