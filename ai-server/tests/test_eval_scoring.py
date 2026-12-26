"""eval/: 배포를 막는 판정, 실패 집계, 부호 읽기, 사용 기록 집계. LLM은 부르지 않는다."""
import json
import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "eval"))
import codes  # noqa: E402
import feedback_report  # noqa: E402
import run_gold as g  # noqa: E402

IDS = [f"wb{i:03}" for i in range(1, 21)]


def result(wrong=()):
    """wrong에 있는 문항만 형태질이 틀린 평가 결과."""
    rows = [{"id": i, "correct": {**dict.fromkeys(g.FIELDS, True), "fq": i not in wrong, "all": i not in wrong}}
            for i in IDS]
    return {"meta": {"gold_ids": IDS, "model": "m", "prompt_version": 1, "at": "x"}, "metrics": {}, "rows": rows}


@pytest.mark.parametrize("before, now, worse", [
    ((), IDS[:8], True),      # 8개가 한꺼번에 틀렸다
    ((), IDS[:2], False),     # 2개는 우연 범위라 막지 않는다
    (IDS[:8], (), False),     # 좋아진 것은 막지 않는다
])
def test_baseline_blocks_only_a_significant_drop(tmp_path, before, now, worse):
    base = tmp_path / "base.json"
    base.write_text(json.dumps(result(before)), encoding="utf-8")

    assert g.compare(result(now), base) is worse


@pytest.mark.parametrize("up, down, p", [(0, 0, 1.0), (5, 5, 1.0), (0, 6, 0.03125), (6, 0, 0.03125)])
def test_sign_test(up, down, p):
    assert g.sign_test_p(up, down) == pytest.approx(p)


def test_failed_item_counts_as_wrong_in_the_scores():
    row = {"card": "I", "pred": None, "correct": None, "confidence": None, "seconds": 1, "attempts": 3, "usage": {},
           "rule_issues": [], "rechecked": False}
    answer = dict(dq="o", det=["F"], fq="o", pair=False, cont=["A"], p=True, z=None, sp=[], s=False)
    ok = {**row, "id": "wb001", "pred": answer, "gold": answer, "confidence": 0.9,
          "correct": dict.fromkeys(g.FIELDS + ("cont1", "all"), True)}

    m = g.summarize(SimpleNamespace(provider="fake", effort="low"), SimpleNamespace(version=1, fingerprint="f"),
                    SimpleNamespace(model="m"), [ok, {**row, "id": "wb002"}], 1.0,
                    SimpleNamespace(target=0.8, price=None, note=""))["metrics"]

    assert (m["failed"], m["exact_match"], m["field_accuracy"]["fq"]) == (1, 0.5, 0.5)
    assert m["review"] == {"fix_per_response": 4.5, "at_most_one_fix": 0.5, "item_accuracy": 0.5}


def test_code_line_is_split_into_fields():
    assert codes.parse("D1+ Ma.FCo (2) H,Cg P 3.0 COP GHR INC") == {
        "loc": "D", "s": False, "dq": "+", "det": ["FC", "Ma"], "fq": "o", "pair": True, "cont": ["H", "Cg"],
        "p": True, "z": 3.0, "sp": ["COP", "INCOM1"]}
    assert codes.parse("") is None


def test_feedback_counts_the_last_confirmation_of_each_response(tmp_path):
    def line(coding_id, at, code, modified):
        return json.dumps({"coding_id": coding_id, "created_at": at, "ai_code": "D1o Fo A", "code": code,
                           "is_modified": modified, "user_id": 1, "card_no": 1})

    path = tmp_path / "feedback.jsonl"
    path.write_text("\n".join([line(1, "2027-01-02", "D1o Fu A", True), line(1, "2027-01-03", "D1o Fo A", False),
                               line(2, "2027-01-02", "D1o Fu A", True)]), encoding="utf-8")

    report = feedback_report.analyze(feedback_report.load(path))

    assert (report["n"], report["accepted"], dict(report["field"])) == (2, 1, {"fq": 1})
