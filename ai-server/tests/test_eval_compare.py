"""eval/compare_runs.py: 답을 못 낸 문항도 비교에 넣고 9칸 모두 틀린 것으로 센다(run_gold.py와 같은 기준)."""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "eval"))
import compare_runs as c  # noqa: E402

GOLD = {"sp": ["DV1"], "cont": ["A"]}


def answered(item):
    return {"id": item, "gold": GOLD, "pred": {"sp": ["DV1"], "cont": ["A"]},
            "correct": {f: True for f in c.FIELDS}, "uncertain": [], "usage": {}, "seconds": 1}


def failed(item):
    return {"id": item, "gold": GOLD, "pred": None, "correct": None, "usage": {}, "seconds": 9}


def load(tmp_path, *rows):
    path = tmp_path / "run.json"
    path.write_text(json.dumps({"rows": list(rows)}), encoding="utf-8")
    return c.load([path])


def test_failed_item_counts_as_every_cell_wrong(tmp_path):
    runs, ids = load(tmp_path, answered("wb001"), failed("wb002"))

    fix, field = c.per_item(runs, ids)

    assert fix == {"wb001": 0, "wb002": len(c.FIELDS)}
    assert set(field.values()) == {0.5}


def test_failed_item_is_a_missed_special_score_but_not_an_unflagged_error(tmp_path):
    runs, ids = load(tmp_path, answered("wb001"), failed("wb002"))

    assert c.special_stats(runs, ids)["recall"] == 0.5
    assert c.review_stats(runs, ids) == {"missed": 0, "flag": 0, "alt": 0.0}


def test_review_stats_are_skipped_when_everything_failed(tmp_path):
    runs, ids = load(tmp_path, failed("wb001"))

    assert c.review_stats(runs, ids) is None
