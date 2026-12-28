"""해석 자료 최종 후보(control_material="refined3") 검증. 합성 자료와 StubClient만 쓰며 외부 호출이 없다.

실제 LLM이 이 자료로 어떤 글을 쓰는지는 이 파일로 검증되지 않는다.
"""
import asyncio
import copy

import pytest

from app.config import ROOT
from app.report import ReportError, generate_report_draft, report_settings
from app.report_control_material_v3 import load_control_material_v3, refine_control_context_v3
from app.report_prompts import load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests import test_report_control_material_v2 as old
from tests.v12_support import LABELS, StubClient, dumps, make_summary, offline, section_json  # noqa: F401

LEVEL = "현재 검사 결과만으로는 내담자의 통제능력이 어느 수준인지 판단하기 어렵다."
CHRONIC = "만성적으로 지나치게 많은 자극을 받고 있는 상태로 볼 수 있다. 따라서 스트레스를 다루고 행동을 조절하는 능력이 기대되는 수준보다 낮은 것으로 보인다."
DISPERSED = "평소보다 생각이 쉽게 분산되는 것으로 보인다. 이런 사고는 보통 충족되지 않은 욕구가 많을 때 나타나며"
CHANGED = {"CONTROL_004", "CONTROL_022", "CONTROL_026"}


def v3(summary):
    return refine_control_context_v3(old.base(summary), summary)


def generate(summary, material="refined3", body="내담자의 통제 양상을 기술한다.", drop=None):
    evidence = v3(summary)["required_evidence"]
    values = " ".join(f"{LABELS[p]}은 {v}이다." for p, v in evidence.items() if p != drop)
    client = StubClient(dumps({"content": body + " " + values, "evidenceScores": [
        {"section": "통제", "scores": [{"name": k, "value": v} for k, v in evidence.items()]}]}))
    asyncio.run(generate_report_draft(
        ReportDraftRequest(examId=1, summary=summary), client, load_report_prompt(ROOT / "prompts", 16),
        report_settings(provider="fake", backoff=0), control_material=material))
    return client


def test_only_the_approved_text_differs_from_v2():
    """판정, 규칙, 근거, 제한은 2차 후보와 같고 승인된 문장과 작성자용 규칙만 다르다."""
    seen = set()
    for summary in old.CASES:
        original, before = copy.deepcopy(summary), old.base(summary)
        snapshot = copy.deepcopy(before)
        second, third = old.v2(summary), refine_control_context_v3(before, summary)
        assert before == snapshot and summary == original
        rules2, rules3 = old.writer(second), old.writer(third)
        assert rules3[:len(rules2)] == rules2                            # 기존 금지 사항이 모두 남는다
        assert len(rules3) == len(set(rules3))
        a, b = copy.deepcopy(second), copy.deepcopy(third)
        a.pop("writer_only", None), b.pop("writer_only", None)
        for x, y in zip(old.holders(a)[1:], old.holders(b)[1:], strict=True):
            assert x.get("rule_id") == y.get("rule_id") and x["evidence"] == y["evidence"]
            if x["interpretation"] != y["interpretation"]:
                assert x["rule_id"] in CHANGED
                seen.add(x["rule_id"])
                y["interpretation"] = x["interpretation"]
            if x["limitations"] != y["limitations"]:
                assert x["rule_id"] == "CONTROL_015" and third["stopped"]
                assert [LEVEL if t == old.NOT_LOW else t for t in x["limitations"]] == y["limitations"]
                seen.add("CONTROL_015")
                y["limitations"] = x["limitations"]
        assert a == b
    assert seen == CHANGED | {"CONTROL_015"}                             # 헛도는 항목이 없다


@pytest.mark.parametrize("r", [None, 14, 16, 17, 25])
@pytest.mark.parametrize("adj_d", ["-2", "0", "+1"])
def test_stopped_evaluation_hints_at_no_level(r, adj_d):
    """54쪽 결과 4: EA가 타당하지 않으면 통제능력에 관한 가설을 세우지 않는다."""
    context = v3(make_summary(left=2, right=1, lam=1.83, r=r, adj_d=adj_d, cdi=4))
    text = old.report_text(context)
    assert context["stopped"] and text.count(LEVEL) == 1
    assert not [x for x in ("낮다는 뜻은", "낮지 않", "정상", "보통이다", "높다는 뜻") if x in text]
    assert any("한쪽만 부정하지 않는다" in x for x in old.writer(context))
    assert not set(load_control_material_v3()["common_writer_only"]) & set(old.writer(context))


