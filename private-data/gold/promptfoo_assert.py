"""Promptfoo 채점: 모델 답(JSON)을 정답 세트와 항목별로 비교한다.

promptfooconfig.yaml의 assert에서 file://promptfoo_assert.py 로 부른다.
점수 = 맞힌 항목 수 / 9 (dq, det, fq, pair, cont, p, z, sp, s). 모든 항목이 맞아야 통과.
"""
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import gold  # noqa: E402

_items = {it["id"]: it for it in gold.load(with_space_candidates=False)}
FIELDS = ("dq", "det", "fq", "pair", "cont", "p", "z", "sp", "s")


def get_assert(output, context):
    it = _items[context["vars"]["id"]]
    text = output if isinstance(output, str) else json.dumps(output, ensure_ascii=False)
    m = re.search(r"\{.*\}", text, re.S)
    try:
        pred = json.loads(m.group(0)) if m else {}
    except json.JSONDecodeError:
        return {"pass": False, "score": 0, "reason": "JSON을 읽지 못함"}
    r = gold.score(pred, it)
    wrong = [k for k in FIELDS if not r[k]]
    return {
        "pass": r["all"],
        "score": sum(r[k] for k in FIELDS) / len(FIELDS),
        "reason": "모두 맞음" if not wrong else "틀림: " + ", ".join(wrong),
        "namedScores": {k: float(r[k]) for k in FIELDS + ("cont1",)},
    }
