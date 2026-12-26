"""보고서 RAG: 통제와 스트레스 내성 해석 규칙(report_knowledge/control.json) 시험.

기존 tests/test_interpretation_rules.py는 RuleResult 생성과 호환용 evaluate_control_001(정수 인자)만 본다.
여기서는 실제 서비스가 보내는 중첩 요약표 구조(14개 영역, core.Adj D는 부호 붙은 문자열,
specialIndices.CDI.score는 정수)를 흉내 낸 가상 데이터로 JSON 규칙 판단(evaluate_control)과
보고서 생성 직전 정리(prepare_rule_results), v7 사용자 메시지 연결을 확인한다.

- 요약표 값은 모두 가상의 값이다(실제 내담자 데이터 아님).
- 규칙 파일·벡터 파일은 읽기만 한다. 임베딩 API·LLM API는 부르지 않는다.
"""
import asyncio
import json
from copy import deepcopy

import pytest
from fastapi.testclient import TestClient

import app.report_retriever as report_retriever
from app.interpretation_rules import KNOWLEDGE_DIR, evaluate_control, load_knowledge
from app.llm import FakeClient
from app.report import (
    flatten_summary,
    generate_report_draft,
    prepare_rule_results,
    report_settings,
)
from app.report_main import create_app
from app.report_prompts import load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests.report_prompt_pin import pin_legacy_report_defaults

DRAFT_URL = "/internal/reports/draft"
ADJ_D = "core.Adj D"
CDI = "specialIndices.CDI.score"
RULE_IDS = ["CONTROL_001", "CONTROL_002", "CONTROL_003", "CONTROL_004", "CONTROL_005"]
KNOWLEDGE = load_knowledge(KNOWLEDGE_DIR / "control.json")
RULES = {rule["rule_id"]: rule for rule in KNOWLEDGE["rules"]}


def nested_summary(adj_d="0", cdi=3) -> dict:
    """실제 서비스 요약표와 같은 14개 영역 중첩 구조의 가상 데이터."""
    return {
        "location": {"Zf": 9, "ZSum": "27.5", "ZEst": "27.5", "W": 6, "D": 8, "Dd": 1, "S": 2,
                     "W:D:Dd": "6:8:1", "W:M": "6:3", "Zd": "0.0"},
        "fq": {"FQx": {"+": 0, "o": 9, "u": 4, "-": 2, "none": 0}, "MQual": {"+": 0, "o": 2, "u": 1, "-": 0}},
        "determinants": {"blends": ["M.CF", "FC.FY"], "single": {"M": 2, "FM": 3, "m": 1, "FC": 1, "CF": 1, "F": 7}},
        "contents": {"H": 2, "(H)": 1, "Hd": 0, "A": 6, "Ad": 1, "Bt": 1, "Cg": 1},
        "approach": {"I": "W.D", "II": "D.D", "III": "D"},
        "specialScores": {"DV1": 1, "INC1": 0, "DR1": 0, "FAB1": 0, "Sum6": 1, "WSum6": 1, "COP": 1, "AG": 0},
        "core": {"R": 15, "L": 0.88, "EB": {"right": "2.5", "left": "3"}, "EA": "5.5", "EBPer": "NA",
                 "eb": {"right": 1, "left": 4}, "es": 5, "D": adj_d, "Adj es": 5, "Adj D": adj_d,
                 "FM": 3, "m": 1, "SumC'": 0, "SumT": 1, "SumV": 0, "SumY": 0},
        "ideation": {"a:p": "4:2", "Ma:Mp": "2:1", "2AB+Art+Ay": 1, "MOR": 0, "Sum6": 1, "WSum6": 1, "M-": 0},
        "affect": {"FC:CF+C": "1:1", "PureC": 0, "SumC':WSumC": "0:2.5", "Afr": "0.50", "S": 2,
                   "Blends:R": "2:15", "CP": 0},
        "mediation": {"XA%": "0.87", "WDA%": "0.86", "X-%": "0.13", "S-": 0, "P": 5, "X+%": "0.60", "Xu%": "0.27"},
        "processing": {"Zf": 9, "W:D:Dd": "6:8:1", "W:M": "6:3", "Zd": "0.0", "PSV": 0, "DQ+": 3, "DQv": 0},
        "interpersonal": {"COP": 1, "AG": 0, "a:p": "4:2", "Food": 0, "SumT": 1, "Human Cont": 3,
                          "PureH": 2, "PER": 0, "Isolate/R": "0.13"},
        "selfPerception": {"3r+(2)/R": "0.40", "Fr+rF": 0, "SumV": 0, "FD": 1, "An+Xy": 0, "MOR": 0,
                           "H:(H)+Hd+(Hd)": "2:1"},
        "specialIndices": {
            "PTI": {"met": [], "positive": False, "score": 0},
            "DEPI": {"met": ["Afr<.46 | Blends<4"], "positive": False, "score": 2},
            "CDI": {"met": ["SumT>1 | Isolate/R>.24 | Fd>0"], "positive": False, "score": cdi},
            "S-CON": {"met": [], "positive": False, "score": 3},
            "HVI": {"met": [], "positive": False},
            "OBS": {"met": [], "positive": False},
        },
    }