@pytest.mark.parametrize("fm,shown", [(2, False), (5, False), (6, True), (9, True)])
def test_fm_keeps_condition_and_strength(fm, shown):
    """58쪽 결과 2: FM>5. 충족되지 않은 요구는 '보통', 집중력 손상은 '때로는'이다."""
    context = v3(make_summary(left=5, right=4.5, adj_d="-1", fm=fm))
    text = old.report_text(context)
    assert (DISPERSED in text and "때로는 집중력과 주의력을 떨어뜨릴 수 있다" in text) is shown
    assert any("충족되지 않은 욕구가 실제로 있다고 쓰지 않는다" in x for x in old.writer(context)) is shown
    assert "충족되지 않은 욕구로 인해" not in text


@pytest.mark.parametrize("lam", [0.3, 0.99, 1.0, 1.5])
@pytest.mark.parametrize("adj_d", ["-3", "-2", "-1", "0", "+1"])
def test_strong_statements_follow_the_textbook_conditions(lam, adj_d):
    d = int(adj_d)
    for half in range(3, 29):
        ea = half / 2
        left = int(ea // 2) or 1
        context = v3(make_summary(left=left, right=ea - left, lam=lam, adj_d=adj_d, adj_es=7))
        text = old.report_text(context)
        sound = (lam < 1 and ea > 3.5) or (lam > .99 and ea > 6)         # 54쪽 결과 1
        assert (old.RISK in text) is (sound and d <= -2), ea             # 49쪽 결과 5
        assert (CHRONIC in text) is (sound and d == -1), ea              # 49쪽 결과 4
        assert (old.RICH in text) is (sound and ea > 11), ea
        assert (old.STRONG in text) is (sound and ea > 11 and d > 0), ea
        assert (LEVEL in text) is (ea < 4 and lam >= 1), ea


def test_common_rules_reach_only_the_writer():
    common = load_control_material_v3()["common_writer_only"]
    assert len(common) == 3
    for summary in old.CASES:
        context = v3(summary)
        text = old.report_text(context)
        assert not [x for x in common if x in text] and not [x for x in old.PENDING if x in text]
        if old.holders(context)[1:] and not context["stopped"]:
            assert set(common) <= set(old.writer(context))


@pytest.mark.parametrize("index", old.ROWS)
def test_generation_path_receives_the_material(index):
    summary = old.ROWS[index]
    if not v3(summary)["required_evidence"]:
        return
    system, user, _ = generate(summary).calls[0]
    assert section_json(user, "[최종 단계별 해석 결과]") == {
        k: v for k, v in v3(summary).items() if k not in {"observed_evidence", "consistency_issues"}}
    assert system == load_report_prompt(ROOT / "prompts", 16).text


def test_report_sentences_pass_the_output_checks():
    for summary in old.CASES[::4] + [make_summary(left=2, right=1, lam=1.5, r=r) for r in (15, 17)]:
        context = v3(summary)
        if context["required_evidence"] and context["hypothesis_status"] in ("supported", "abandoned", "discarded"):
            generate(summary, body=old.report_text(context).replace("\n", " "))


@pytest.mark.parametrize("kwargs", [{"drop": "core.R"}, {"body": "writer_only에 따른다."}, {"body": "CONTROL_015에 따른다."}])
def test_output_checks_still_reject(kwargs):
    with pytest.raises(ReportError):
        generate(make_summary(left=2, right=1, lam=1.5, r=15), **kwargs)


def test_other_prompts_and_unknown_materials_are_rejected():
    for version, material in ((15, "refined3"), (16, "refined5")):
        with pytest.raises(ValueError):
            asyncio.run(generate_report_draft(
                ReportDraftRequest(examId=1, summary=make_summary()), StubClient("{}"),
                load_report_prompt(ROOT / "prompts", version), report_settings(provider="fake"),
                control_material=material))


def test_every_clinical_sentence_has_a_page():
    m = load_control_material_v3()
    groups = [*m["replaced_interpretations"].values(), m["stopped_evaluation"]]
    assert all(g["printed_pages"] and all(48 <= p <= 60 for p in g["printed_pages"]) for g in groups)
