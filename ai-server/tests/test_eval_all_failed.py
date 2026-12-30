"""eval/run_gold.py: 답을 한 문항도 못 받으면 F1은 1.00이 아니라 '-'다. LLM은 부르지 않는다."""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "eval"))
import run_gold as g  # noqa: E402


def test_f1_is_blank_when_every_item_failed(monkeypatch, tmp_path, capsys):
    async def fail(*args):
        raise g.coding.SuggestFailed("키 오류")

    monkeypatch.setattr(g.coding, "suggest_raw", fail)
    monkeypatch.setattr(g, "HERE", tmp_path)
    monkeypatch.setattr(sys, "argv", ["run_gold.py", "--provider", "fake", "--limit", "3"])

    g.main()

    out = capsys.readouterr().out
    assert "목록 항목 F1: det -, cont -, sp -" in out
    assert "| 0.0% | - | - |" in out  # 변경 기록 표에 붙일 줄
    saved = json.loads(next(tmp_path.glob("results/*.json")).read_text(encoding="utf-8"))
    assert saved["metrics"]["prf"]["det"] == {"precision": None, "recall": None, "f1": None}