def by_id(results) -> dict:
    return {r.rule_id: r for r in results}


def matched_tuple(results) -> tuple:
    found = by_id(results)
    return tuple(found[rule_id].matched for rule_id in RULE_IDS)


# ---- 1. 규칙 파일 구조(시험 전제) ----

def test_control_rules_are_the_five_expected_rules_on_nested_paths():
    assert [rule["rule_id"] for rule in KNOWLEDGE["rules"]] == RULE_IDS
    paths = {item["path"] for rule in KNOWLEDGE["rules"] for item in rule["conditions"]["items"]}
    # 평평한 "Adj D"·"CDI"가 아니라 실제 요약표의 전체 경로를 쓴다
    assert paths == {ADJ_D, CDI}


def test_fixture_matches_real_service_shape():
    s = nested_summary()
    assert len(s) == 14
    assert isinstance(s["core"]["Adj D"], str) and type(s["specialIndices"]["CDI"]["score"]) is int
    assert isinstance(s["core"]["EB"], dict)  # 객체 지표가 섞여 있다
    assert "Adj D" not in s and "CDI" not in s  # 최상위 평평한 지표 없음


# ---- 2. 조건 충족 / 미충족: Adj D·CDI 경계값 ----

T, F = True, False

BOUNDARY_CASES = [
    # (Adj D, CDI, CONTROL_001..005 기대값)
    ("0", 3, (T, F, F, F, F)),    # CDI 3 < 4: 001 충족
    ("0", 4, (F, T, F, F, F)),    # CDI 4 경계: 002 충족
    ("0", 0, (T, F, F, F, F)),    # CDI 최솟값 0
    ("0", 5, (F, T, F, F, F)),    # CDI 최댓값 5
    ("+0", 3, (T, F, F, F, F)),   # 부호 붙은 0도 0
    ("-0", 4, (F, T, F, F, F)),
    ("+1", 3, (F, F, T, F, F)),   # 0 초과 최솟값: 003
    ("1", 5, (F, F, T, F, F)),    # 부호 없는 양수, CDI와 무관
    ("+3", 4, (F, F, T, F, F)),
    ("-1", 0, (F, F, F, T, F)),   # -1 정확히: 004
    ("-1", 5, (F, F, F, T, F)),
    ("-2", 3, (F, F, F, F, T)),   # -1 미만 최댓값: 005
    ("-5", 4, (F, F, F, F, T)),
]


@pytest.mark.parametrize("adj_d, cdi, expected", BOUNDARY_CASES)
def test_adj_d_and_cdi_boundaries(adj_d, cdi, expected):
    results = evaluate_control(nested_summary(adj_d, cdi))
    assert matched_tuple(results) == expected
    # 정확히 하나의 규칙만 충족된다(규칙이 서로 겹치지 않음)
    assert sum(1 for r in results if r.matched is True) == 1


