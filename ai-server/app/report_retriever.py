"""로르샤흐 보고서 생성을 위한 전문 지식 검색 모듈."""

import hashlib
import json
import logging
import math
import os
import tempfile
from pathlib import Path
from typing import Any

from openai import AsyncOpenAI

from app.report_embeddings import (
    EMBEDDING_MODEL,
    embed_texts,
    cosine_similarity,
)

from app.interpretation_rules import (
    KNOWLEDGE_DIR,
    get_indicator_value,
)


log = logging.getLogger("inksight.report")

EMBEDDING_DIMENSION = 1536


def load_context_knowledge(
    file_path: Path,
) -> dict[str, Any]:
    """JSON 전문 지식 파일을 불러오고 기본 구조를 검증한다."""

    with file_path.open("r", encoding="utf-8") as file:
        knowledge = json.load(file)

    if not isinstance(knowledge, dict):
        raise ValueError("전문 지식은 JSON 객체여야 합니다.")

    if knowledge.get("schema_version") != "1.0":
        raise ValueError("지원하지 않는 전문 지식 버전입니다.")

    if knowledge.get("knowledge_type") != "interpretation_context":
        raise ValueError("지원하지 않는 전문 지식 유형입니다.")

    entries = knowledge.get("entries")

    if not isinstance(entries, list) or not entries:
        raise ValueError("전문 지식 항목이 존재하지 않습니다.")

    knowledge_ids = set()

    for entry in entries:
        if not isinstance(entry, dict):
            raise ValueError("전문 지식 항목은 JSON 객체여야 합니다.")

        knowledge_id = entry.get("knowledge_id")

        if not isinstance(knowledge_id, str) or not knowledge_id.strip():
            raise ValueError("유효하지 않은 전문 지식 ID입니다.")

        if knowledge_id in knowledge_ids:
            raise ValueError(f"중복된 전문 지식 ID: {knowledge_id}")

        knowledge_ids.add(knowledge_id)

    return knowledge


def load_control_context() -> dict[str, Any]:
    """통제와 스트레스 내성 영역의 전문 지식을 불러온다."""

    return load_context_knowledge(
        KNOWLEDGE_DIR / "control_context.json"
    )


def retrieve_required_context(
    summary: dict[str, Any],
    knowledge: dict[str, Any],
) -> list[dict[str, Any]]:
    """필수 전문 지식과 실제 요약표의 근거 지표를 연결한다."""

    retrieved = []

    for entry in knowledge["entries"]:
        evidence = {}
        unavailable = []

        for path in entry["related_paths"]:
            value = get_indicator_value(summary, path)

            if value is None:
                unavailable.append(path)
            else:
                evidence[path] = value

        retrieved.append({
            **entry,
            "evidence": evidence,
            "unavailable_indicators": unavailable,
            "retrieval_method": "required_context",
        })

    return sorted(
        retrieved,
        key=lambda item: item["step"],
    )


def build_embedding_text(
    entry: dict[str, Any],
) -> str:
    """전문 지식 항목을 임베딩용 문자열로 변환한다."""

    parts = [
        f"지표: {entry['indicator']}",
        "관련 지표: " + ", ".join(entry["related_paths"]),
        f"설명: {entry['description']}",
        "보고서 작성 지침:",
        *entry["report_guidance"],
        "해석 시 주의사항:",
        *entry["limitations"],
    ]

    return "\n".join(parts)


async def build_context_vectors(
    client: AsyncOpenAI,
    knowledge: dict[str, Any],
) -> dict[str, list[float]]:
    """전문 지식 항목별 임베딩 벡터를 생성한다."""

    entries = knowledge["entries"]

    texts = [
        build_embedding_text(entry)
        for entry in entries
    ]

    vectors = await embed_texts(client, texts)

    if len(entries) != len(vectors):
        raise ValueError("전문 지식과 벡터의 개수가 일치하지 않습니다.")

    return {
        entry["knowledge_id"]: vector
        for entry, vector in zip(entries, vectors)
    }


def calculate_source_hash(
    knowledge: dict[str, Any],
) -> str:
    """전문 지식의 변경 여부를 확인하기 위한 해시값을 생성한다."""

    content = json.dumps(
        knowledge,
        ensure_ascii=False,
        sort_keys=True,
    )

    return hashlib.sha256(
        content.encode("utf-8")
    ).hexdigest()


def _validate_vector(
    vector: Any,
    *,
    dimension_error: str,
) -> None:
    """임베딩 벡터의 차원과 원소의 유효성을 검증한다."""

    if (
        not isinstance(vector, list)
        or len(vector) != EMBEDDING_DIMENSION
    ):
        raise ValueError(dimension_error)

    for value in vector:
        if isinstance(value, bool) or not isinstance(value, (int, float)):
            raise ValueError("벡터 원소는 숫자여야 합니다.")

        try:
            finite = math.isfinite(value)
        except OverflowError:
            finite = False

        if not finite:
            raise ValueError("벡터 원소는 유한한 숫자여야 합니다.")

    if all(value == 0 for value in vector):
        raise ValueError("벡터의 크기가 0입니다.")


