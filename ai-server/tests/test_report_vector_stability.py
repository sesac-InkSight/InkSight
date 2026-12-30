"""보고서 RAG: cosine_similarity 수치 안정성 개선 시험.

기존 시험과 겹치지 않는 것만 본다.
- test_report_embeddings_checks.py: 보통 크기 벡터의 같은 방향·크기만 다름·반대·직교, 입력 불변, 빈 벡터·차원·0벡터 거부
- test_report_retriever.py: 보통 크기 벡터의 의미 검색 정렬·top_k
여기서 추가하는 것
1. 아주 작은·아주 큰 벡터, 극소(최소 비정규수)·극대(float 최대) 유한 실수, 크기가 크게 다른 벡터
2. 같은 방향·반대·직교·45도를 극단 크기에서 확인
3. NaN·무한대 거부(어느 쪽 벡터든, 어느 위치든)
4. 결과가 항상 -1~1 (반올림으로 1을 넘던 실제 입력 포함), 상쇄 오차(fsum) 정확도, 입력 원본 보존
5. 실제 저장 벡터의 유사도·검색 순위가 이전 계산식과 같음
6. 극단 크기 벡터를 저장 함수로 저장·로딩한 뒤 retrieve_control_context 검색이 정상 크기와 같은 결과

파일 저장은 전부 tmp_path. 실제 report_knowledge 파일은 읽기만 하고, 실제 API는 부르지 않는다.
"""
import math
import random
import shutil
import sys
from copy import deepcopy

import pytest

import app.report_retriever as rr
from app.interpretation_rules import KNOWLEDGE_DIR
from app.report_embeddings import cosine_similarity
from tests.test_report_rag_rules import nested_summary

TINY = 5e-324                 # 가장 작은 양의 유한 실수(비정규수)
MIN_NORMAL = sys.float_info.min
MAX = sys.float_info.max
INV_SQRT2 = 1 / math.sqrt(2)


def naive_cosine(a, b):
    """개선 전 계산식(보통 크기에서는 정확). 실제 저장 벡터 비교 기준."""
    dot = sum(x * y for x, y in zip(a, b))
    return dot / (math.sqrt(sum(x * x for x in a)) * math.sqrt(sum(y * y for y in b)))


def both_orders(a, b):
    return cosine_similarity(a, b), cosine_similarity(b, a)


# =====================================================================
# 1·2. 극단 크기와 방향
# =====================================================================

# (a, b, 기대 유사도). 이전 계산식은 제곱합이 0으로 사라지거나(ZeroDivisionError) inf로 넘쳐(0.0) 틀렸다.
EXTREME_CASES = {
    "tiny-same": ([1e-200, 2e-200], [2e-200, 4e-200], 1.0),
    "tiny-known": ([1e-200, 2e-200], [3e-200, 4e-200], 11 / (math.sqrt(5) * 5)),
    "tiny-opposite": ([1e-200, -2e-200, 3e-200], [-1e-200, 2e-200, -3e-200], -1.0),
    "tiny-orthogonal": ([1e-200, 0.0], [0.0, 1e-200], 0.0),
    "tiny-45": ([1e-200, 0.0], [1e-200, 1e-200], INV_SQRT2),
    "huge-same": ([1e200, 2e200], [2e200, 4e200], 1.0),
    "huge-known": ([1e200, 2e200], [3e200, 4e200], 11 / (math.sqrt(5) * 5)),
    "huge-opposite": ([1e200, -2e200, 3e200], [-1e200, 2e200, -3e200], -1.0),
    "huge-orthogonal": ([1e200, 0.0], [0.0, 1e200], 0.0),
    "huge-45": ([1e200, 0.0], [1e200, 1e200], INV_SQRT2),
    "subnormal-same": ([TINY, TINY], [TINY, TINY], 1.0),
    "subnormal-45": ([TINY, 0.0], [TINY, TINY], INV_SQRT2),
    "subnormal-opposite": ([TINY, 0.0], [-TINY, 0.0], -1.0),
    "min-normal-45": ([MIN_NORMAL, 0.0], [MIN_NORMAL, MIN_NORMAL], INV_SQRT2),
    "max-same": ([MAX, MAX], [MAX, MAX], 1.0),
    "max-opposite": ([MAX, -MAX], [-MAX, MAX], -1.0),
    "max-orthogonal": ([MAX, MAX], [MAX, -MAX], 0.0),
    "max-45": ([MAX, 0.0], [MAX, MAX], INV_SQRT2),
    "max-with-subnormal": ([MAX, TINY], [1.0, 0.0], 1.0),           # 한 벡터 안에 최대·최소가 섞임
    # 크기가 크게 다른 두 벡터: 방향만으로 결정된다
    "mixed-same": ([1e-300, 2e-300], [1e300, 2e300], 1.0),
    "mixed-opposite": ([1e-300, 2e-300], [-1e300, -2e300], -1.0),
    "mixed-orthogonal": ([1e-300, 0.0], [0.0, 1e300], 0.0),
    "mixed-45": ([TINY, 0.0], [MAX, MAX], INV_SQRT2),
    "mixed-known": ([1e-300, 2e-300], [3e300, 4e300], 11 / (math.sqrt(5) * 5)),
    "mixed-1-vs-max": ([1.0, 0.0, 0.0], [MAX, MAX, 0.0], INV_SQRT2),
}


