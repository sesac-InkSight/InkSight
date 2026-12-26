"""저장 근거의 자료형 복원 시험. 값이 다른 근거는 절대 복원하거나 통과시키지 않는다. 외부 호출 없음."""
import copy
import json

import pytest

from app.report_evidence import validate_required_evidence_v3
from app.report_evidence_restore import basis_to_evidence_scores, java_string, restore_evidence_types
from app.report_interpretation_v2 import build_control_report_context_v2 as build
from eval.build_judge_input import build_judge_input, main
from tests.v12_support import make_summary, offline  # noqa: F401

SUMMARY = make_summary(adj_d="-3", left=2, right=1.5, lam=0.57, r=22, es=16, adj_es=12,
                       eb_left=6, eb_right=10, sum_c=4, sum_v=1)
REQUIRED = build(SUMMARY)["required_evidence"]


def stored(**changed):
    values = {**{k: java_string(v) or v for k, v in REQUIRED.items()}, **changed}
    return [{"section": "통제", "scores": [{"name": k, "value": v} for k, v in values.items()]}]


def check(scores):
    return validate_required_evidence_v3(required_result=build(SUMMARY), evidence_scores=scores)


def test_stored_strings_fail_before_and_pass_after_restoring():
    assert (len(REQUIRED), check(stored())["covered_count"]) == (12, 4)
    result = restore_evidence_types(SUMMARY, stored())
    assert result["unresolved_paths"] == [] and len(result["restored_paths"]) == 8
    after = check(result["evidence_scores"])
    assert (after["covered_count"], after["passed"]) == (12, True)


@pytest.mark.parametrize("path", REQUIRED)
@pytest.mark.parametrize("wrong", ["99", "-99", "", " ", "null", "NaN", "abc", 99, None, True])
def test_wrong_values_are_never_accepted(path, wrong):
    result = restore_evidence_types(SUMMARY, stored(**{path: wrong}))
    assert result["unresolved_paths"] == [path]
    assert check(result["evidence_scores"])["passed"] is False


@pytest.mark.parametrize("path,wrong", [
    ("core.es", "16.0"), ("core.es", " 16"), ("core.es", "+16"), ("core.es", "016"), ("core.es", 16.5),
    ("core.L", "0.570"), ("core.L", ".57"), ("core.L", "0.5700001"), ("core.EA", 3.5), ("core.EA", "3.50"),
    ("core.Adj D", -3), ("core.Adj D", "3"),
])
def test_only_the_exact_stored_form_is_restored(path, wrong):
    result = restore_evidence_types(SUMMARY, stored(**{path: wrong}))
    assert result["unresolved_paths"] == [path]
    assert check(result["evidence_scores"])["passed"] is False


def test_unknown_path_is_reported_and_input_is_not_changed():
    scores = stored(**{"core.없는지표": "1"})
    before = copy.deepcopy(scores)
    assert restore_evidence_types(SUMMARY, scores)["unresolved_paths"] == ["core.없는지표"]
    assert scores == before


@pytest.mark.parametrize("value,text", [
    (3, "3"), (-3, "-3"), (0.57, "0.57"), (1.0, "1.0"), (0.0, "0.0"), (0.001, "0.001"), (0.0001, "1.0E-4"),
    (12345678.0, "1.2345678E7"), (-0.00025, "-2.5E-4"), (True, "true"), (False, "false"),
    ("3", None), (None, None), (float("nan"), None), (float("inf"), None), ([1], None),
])
def test_java_string_matches_backend_format(value, text):
    assert java_string(value) == text


def test_basis_keys_are_split_at_the_last_separator():
    assert basis_to_evidence_scores({"통제 / 내성 / core.EA": "3.5", "통제 / 내성 / core.L": "0.57"}) == [
        {"section": "통제 / 내성", "scores": [{"name": "core.EA", "value": "3.5"}, {"name": "core.L", "value": "0.57"}]}]


@pytest.mark.parametrize("key", ["core.EA", " / core.EA", "통제 / ", ""])
def test_malformed_basis_key_is_rejected(key):
    with pytest.raises(ValueError):
        basis_to_evidence_scores({key: "1"})


def exam(**changed):
    basis = {f"통제 / {s['name']}": s["value"] for s in stored(**changed)[0]["scores"]}
    return {"summary": SUMMARY, "report": {"aiDraft": "AI 초안", "text": "사용자 수정본", "basis": basis,
                                           "promptVersion": "v16"}}


def test_builder_uses_the_ai_draft_and_restores_types():
    result = build_judge_input(exam())
    assert (result["report_content"], result["report_version"]) == ("AI 초안", "v16")
    assert check(result["evidence_scores"])["passed"] is True


def test_cli_writes_nothing_when_a_value_differs(tmp_path):
    source, target = tmp_path / "in.json", tmp_path / "out.json"
    source.write_text(json.dumps(exam(**{"core.es": "17"})), encoding="utf-8")
    assert main([str(source), str(target)]) == 1
    assert not target.exists()
    source.write_text(json.dumps(exam()), encoding="utf-8")
    assert main([str(source), str(target)]) == 0
    assert check(json.loads(target.read_text(encoding="utf-8"))["evidence_scores"])["passed"] is True