def _validate_context_vectors(
    knowledge: dict[str, Any],
    vectors: Any,
) -> None:
    """전문 지식 ID와 벡터 데이터의 유효성을 검증한다."""

    if not isinstance(vectors, dict):
        raise ValueError("유효하지 않은 벡터 데이터입니다.")

    expected_ids = {
        entry["knowledge_id"]
        for entry in knowledge["entries"]
    }

    if set(vectors) != expected_ids:
        raise ValueError("전문 지식 ID와 벡터 ID가 일치하지 않습니다.")

    for vector in vectors.values():
        _validate_vector(
            vector,
            dimension_error="유효하지 않은 벡터 차원입니다.",
        )


def _write_json_atomically(
    data: dict[str, Any],
    file_path: Path,
) -> None:
    """임시 파일에 JSON을 저장한 후 대상 파일을 안전하게 교체한다."""

    temp_path = None

    try:
        # 대상 파일과 같은 디렉터리에 임시 파일을 생성한다.
        with tempfile.NamedTemporaryFile(
            mode="w",
            encoding="utf-8",
            dir=file_path.parent,
            prefix=f".{file_path.name}.",
            suffix=".tmp",
            delete=False,
        ) as file:
            temp_path = Path(file.name)

            json.dump(
                data,
                file,
                ensure_ascii=False,
                indent=2,
                allow_nan=False,
            )

            # 버퍼의 데이터를 운영체제로 전달한다.
            file.flush()

            # 파일 데이터를 저장 장치에 동기화하도록 요청한다.
            os.fsync(file.fileno())

        # 임시 파일을 닫은 후 대상 파일을 교체한다.
        os.replace(temp_path, file_path)

    finally:
        # 저장 또는 교체 실패 시 남은 임시 파일을 제거한다.
        if temp_path is not None:
            temp_path.unlink(missing_ok=True)


def save_context_vectors(
    knowledge: dict[str, Any],
    vectors: dict[str, list[float]],
    file_path: Path,
) -> None:
    """전문 지식 벡터를 검증하고 JSON 파일로 저장한다."""

    _validate_context_vectors(
        knowledge,
        vectors,
    )

    data = {
        "schema_version": "1.0",
        "embedding_model": EMBEDDING_MODEL,
        "dimension": EMBEDDING_DIMENSION,
        "source_hash": calculate_source_hash(knowledge),
        "vectors": vectors,
    }

    _write_json_atomically(
        data,
        file_path,
    )


def load_context_vectors(
    knowledge: dict[str, Any],
    file_path: Path,
) -> dict[str, list[float]]:
    """저장된 전문 지식 벡터를 불러오고 기본 정보를 검증한다."""

    with file_path.open("r", encoding="utf-8") as file:
        data = json.load(file)

    if not isinstance(data, dict):
        raise ValueError("벡터 데이터는 JSON 객체여야 합니다.")

    if data.get("schema_version") != "1.0":
        raise ValueError("지원하지 않는 벡터 스키마 버전입니다.")

    if data.get("embedding_model") != EMBEDDING_MODEL:
        raise ValueError("임베딩 모델이 일치하지 않습니다.")

    if data.get("dimension") != EMBEDDING_DIMENSION:
        raise ValueError("벡터 차원 정보가 일치하지 않습니다.")

    if data.get("source_hash") != calculate_source_hash(knowledge):
        raise ValueError("전문 지식이 변경되어 벡터 재생성이 필요합니다.")

    vectors = data.get("vectors")

    _validate_context_vectors(
        knowledge,
        vectors,
    )

    return vectors


def build_query_text(
    domain: str,
    topics: list[str],
) -> str:
    """전문 지식 검색에 사용할 문자열을 생성한다."""

    if not domain.strip():
        raise ValueError("해석 영역이 비어 있습니다.")

    if not topics:
        raise ValueError("검색 주제가 비어 있습니다.")

    for topic in topics:
        if not topic.strip():
            raise ValueError("검색 주제가 비어 있습니다.")

    parts = [
        f"해석 영역: {domain.strip()}",
        "검색 주제: " + ", ".join(
            topic.strip() for topic in topics
        ),
    ]

    return "\n".join(parts)


def build_control_query_text() -> str:
    """통제와 스트레스 내성 영역의 고정 검색 문장을 생성한다."""

    return build_query_text(
        domain="통제와 스트레스 내성",
        topics=[
            "스트레스 대처 자원",
            "대처 방식",
            "반응의 복잡성",
        ],
    )


def save_query_vector(
    query_text: str,
    vector: list[float],
    file_path: Path,
) -> None:
    """검색 쿼리와 임베딩 벡터를 JSON 파일로 저장한다."""

    if not query_text.strip():
        raise ValueError("검색 문장이 비어 있습니다.")

    _validate_vector(
        vector,
        dimension_error="유효하지 않은 검색 벡터 차원입니다.",
    )

    data = {
        "schema_version": "1.0",
        "embedding_model": EMBEDDING_MODEL,
        "dimension": EMBEDDING_DIMENSION,
        "query_text": query_text,
        "vector": vector,
    }

    _write_json_atomically(
        data,
        file_path,
    )


