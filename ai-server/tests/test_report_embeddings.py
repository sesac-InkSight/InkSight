"""보고서 RAG: 임베딩 요청 함수(app/report_embeddings.py) 시험.

실제 OpenAI는 부르지 않는다. AsyncOpenAI 대신 embeddings.create만 가진 가짜 클라이언트에
openai SDK의 실제 응답 자료형(CreateEmbeddingResponse)을 돌려주게 한다.

확인하는 것:
- 단일 텍스트(embed_text)와 복수 텍스트(embed_texts) 요청 인자·반환값
- 빈 입력: 빈 목록은 요청 없이 [], 빈 문자열·공백 문자열은 요청 없이 ValueError
- 응답 data 순서가 섞여 와도 index 기준으로 입력 순서대로 돌려준다
"""
import asyncio
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
from openai.types import CreateEmbeddingResponse, Embedding
from openai.types.create_embedding_response import Usage

from app.report_embeddings import EMBEDDING_MODEL, embed_text, embed_texts


def vector(seed: int) -> list[float]:
    """입력별로 구분되는 작은 가짜 벡터(차원은 이 함수들에서 검사하지 않는다)."""
    return [float(seed), seed + 0.5, -float(seed)]


def response(items: list[tuple[int, list[float]]]) -> CreateEmbeddingResponse:
    """(index, 벡터) 목록을 그 순서 그대로 담은 SDK 응답."""
    return CreateEmbeddingResponse(
        data=[Embedding(embedding=v, index=i, object="embedding") for i, v in items],
        model=EMBEDDING_MODEL,
        object="list",
        usage=Usage(prompt_tokens=len(items), total_tokens=len(items)),
    )


def fake_client(result) -> SimpleNamespace:
    return SimpleNamespace(embeddings=SimpleNamespace(create=AsyncMock(return_value=result)))


# ---- 1. 단일 텍스트 ----

def test_embed_text_sends_single_string_and_returns_its_vector():
    client = fake_client(response([(0, vector(7))]))
    got = asyncio.run(embed_text(client, "통제와 스트레스 내성"))
    assert got == vector(7)
    client.embeddings.create.assert_awaited_once_with(model=EMBEDDING_MODEL, input="통제와 스트레스 내성")
    assert EMBEDDING_MODEL == "text-embedding-3-small"


def test_embed_text_keeps_text_unchanged():
    # 앞뒤 공백·줄바꿈을 잘라내지 않고 그대로 보낸다(저장된 검색 문장과 같아야 한다)
    text = "  해석 영역: 통제\n검색 주제: 대처 방식\n"
    client = fake_client(response([(0, vector(1))]))
    asyncio.run(embed_text(client, text))
    assert client.embeddings.create.await_args.kwargs["input"] == text


def test_embed_texts_with_one_text():
    client = fake_client(response([(0, vector(3))]))
    assert asyncio.run(embed_texts(client, ["하나"])) == [vector(3)]
    client.embeddings.create.assert_awaited_once_with(model=EMBEDDING_MODEL, input=["하나"])


# ---- 2. 복수 텍스트 ----

def test_embed_texts_sends_all_texts_in_one_request_in_order():
    texts = ["첫째", "둘째", "셋째"]
    client = fake_client(response([(0, vector(0)), (1, vector(1)), (2, vector(2))]))
    got = asyncio.run(embed_texts(client, texts))
    assert got == [vector(0), vector(1), vector(2)]
    assert client.embeddings.create.await_count == 1
    assert client.embeddings.create.await_args.kwargs == {"model": EMBEDDING_MODEL, "input": texts}


def test_embed_texts_does_not_modify_input_list():
    texts = ["가", "나"]
    before = list(texts)
    asyncio.run(embed_texts(fake_client(response([(0, vector(0)), (1, vector(1))])), texts))
    assert texts == before


def test_embed_texts_duplicate_texts_each_get_their_own_vector():
    client = fake_client(response([(0, vector(5)), (1, vector(6))]))
    assert asyncio.run(embed_texts(client, ["같음", "같음"])) == [vector(5), vector(6)]


# ---- 3. 빈 입력 ----

def test_embed_texts_empty_list_returns_empty_without_request():
    client = fake_client(response([]))
    assert asyncio.run(embed_texts(client, [])) == []
    client.embeddings.create.assert_not_awaited()


@pytest.mark.parametrize("text", ["", " ", "\n", "\t \n", "\u3000"], ids=["empty", "space", "newline", "mixed", "ideographic-space"])
def test_embed_text_blank_raises_without_request(text):
    client = fake_client(response([(0, vector(0))]))
    with pytest.raises(ValueError, match="비어 있습니다"):
        asyncio.run(embed_text(client, text))
    client.embeddings.create.assert_not_awaited()


@pytest.mark.parametrize("texts", [
    [""],
    ["정상", ""],
    ["정상", "   ", "정상2"],
    ["\n", "정상"],
], ids=["only-empty", "last-empty", "middle-blank", "first-newline"])
def test_embed_texts_any_blank_item_raises_without_request(texts):
    client = fake_client(response([(i, vector(i)) for i in range(len(texts))]))
    with pytest.raises(ValueError, match="비어 있습니다"):
        asyncio.run(embed_texts(client, texts))
    client.embeddings.create.assert_not_awaited()


# ---- 4. 응답 인덱스 순서 보존 ----

@pytest.mark.parametrize("order", [
    [2, 0, 1],
    [1, 2, 0],
    [2, 1, 0],
    [0, 2, 1],
], ids=lambda o: "-".join(map(str, o)))
def test_embed_texts_reorders_by_response_index(order):
    texts = ["영", "일", "이"]
    client = fake_client(response([(i, vector(i)) for i in order]))
    got = asyncio.run(embed_texts(client, texts))
    # i번째 입력 텍스트에는 index == i인 벡터가 온다
    assert got == [vector(0), vector(1), vector(2)]


def test_embed_texts_reorders_many_items():
    n = 12
    shuffled = [5, 11, 0, 7, 3, 9, 1, 10, 2, 8, 4, 6]
    client = fake_client(response([(i, vector(i)) for i in shuffled]))
    got = asyncio.run(embed_texts(client, [f"문장{i}" for i in range(n)]))
    assert got == [vector(i) for i in range(n)]


def test_embed_text_uses_first_data_item():
    client = fake_client(response([(0, vector(9))]))
    assert asyncio.run(embed_text(client, "한 문장")) == vector(9)
