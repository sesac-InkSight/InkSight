"""eval/run_gold.py: 사용 한도를 넘으면 그때까지의 결과를 저장하고 멈춘다. LLM은 부르지 않는다."""
import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "eval"))
import run_gold as g  # noqa: E402


def run(monkeypatch, tmp_path, answers_before_quota):
    real = g.coding.suggest_raw
    calls = []

    async def limited(*args):
        calls.append(1)
        if len(calls) > answers_before_quota:
            raise g.coding.QuotaExceeded("한도 초과")
        return await real(*args)

    monkeypatch.setattr(g.coding, "suggest_raw", limited)
    monkeypatch.setattr(g, "HERE", tmp_path)
    monkeypatch.setattr(sys, "argv", ["run_gold.py", "--provider", "fake", "--limit", "5", "--concurrency", "1",
                                      "--baseline", "없는-파일.json"])
    with pytest.raises(SystemExit) as e:
        g.main()
    return e.value.code, calls, list(tmp_path.glob("results/*.json"))


def test_answers_already_paid_for_are_saved(monkeypatch, tmp_path):
    code, calls, files = run(monkeypatch, tmp_path, 2)

    assert code == 2  # 다 못 잰 결과로는 기준과 비교하지 않고, 통과(0)로도 끝내지 않는다
    assert len(calls) == 3  # 한도를 넘은 뒤에는 더 부르지 않는다
    saved = json.loads(files[0].read_text(encoding="utf-8"))
    assert [r["id"] for r in saved["rows"]] == saved["meta"]["gold_ids"]
    assert len(saved["rows"]) == 2 and saved["meta"]["stopped"] == "한도 초과"
    assert files[0].name.endswith("_partial.json")


def test_nothing_is_saved_when_no_item_was_answered(monkeypatch, tmp_path):
    code, _, files = run(monkeypatch, tmp_path, 0)

    assert code == 2 and files == []
