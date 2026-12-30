"""보고서 프롬프트 v7 시험(시스템 프롬프트 report-v7.md + v7 사용자 메시지).

이미 다른 파일이 확인하는 것은 다시 보지 않는다.
- 기본 버전 v7: test_report_prompts.py·test_report_prompt_v5.py·test_report_prompt_v6.py
- v7 fingerprint 304defc195d5, v1~v6 fingerprint: test_report_v6_fix.py(FINGERPRINTS)
- 한 인자 = v5, 두 인자 = v6: test_report_v6_fix.py
- 지원하지 않는 버전 거부: test_report_v6_fix.py::test_unsupported_version_rejected

여기서 확인하는 것:
1. v7 필수 인자(허용 목록·규칙 결과·검색 결과) 누락 → 각각의 ValueError, RAG 인자만 주면 v7로 판단
2. v7 사용자 메시지 섹션 순서와 내용(각 JSON이 제 섹션에 그대로)
3. 사용자 메시지의 안전 지침(임상 검토 대기 자료·검색 유사도·누락 지표·미충족 규칙)
4. 시스템 프롬프트: v6 원문을 그대로 두고 [RAG 전문 지식 활용 원칙]을 맨 뒤에 붙였는지, 섹션 순서, 안전 원칙 문구

실제 API 호출 없음.
"""
import json

import pytest

from app.config import ROOT
from app.report_prompts import build_user_prompt, load_report_prompt

PROMPTS = ROOT / "prompts"
V6 = load_report_prompt(PROMPTS, 6).text
V7 = load_report_prompt(PROMPTS, 7).text

SUMMARY = json.dumps({"core": {"Adj D": "0", "R": 15}, "비고": "[해석 규칙 판단 결과] 같은 글"}, ensure_ascii=False)
ALLOWED = json.dumps({"core.Adj D": "0", "core.R": 15}, ensure_ascii=False)
RULES = json.dumps([{"rule_id": "CONTROL_001", "matched": True}], ensure_ascii=False)
CONTEXTS = json.dumps([{"knowledge_id": "CONTROL_CONTEXT_001", "similarity": 0.3}], ensure_ascii=False)

USER_SECTIONS = ["[구조적 요약표]", "[사용 가능한 근거 지표]", "[해석 규칙 판단 결과]", "[전문 지식 검색 결과]",
                 "[전문 지식 활용 지침]", "[근거 점수 작성 지침]"]
SYSTEM_SECTIONS = ["[작성 원칙]", "[해석 안전 원칙]", "[사용 가능한 근거 지표]", "[배열 및 객체 처리 원칙]",
                   "[금지 사항]", "[출력 형식]", "[출력 규칙]", "[RAG 전문 지식 활용 원칙]"]


def v7_user(**override) -> str:
    kwargs = dict(summary=SUMMARY, allowed_evidence=ALLOWED, version=7, rule_results=RULES,
                  context_results=CONTEXTS)
    kwargs.update(override)
    return build_user_prompt(**kwargs)


# ---- 1. 필수 인자 ----

@pytest.mark.parametrize("missing, message", [
    ("allowed_evidence", "근거 지표 허용 목록이 필요합니다"),
    ("rule_results", "해석 규칙 판단 결과가 필요합니다"),
    ("context_results", "전문 지식 검색 결과가 필요합니다"),
])
def test_v7_missing_required_argument_rejected(missing, message):
    with pytest.raises(ValueError, match=f"v7 보고서 프롬프트에는 {message}"):
        v7_user(**{missing: None})


@pytest.mark.parametrize("kwargs, message", [
    ({"rule_results": RULES}, "근거 지표 허용 목록"),                       # 버전 없이 RAG 인자 → v7로 판단
    ({"context_results": CONTEXTS}, "근거 지표 허용 목록"),
    ({"allowed_evidence": ALLOWED, "rule_results": RULES}, "전문 지식 검색 결과"),
    ({"allowed_evidence": ALLOWED, "context_results": CONTEXTS}, "해석 규칙 판단 결과"),
], ids=["rules-only", "contexts-only", "no-contexts", "no-rules"])
def test_rag_arguments_without_version_mean_v7(kwargs, message):
    with pytest.raises(ValueError, match=f"v7 보고서 프롬프트에는 {message}"):
        build_user_prompt(SUMMARY, **kwargs)


def test_rag_arguments_without_version_build_v7_message():
    assert build_user_prompt(SUMMARY, ALLOWED, rule_results=RULES, context_results=CONTEXTS) == v7_user()


@pytest.mark.parametrize("version", [5, 6])
def test_old_versions_ignore_rag_arguments(version):
    """버전을 v5·v6으로 명시하면 RAG 인자가 와도 그 버전 메시지 그대로(섞이지 않는다)."""
    plain = build_user_prompt(SUMMARY, ALLOWED, version=version)
    assert build_user_prompt(SUMMARY, ALLOWED, version=version, rule_results=RULES,
                             context_results=CONTEXTS) == plain
    assert "\n[해석 규칙 판단 결과]\n" not in plain and RULES not in plain and CONTEXTS not in plain