@pytest.mark.parametrize("adj_d, cdi, expected", BOUNDARY_CASES)
def test_evidence_keeps_original_values_and_types(adj_d, cdi, expected):
    for r in evaluate_control(nested_summary(adj_d, cdi)):
        # 정수로 바꾸지 않고 원본 문자열·정수를 그대로 근거로 남긴다
        assert r.evidence[ADJ_D] == adj_d and type(r.evidence[ADJ_D]) is str
        if CDI in r.evidence:
            assert r.evidence[CDI] == cdi and type(r.evidence[CDI]) is int
        assert r.unavailable_indicators == ()


def test_matched_rule_fields_come_from_json():
    r = by_id(evaluate_control(nested_summary("0", 3)))["CONTROL_001"]
    rule = RULES["CONTROL_001"]
    assert r.matched is True
    assert r.interpretation == rule["interpretation"]
    assert r.next_step == rule["next_step"] == 2
    assert r.cluster == KNOWLEDGE["cluster_name"]
    assert r.source == "로르샤하 해석 입문 48쪽"
    assert r.limitations == tuple(rule["limitations"])
    assert r.evidence == {ADJ_D: "0", CDI: 3}
    # 임상 검토 전(pending)·잠정(provisional) 규칙이 충족되면 검토 필요
    assert (r.clinical_review_status, r.interpretation_type) == ("pending", "provisional")
    assert r.review_required is True


def test_not_matched_rule_has_no_interpretation_and_no_next_step():
    for r in evaluate_control(nested_summary("0", 3)):
        if r.rule_id == "CONTROL_001":
            continue
        assert r.matched is False
        assert r.interpretation is None and r.next_step is None
        assert r.review_required is False


def test_cdi_only_matters_for_rules_001_002():
    # 003~005는 CDI 조건이 없어 근거에 CDI를 남기지 않는다
    for r in evaluate_control(nested_summary("+3", 4)):
        assert (CDI in r.evidence) == (r.rule_id in {"CONTROL_001", "CONTROL_002"})


def test_evaluation_does_not_change_summary():
    s = nested_summary("-2", 5)
    before = deepcopy(s)
    evaluate_control(s)
    assert s == before


# ---- 3. 판단 불가: Adj D 누락·잘못된 자료형 ----

BAD_ADJ_D = [
    pytest.param(0, id="int-0"),            # 문자열이 아닌 정수
    pytest.param(-1, id="int-minus1"),
    pytest.param(0.0, id="float"),
    pytest.param(True, id="bool"),
    pytest.param(None, id="null"),
    pytest.param("", id="empty"),
    pytest.param("-", id="dash-only"),      # 실제 서비스에서 값이 없을 때 쓰는 표시
    pytest.param("+", id="plus-only"),
    pytest.param(" 0", id="leading-space"),
    pytest.param("0.0", id="decimal-string"),
    pytest.param("1e1", id="exponent"),
    pytest.param("++1", id="double-sign"),
    pytest.param("٣", id="arabic-digit"),
    pytest.param("NaN", id="nan-string"),
    pytest.param(["0"], id="list"),
    pytest.param({"value": "0"}, id="object"),
]


@pytest.mark.parametrize("bad", BAD_ADJ_D)
def test_invalid_adj_d_makes_every_rule_undetermined(bad):
    results = evaluate_control(nested_summary(bad, 3))
    assert matched_tuple(results) == (None,) * 5
    for r in results:
        assert r.interpretation is None and r.next_step is None
        assert r.review_required is True
        assert ADJ_D in r.unavailable_indicators
        assert ADJ_D not in r.evidence  # 판단 불가 지표는 근거로 남기지 않는다


def test_missing_adj_d_key_is_undetermined():
    s = nested_summary("0", 3)
    del s["core"]["Adj D"]
    results = evaluate_control(s)
    assert matched_tuple(results) == (None,) * 5
    # CDI는 정상이므로 001·002의 근거에는 CDI만 남는다
    assert by_id(results)["CONTROL_001"].evidence == {CDI: 3}
    assert by_id(results)["CONTROL_001"].unavailable_indicators == (ADJ_D,)