@pytest.mark.parametrize("name", list(EXTREME_CASES))
def test_extreme_magnitudes_give_direction_only_similarity(name):
    a, b, expected = EXTREME_CASES[name]
    a_before, b_before = list(a), list(b)
    for got in both_orders(a, b):
        assert type(got) is float and math.isfinite(got)
        assert -1.0 <= got <= 1.0
        assert got == pytest.approx(expected, abs=1e-12)
    # 입력 원본 보존(크기 조정은 복사본에서만)
    assert a == a_before and b == b_before


@pytest.mark.parametrize("exponent", [-1000, -500, -100, 0, 100, 500, 1000])
def test_power_of_two_scaling_gives_bit_identical_similarity(exponent):
    """2의 거듭제곱 배율은 크기 조정이 정확하므로 결과가 비트 단위로 같아야 한다(정상 크기 기준값과 비교)."""
    rng = random.Random(20261219)
    a = [rng.uniform(-1, 1) for _ in range(64)]
    b = [rng.uniform(-1, 1) for _ in range(64)]
    base = cosine_similarity(a, b)
    factor = 2.0 ** exponent
    sa, sb = [x * factor for x in a], [x * factor for x in b]
    assert cosine_similarity(sa, sb) == base
    assert cosine_similarity(sa, b) == base and cosine_similarity(a, sb) == base


# =====================================================================
# 3. NaN·무한대 거부
# =====================================================================

BAD = {"nan": math.nan, "inf": math.inf, "-inf": -math.inf}


@pytest.mark.parametrize("bad", list(BAD))
@pytest.mark.parametrize("position", [0, 1, 2])
@pytest.mark.parametrize("side", ["a", "b", "both"])
def test_non_finite_elements_rejected(bad, position, side):
    """이전 계산식은 NaN을 그대로 돌려주었고, 크기 조정만 넣으면 NaN이 1.0으로 바뀌어 조용히 틀린다 → 반드시 거부."""
    good = [1.0, 2.0, 3.0]
    broken = list(good)
    broken[position] = BAD[bad]
    a = broken if side in ("a", "both") else good
    b = broken if side in ("b", "both") else good
    a_before, b_before = list(a), list(b)
    with pytest.raises(ValueError, match="유효하지 않은 유사도"):
        cosine_similarity(a, b)
    # 거부해도 입력을 바꾸지 않는다(NaN은 == 비교가 안 되므로 repr로 비교)
    assert repr(a) == repr(a_before) and repr(b) == repr(b_before)


def test_non_finite_rejected_before_zero_check():
    """0벡터와 NaN이 함께 있어도 NaN 쪽 오류가 먼저다(크기 0으로 잘못 안내하지 않는다)."""
    with pytest.raises(ValueError, match="유효하지 않은 유사도"):
        cosine_similarity([0.0, 0.0], [math.nan, 0.0])
    with pytest.raises(ValueError, match="유효하지 않은 유사도"):
        cosine_similarity([math.inf, 0.0], [0.0, 0.0])


# =====================================================================
# 4. 범위·정확도
# =====================================================================