def load_query_vector(
    query_text: str,
    file_path: Path,
) -> list[float]:
    """저장된 검색 쿼리 벡터를 불러오고 유효성을 검증한다."""

    if not query_text.strip():
        raise ValueError("검색 문장이 비어 있습니다.")

    with file_path.open("r", encoding="utf-8") as file:
        data = json.load(file)

    if not isinstance(data, dict):
        raise ValueError("검색 벡터 데이터는 JSON 객체여야 합니다.")

    if data.get("schema_version") != "1.0":
        raise ValueError("지원하지 않는 검색 벡터 스키마 버전입니다.")

    if data.get("embedding_model") != EMBEDDING_MODEL:
        raise ValueError("임베딩 모델이 일치하지 않습니다.")

    if data.get("dimension") != EMBEDDING_DIMENSION:
        raise ValueError("검색 벡터 차원 정보가 일치하지 않습니다.")

    if data.get("query_text") != query_text:
        raise ValueError("검색 문장이 변경되어 벡터 재생성이 필요합니다.")

    vector = data.get("vector")

    _validate_vector(
        vector,
        dimension_error="유효하지 않은 검색 벡터 차원입니다.",
    )

    return vector


def retrieve_semantic_context(
    query_vector: list[float],
    knowledge: dict[str, Any],
    vectors: dict[str, list[float]],
    top_k: int = 3,
) -> list[dict[str, Any]]:
    """코사인 유사도를 기준으로 관련 전문 지식을 검색한다."""

    if type(top_k) is not int or top_k <= 0:
        raise ValueError("top_k는 양의 정수여야 합니다.")

    expected_ids = {
        entry["knowledge_id"]
        for entry in knowledge["entries"]
    }

    if set(vectors) != expected_ids:
        raise ValueError("전문 지식 ID와 벡터 ID가 일치하지 않습니다.")

    retrieved = []

    for entry in knowledge["entries"]:
        knowledge_id = entry["knowledge_id"]

        similarity = cosine_similarity(
            query_vector,
            vectors[knowledge_id],
        )

        if not math.isfinite(similarity):
            raise ValueError("유효하지 않은 유사도입니다.")

        retrieved.append({
            **entry,
            "similarity": similarity,
            "retrieval_method": "semantic_context",
        })

    ranked = sorted(
        retrieved,
        key=lambda item: item["similarity"],
        reverse=True,
    )

    return ranked[:top_k]


def merge_context_results(
    required_results: list[dict[str, Any]],
    semantic_results: list[dict[str, Any]],
) -> list[dict[str, Any]]:
    """필수 검색과 의미 기반 검색 결과를 중복 없이 결합한다."""

    merged = {}

    for item in required_results:
        knowledge_id = item["knowledge_id"]
        merged[knowledge_id] = dict(item)

    # 필수 검색 결과에 포함된 ID를 별도로 보관한다.
    required_ids = set(merged)

    # 이미 처리한 의미 기반 검색 결과의 ID를 기록한다.
    processed_semantic_ids = set()

    for item in semantic_results:
        knowledge_id = item["knowledge_id"]

        # 의미 기반 검색 결과가 중복되면 첫 번째 결과를 유지한다.
        if knowledge_id in processed_semantic_ids:
            continue

        processed_semantic_ids.add(knowledge_id)

        # 두 검색에 모두 포함된 경우에만 하이브리드로 표시한다.
        if knowledge_id in required_ids:
            merged[knowledge_id]["similarity"] = item["similarity"]
            merged[knowledge_id]["retrieval_method"] = "hybrid_context"
        else:
            merged[knowledge_id] = dict(item)

    return sorted(
        merged.values(),
        key=lambda item: item["step"],
    )


def retrieve_control_context(
    summary: dict[str, Any],
    top_k: int = 3,
) -> list[dict[str, Any]]:
    """저장된 벡터를 사용하여 통제와 스트레스 내성 영역의 전문 지식을 통합 검색한다."""

    knowledge = load_control_context()

    required_results = retrieve_required_context(
        summary,
        knowledge,
    )

    # 필수 검색이 모든 지식을 돌려주므로, 벡터가 없거나 지식 파일과 안 맞으면 의미 검색 없이 만든다.
    try:
        vectors = load_context_vectors(
            knowledge,
            KNOWLEDGE_DIR / "control_vectors.json",
        )

        query_text = build_control_query_text()

        query_vector = load_query_vector(
            query_text,
            KNOWLEDGE_DIR / "control_query_vector.json",
        )

        semantic_results = retrieve_semantic_context(
            query_vector,
            knowledge,
            vectors,
            top_k,
        )
    except (OSError, ValueError) as e:
        log.warning("전문 지식 의미 검색을 건너뜀: %s", type(e).__name__)
        return required_results

    return merge_context_results(
        required_results,
        semantic_results,
    )