@pytest.mark.parametrize("core", [None, "0", ["Adj D", "0"], 0], ids=["null", "str", "list", "int"])
def test_core_section_not_an_object_is_undetermined(core):
    s = nested_summary("0", 3)
    s["core"] = core
    assert matched_tuple(evaluate_control(s)) == (None,) * 5


# ---- 4. 판단 불가: CDI 누락·잘못된 자료형·범위 밖 ----

BAD_CDI = [
    pytest.param("3", id="string"),
    pytest.param(3.0, id="float"),
    pytest.param(True, id="bool-true"),
    pytest.param(False, id="bool-false"),
    pytest.param(None, id="null"),
    pytest.param(-1, id="below-min"),
    pytest.param(6, id="above-max"),
    pytest.param([3], id="list"),
]


@pytest.mark.parametrize("bad", BAD_CDI)
def test_invalid_cdi_undetermines_only_rules_using_cdi(bad):
    results = by_id(evaluate_control(nested_summary("0", bad)))
    for rule_id in ("CONTROL_001", "CONTROL_002"):
        r = results[rule_id]
        assert r.matched is None and r.review_required is True
        assert r.unavailable_indicators == (CDI,)
        assert r.evidence == {ADJ_D: "0"}  # 정상인 Adj D 근거는 유지
    for rule_id in ("CONTROL_003", "CONTROL_004", "CONTROL_005"):
        assert results[rule_id].matched is False


@pytest.mark.parametrize("bad", BAD_CDI)
def test_invalid_cdi_does_not_block_adj_d_only_rule(bad):
    assert by_id(evaluate_control(nested_summary("+2", bad)))["CONTROL_003"].matched is True


@pytest.mark.parametrize("mutate", [
    lambda s: s["specialIndices"]["CDI"].pop("score"),
    lambda s: s["specialIndices"].pop("CDI"),
    lambda s: s.pop("specialIndices"),
    lambda s: s["specialIndices"].__setitem__("CDI", 3),            # 객체 대신 숫자
    lambda s: s.__setitem__("specialIndices", [{"CDI": {"score": 3}}]),
], ids=["no-score", "no-cdi", "no-section", "cdi-not-object", "section-is-list"])
def test_missing_cdi_structure_is_undetermined(mutate):
    s = nested_summary("0", 3)
    mutate(s)
    results = by_id(evaluate_control(s))
    assert results["CONTROL_001"].matched is None and results["CONTROL_002"].matched is None
    assert results["CONTROL_003"].matched is False


def test_flat_old_summary_keys_are_not_used():
    # 옛 평평한 구조(최상위 "Adj D", "CDI")는 규칙 경로와 다르므로 판단하지 않는다
    s = {"Adj D": "0", "CDI": 3, "R": 15}
    assert matched_tuple(evaluate_control(s)) == (None,) * 5


# ---- 5. 보고서 생성 직전 정리(prepare_rule_results) ----

def test_prepare_keeps_matched_rule_when_evidence_is_allowed():
    s = nested_summary("0", 3)
    available = flatten_summary(s)
    assert available[ADJ_D] == "0" and available[CDI] == 3
    prepared = {item["rule_id"]: item for item in prepare_rule_results(evaluate_control(s), available)}
    item = prepared["CONTROL_001"]
    assert item["matched"] is True and item["next_step"] == 2
    assert item["evidence"] == {ADJ_D: "0", CDI: 3} and item["excluded_indicators"] == []
    assert prepared["CONTROL_002"]["matched"] is False
    # JSON으로 직렬화돼 사용자 메시지에 들어갈 수 있다
    json.dumps(list(prepared.values()), ensure_ascii=False, allow_nan=False)