# 스케일링 + fsum만으로는 반올림 때문에 ±1.0000000000000002가 나오는 실제 입력(같은 방향/반대 방향).
ROUNDING_CASES = [
    ([0.13840774964442448, 0.604530122336367], 2.6251833548202748, 1.0),
    ([0.5219248898251512, -0.05550951284776673, -0.24076955335254446, -0.5800903872570458], -0.3806400175678625, -1.0),
    ([-0.13446586418989326, 0.524560164915884, -0.9957878932977786, -0.10922561189039715], 5.952419006512908, 1.0),
]


@pytest.mark.parametrize("a, factor, expected", ROUNDING_CASES, ids=["same-2d", "opposite-4d", "same-4d"])
def test_rounding_overshoot_is_clamped_to_exact_bound(a, factor, expected):
    b = [x * factor for x in a]
    for got in both_orders(a, b):
        assert got == expected  # 1.0000000000000002가 아니라 정확히 ±1.0


def test_random_vectors_stay_in_range():
    rng = random.Random(7)
    for _ in range(2000):
        n = rng.randint(1, 12)
        exp_a, exp_b = rng.choice([-1000, -300, 0, 300, 1000]), rng.choice([-1000, -300, 0, 300, 1000])
        a = [rng.uniform(-1, 1) * 2.0 ** exp_a for _ in range(n)]
        b = [rng.uniform(-1, 1) * 2.0 ** exp_b for _ in range(n)]
        if not any(a) or not any(b):
            continue
        got = cosine_similarity(a, b)
        assert -1.0 <= got <= 1.0
        # 같은 벡터·부호 반대 벡터는 경계값 바로 안쪽(넘지 않음)
        assert 1.0 - 1e-15 <= cosine_similarity(a, a) <= 1.0
        assert -1.0 <= cosine_similarity(a, [-x for x in a]) <= -1.0 + 1e-15


@pytest.mark.parametrize("b, dot", [
    # 1 + 1e-16 - 1: 단순 누적 합이면 0.0 (Python 3.12 미만 sum)
    ([1.0, 1e-16, -1.0], 1e-16),
    # 보정 합(Python 3.12 이상 sum, Neumaier)도 보정 항끼리 상쇄되며 2**-130을 잃어 0.0이 되는 입력
    ([1.0, 2.0 ** -60, -1.0, -(2.0 ** -60), 2.0 ** -130], 2.0 ** -130),
], ids=["simple-cancel", "compensated-cancel"])
def test_cancellation_is_exact_with_fsum(b, dot):
    """큰 항이 서로 상쇄되고 아주 작은 항만 남는 내적: 정확한 합(fsum)만 0이 아닌 값을 남긴다."""
    a = [1.0] * len(b)
    expected = dot / (math.sqrt(len(a)) * math.sqrt(math.fsum(x * x for x in b)))
    got = cosine_similarity(a, b)
    assert got > 0.0
    assert got == pytest.approx(expected, rel=1e-12)


# =====================================================================
# 5. 실제 저장 벡터: 유사도·순위 유지
# =====================================================================

def real_data():
    k = rr.load_control_context()
    vectors = rr.load_context_vectors(k, KNOWLEDGE_DIR / "control_vectors.json")
    query = rr.load_query_vector(rr.build_control_query_text(), KNOWLEDGE_DIR / "control_query_vector.json")
    return k, vectors, query


def test_real_vectors_similarity_and_ranking_unchanged():
    k, vectors, query = real_data()
    v_before, q_before = deepcopy(vectors), list(query)
    reference = {kid: naive_cosine(query, v) for kid, v in vectors.items()}
    for kid, v in vectors.items():
        assert cosine_similarity(query, v) == pytest.approx(reference[kid], abs=1e-12)
    ranked = rr.retrieve_semantic_context(query, k, vectors, top_k=len(vectors))
    assert [r["knowledge_id"] for r in ranked] == sorted(reference, key=reference.get, reverse=True)
    for r in ranked:
        assert r["similarity"] == pytest.approx(reference[r["knowledge_id"]], abs=1e-12)
    # 이전 계산식 기준으로도 유사도 간격이 1e-12보다 훨씬 커서 순위가 오차로 뒤집힐 수 없다
    sims = sorted(reference.values())
    assert min(b - a for a, b in zip(sims, sims[1:])) > 1e-6
    assert vectors == v_before and query == q_before


