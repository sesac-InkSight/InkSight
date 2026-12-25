"""모든 결과 파일을 지금 채점·프로그램 규칙으로 다시 재서 표로 낸다(모델 호출 없음, 파일 저장 없음).
    ../.venv/Scripts/python version_table.py > 결과.json   (ai-server/eval 폴더에서)

버전별 결과 기록지(문서 폴더 1_기획서/261213_AI 부호화 평가 결과 기록지.md)의 숫자를 만든 스크립트.
칸 정확도 = 맞은 칸 / (문항 × 9칸). 실패한 응답은 9칸 모두 틀린 것으로 센다(칸별 정확도는 실패 제외).
"""
import json
import statistics as st
import sys
from pathlib import Path

EVAL = Path.cwd()
sys.path.insert(0, str(EVAL.parent))
sys.path.insert(0, str(EVAL))

import rescore as R  # noqa: E402  (rescore 모듈 함수만 쓰고, 파일 쓰기는 안 함)
from run_gold import FIELDS  # noqa: E402

SETS = {}


def rescore_rows(data):
    prompt = R.load_prompt(R.S.prompts_dir, R.S.private_data_dir, data["meta"]["prompt_version"])
    out_rows = {}
    for r in data["rows"]:
        if r["pred"] is None:
            out_rows[r["id"]] = None
            continue
        it = R.BY_ID[r["id"]]
        out = {**r["pred"], "z": r["pred"]["z"] or "none", "fq_item": r.get("fq_item"),
               "confidence": r.get("confidence")}
        if r.get("fq_source") == "table" and r.get("fq_ai"):
            out["fq"] = r["fq_ai"]
        if r.get("p_source") == "list" or prompt.popular_list:
            pass
        elif r.get("p_ai") is not None:
            out["p"] = r["p_ai"]
        req = R.to_request(it)
        if prompt.fq_table:
            out = R.coding.apply_fq_table(out, req, prompt.fq_rotation, prompt.fq_lowest)
        if not prompt.popular_list:
            out = R.coding.apply_popular_table(out, req)
        out_rows[r["id"]] = R.GOLD.score(R.to_pred(out), it)
    return out_rows


def summary(correct, ids):
    cs = [correct.get(i) for i in ids]
    n = len(cs)
    wrong = [len(FIELDS) if c is None else sum(not c[f] for f in FIELDS) for c in cs]
    ok = [c for c in cs if c is not None]
    return {
        "n": n,
        "fix": round(sum(wrong) / n, 3),
        "item": round(1 - sum(wrong) / (n * len(FIELDS)), 3),
        "exact": round(sum(w == 0 for w in wrong) / n, 3),
        "fields": {f: round(st.mean(c[f] for c in ok), 3) for f in FIELDS},
    }


RES = EVAL / "results"
dev60 = None
rows = []
for p in sorted(RES.glob("*.json")):
    d = json.loads(p.read_text(encoding="utf-8"))
    m = d["meta"]
    if m["provider"] == "fake":
        continue
    ids = m["gold_ids"]
    if len(ids) == 60:
        dev60 = ids
    orig = {r["id"]: r["correct"] if r["pred"] is not None else None for r in d["rows"]}
    now = rescore_rows(d)
    rows.append((p.name, m, ids, orig, now))

out = []
for name, m, ids, orig, now in rows:
    rec = {"file": name, "v": m["prompt_version"], "model": m["model"], "effort": m["effort"], "set": len(ids),
           "orig": summary(orig, ids), "now": summary(now, ids)}
    if len(ids) == 300 and dev60:
        rec["now_dev60"] = summary(now, dev60)
    out.append(rec)

print(json.dumps(out, ensure_ascii=False))