@pytest.mark.parametrize("change", [
    lambda a: a.pop(ADJ_D),               # 허용 목록에 없음
    lambda a: a.__setitem__(ADJ_D, 0),    # 값은 같아 보이지만 자료형이 다름
    lambda a: a.__setitem__(ADJ_D, "+0"), # 문자열이 다름
], ids=["not-allowed", "type-differs", "text-differs"])
def test_prepare_excludes_evidence_outside_allowed_list(change):
    s = nested_summary("0", 3)
    available = flatten_summary(s)
    change(available)
    prepared = {item["rule_id"]: item for item in prepare_rule_results(evaluate_control(s), available)}
    for rule_id in RULE_IDS:
        item = prepared[rule_id]
        assert item["excluded_indicators"] == [ADJ_D]
        assert ADJ_D not in item["evidence"]
        # 충족 여부와 관계없이 판단 결과를 지우고 검토 필요로 바꾼다
        assert item["matched"] is None and item["interpretation"] is None
        assert item["next_step"] is None and item["review_required"] is True


def test_prepare_undetermined_rule_stays_undetermined():
    s = nested_summary("-", 3)
    prepared = prepare_rule_results(evaluate_control(s), flatten_summary(s))
    for item in prepared:
        assert item["matched"] is None and item["review_required"] is True
        assert list(item["unavailable_indicators"]) == [ADJ_D]


# ---- 6. v7 보고서 생성: 판단 결과가 사용자 메시지에 들어간다 ----

OK_OUTPUT = json.dumps({"content": "초안. 임상심리사의 추가 검토가 필요합니다.",
                        "evidenceScores": [{"section": "통제", "scores": [{"name": ADJ_D, "value": "0"}]}]},
                       ensure_ascii=False)


@pytest.fixture
def no_embedding(monkeypatch):
    """보고서 생성 중 임베딩을 부르면 실패하게 한다(저장된 벡터만 써야 한다)."""
    async def boom(*args, **kwargs):
        raise AssertionError("보고서 생성 중 임베딩 API 호출")
    monkeypatch.setattr(report_retriever, "embed_texts", boom)
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)


def rule_results_from_user(user: str) -> dict:
    _, marker, rest = user.partition("[해석 규칙 판단 결과]\n")
    assert marker
    items, _ = json.JSONDecoder().raw_decode(rest.lstrip())
    return {item["rule_id"]: item for item in items}


@pytest.mark.parametrize("adj_d, cdi, expected", [
    ("0", 3, (T, F, F, F, F)),
    ("0", 4, (F, T, F, F, F)),
    ("+3", 2, (F, F, T, F, F)),
    ("-1", 2, (F, F, F, T, F)),
    ("-2", 2, (F, F, F, F, T)),
    ("-", 2, (None,) * 5),
])
def test_v7_draft_sends_rule_results_to_llm(no_embedding, adj_d, cdi, expected):
    s = report_settings(backoff=0.0)
    fake = FakeClient(s, script=[OK_OUTPUT.replace('"0"', json.dumps(adj_d))])
    draft = asyncio.run(generate_report_draft(
        ReportDraftRequest(examId=1, summary=nested_summary(adj_d, cdi)), fake, load_report_prompt(s.prompts_dir, 7), s))
    assert draft.promptVersion == "v7" and fake.calls == 1
    rules = rule_results_from_user(fake.last_user)
    assert tuple(rules[rule_id]["matched"] for rule_id in RULE_IDS) == expected
    for rule_id, matched in zip(RULE_IDS, expected):
        assert (rules[rule_id]["interpretation"] is not None) == (matched is True)


def test_v7_http_with_nested_summary_is_200(no_embedding, monkeypatch):
    pin_legacy_report_defaults(monkeypatch)
    s = report_settings(backoff=0.0)
    fake = FakeClient(s, script=[OK_OUTPUT])
    r = TestClient(create_app(s, fake)).post(DRAFT_URL, json={"examId": 3, "summary": nested_summary("0", 3)})
    assert r.status_code == 200, r.text
    assert r.json()["promptVersion"] == "v7"
    rules = rule_results_from_user(fake.last_user)
    assert rules["CONTROL_001"]["matched"] is True
    assert rules["CONTROL_001"]["evidence"] == {ADJ_D: "0", CDI: 3}
