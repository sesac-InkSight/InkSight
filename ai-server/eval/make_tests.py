"""정답 세트를 Promptfoo 테스트 파일(out/tests.jsonl)로 만든다. 문항 ID만 담는다(원문은 제공자가 읽음)."""
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))
from app.config import load_settings  # noqa: E402
from run_gold import load_gold  # noqa: E402

_, items = load_gold(load_settings(provider="fake"))
out = HERE / "out"
out.mkdir(exist_ok=True)
with (out / "tests.jsonl").open("w", encoding="utf-8") as f:
    for it in items:
        f.write(json.dumps({"description": it["id"], "vars": {"id": it["id"]},
                            "metadata": {"part": it["part"], "card": it["card"]}}, ensure_ascii=False) + "\n")
print(f"{len(items)}개 문항 → eval/out/tests.jsonl")