# ---- 2. 사용자 메시지 섹션 순서·내용 ----

def test_v7_user_sections_in_order_and_each_once():
    u = v7_user()
    positions = [u.index(f"\n{heading}\n") for heading in USER_SECTIONS]
    assert positions == sorted(positions)
    for heading in USER_SECTIONS:
        assert u.count(f"\n{heading}\n") == 1  # 요약표 값 안의 같은 글자는 줄 머리가 아니다
    assert "[해석 기준 제공 상태]" not in u  # v6 전용 섹션은 없다


def test_v7_user_sections_carry_exact_inputs():
    u = v7_user()
    decoder = json.JSONDecoder()
    for heading, raw in [("[구조적 요약표]", SUMMARY), ("[사용 가능한 근거 지표]", ALLOWED),
                         ("[해석 규칙 판단 결과]", RULES), ("[전문 지식 검색 결과]", CONTEXTS)]:
        rest = u.split(f"\n{heading}\n", 1)[1]
        assert rest.startswith(raw + "\n")
        assert decoder.raw_decode(rest)[0] == json.loads(raw)


def test_v7_user_message_ends_with_draft_and_review_request():
    u = v7_user()
    assert u.rstrip().endswith("임상심리사의 추가 검토가 필요함을 명시하세요.")
    assert "보고서 초안을 작성하세요." in u


# ---- 3. 사용자 메시지 안전 지침 ----

USER_SAFETY = [
    "임상적 검토가 완료되지 않은 자료는 검토용 참고 자료로만\n사용하고 확정적인 임상적 판단을 내리지 마세요.",
    "조건이 충족되지 않았거나 판단할 수 없는 규칙으로부터\n새로운 해석이나 반대되는 해석을 추론하지 마세요.",
    "검색 유사도를 임상적 정확도나 신뢰도로 사용하지 마세요.",
    "누락된 지표의 값을 추측하지 마세요.",
    "배열과 객체 자체를 근거 점수로 사용하지 마세요.",
    "점수를 임의로 변경하거나 재계산하지 마세요.",
]


@pytest.mark.parametrize("sentence", USER_SAFETY, ids=range(len(USER_SAFETY)))
def test_v7_user_safety_guidance_inside_rag_guidance_section(sentence):
    u = v7_user()
    assert sentence in u
    # 안전 지침은 검색 결과 뒤(모델이 자료를 읽은 다음)에 있다
    assert u.index(sentence) > u.index("\n[전문 지식 검색 결과]\n")


# ---- 4. 시스템 프롬프트 v7 ----

def test_v7_system_prompt_keeps_v6_and_appends_rag_section_last():
    assert V7.startswith(V6)
    appended = V7[len(V6):]
    assert appended.lstrip().startswith("[RAG 전문 지식 활용 원칙]")
    assert V7.count("[RAG 전문 지식 활용 원칙]") == 1


def test_v7_system_sections_in_order():
    positions = [V7.index(f"\n{heading}\n") for heading in SYSTEM_SECTIONS]
    assert positions == sorted(positions)


RAG_PRINCIPLES = [
    "source_verified는 출처를 확인했다는 의미이며,\n   임상적 타당성이 검증되었다는 의미가 아닙니다.",
    "matched가 false 또는 null인 규칙으로부터\n   반대되는 해석이나 새로운 해석을 추론하지 않습니다.",
    "임상적 검토가 완료되지 않은 해석 규칙과 전문 지식은\n   임상심리사의 검토를 위한 참고 자료로만 사용합니다.",
    "이를 확정적인 임상적 판단의 근거로 사용하지 않습니다.",
    "임상적 정확도, 진단 확률 또는 신뢰도로 사용하지 않습니다.",
    "사용 가능한 근거 지표 목록에 없는 이름이나 값은\n   본문과 evidenceScores에 사용하지 않습니다.",
    "누락된 지표의 값을 추측하거나 생성하지 않습니다.",
    "검증된 임상적 해석 기준으로 간주하지 않습니다.",
    "초안이며 최종적인 임상 판단을 대체하지 않습니다.",
]


@pytest.mark.parametrize("sentence", RAG_PRINCIPLES, ids=range(len(RAG_PRINCIPLES)))
def test_v7_system_rag_safety_principles(sentence):
    rag = V7.split("[RAG 전문 지식 활용 원칙]", 1)[1]
    assert sentence in rag


def test_v7_matched_values_explained():
    rag = V7.split("[RAG 전문 지식 활용 원칙]", 1)[1]
    for line in ("- true: 해당 규칙의 조건이 충족된 상태", "- false: 해당 규칙의 조건이 충족되지 않은 상태",
                 "- null: 정보 부족 등으로 판단할 수 없는 상태"):
        assert line in rag