# =====================================================================
# 6. 극단 크기 벡터 저장·로딩 후 실제 검색 흐름
# =====================================================================

def scaled(vector, factor):
    return [x * factor for x in vector]


@pytest.fixture
def knowledge_copy(tmp_path, monkeypatch):
    """실제 전문 지식 파일만 tmp로 복사하고 retrieve_control_context가 그 폴더를 보게 한다."""
    shutil.copyfile(KNOWLEDGE_DIR / "control_context.json", tmp_path / "control_context.json")
    monkeypatch.setattr(rr, "KNOWLEDGE_DIR", tmp_path)
    return tmp_path


# (질의 배율, 항목별 배율). 2의 거듭제곱이라 크기 조정 결과가 정확해 유사도가 비트 단위로 같아야 한다.
SCALE_CASES = {
    "all-tiny": (2.0 ** -1000, [2.0 ** -1000] * 3),
    "all-huge": (2.0 ** 1000, [2.0 ** 1000] * 3),
    "tiny-query-huge-entries": (2.0 ** -1000, [2.0 ** 1000] * 3),
    "huge-query-tiny-entries": (2.0 ** 1000, [2.0 ** -1000] * 3),
    "entries-differ": (1.0, [2.0 ** -1000, 2.0 ** 1000, 1.0]),
}


@pytest.mark.parametrize("name", list(SCALE_CASES))
def test_extreme_vectors_saved_loaded_and_searched(knowledge_copy, name):
    k, vectors, query = real_data()
    summary = nested_summary()
    expected = rr.merge_context_results(
        rr.retrieve_required_context(summary, k),
        rr.retrieve_semantic_context(query, k, vectors),
    )
    q_factor, entry_factors = SCALE_CASES[name]
    ids = sorted(vectors)
    extreme = {kid: scaled(vectors[kid], f) for kid, f in zip(ids, entry_factors)}
    extreme_query = scaled(query, q_factor)
    # 배율을 곱해도 0으로 사라지거나 넘친 원소가 없다(정확한 2의 거듭제곱 배율)
    for original, big in [*((vectors[kid], extreme[kid]) for kid in ids), (query, extreme_query)]:
        assert all(math.isfinite(y) and (y != 0) == (x != 0) for x, y in zip(original, big))

    rr.save_context_vectors(k, extreme, knowledge_copy / "control_vectors.json")
    rr.save_query_vector(rr.build_control_query_text(), extreme_query, knowledge_copy / "control_query_vector.json")
    assert rr.load_context_vectors(k, knowledge_copy / "control_vectors.json") == extreme
    assert rr.load_query_vector(rr.build_control_query_text(), knowledge_copy / "control_query_vector.json") == extreme_query

    got = rr.retrieve_control_context(summary)
    assert got == expected  # 순서·유사도·검색 방식·근거까지 정상 크기 벡터와 동일


@pytest.mark.parametrize("factor", [1e-200, 1e200], ids=["1e-200", "1e200"])
def test_non_power_of_two_extreme_vectors_keep_ranking(knowledge_copy, factor):
    """2의 거듭제곱이 아닌 배율은 반올림 차이만 허용(1e-12), 순위·검색 방식은 같아야 한다."""
    k, vectors, query = real_data()
    summary = nested_summary()
    expected = rr.merge_context_results(
        rr.retrieve_required_context(summary, k),
        rr.retrieve_semantic_context(query, k, vectors),
    )
    rr.save_context_vectors(k, {kid: scaled(v, factor) for kid, v in vectors.items()},
                            knowledge_copy / "control_vectors.json")
    rr.save_query_vector(rr.build_control_query_text(), scaled(query, factor),
                         knowledge_copy / "control_query_vector.json")
    got = rr.retrieve_control_context(summary)
    assert [g["knowledge_id"] for g in got] == [e["knowledge_id"] for e in expected]
    assert [g["retrieval_method"] for g in got] == [e["retrieval_method"] for e in expected]
    for g, e in zip(got, expected):
        if "similarity" in e:
            assert g["similarity"] == pytest.approx(e["similarity"], abs=1e-12)
