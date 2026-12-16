"""Promptfoo 재생용 제공자: run_gold.py가 저장한 결과 파일(eval/results/*.json)의 답을 그대로 돌려준다.

모델을 다시 부르지 않으므로 비용이 들지 않는다. 이미 잰 버전들(v4 1차, v4 반복, v5 등)을
Promptfoo 화면에서 문항별로 나란히 보려고 쓴다. 설정 파일은 make_replay.py가 만든다.
"""
import json
from functools import lru_cache
from pathlib import Path

HERE = Path(__file__).resolve().parent


@lru_cache(maxsize=16)
def _rows(result_file: str) -> dict:
    data = json.loads((HERE / result_file).read_text(encoding="utf-8"))
    return {r["id"]: r for r in data["rows"]}


def call_api(prompt, options, context):
    rows = _rows(options.get("config", {})["result_file"])
    r = rows.get(context["vars"]["id"])
    if r is None:
        return {"error": "이 결과 파일에 없는 문항"}
    if r.get("pred") is None:
        return {"error": f"원래 평가에서 실패: {r.get('error')}"}
    u = r.get("usage", {})
    shown = {**r["pred"], "confidence": r.get("confidence"), "evidence": r.get("evidence"),
             "uncertain": r.get("uncertain"), "fq_item": r.get("fq_item"), "p_item": r.get("p_item"),
             "cue_kinds": r.get("cue_kinds"), "z_activities": r.get("z_activities")}
    return {
        "output": json.dumps({k: v for k, v in shown.items() if v is not None}, ensure_ascii=False),
        "tokenUsage": {"prompt": u.get("input", 0) + u.get("cache_read", 0), "completion": u.get("output", 0),
                       "cached": u.get("cache_read", 0), "total": sum(u.values())},
        "latencyMs": int(1000 * (r.get("seconds") or 0)),
        "metadata": {"replayed_from": options["config"]["result_file"]},
    }
