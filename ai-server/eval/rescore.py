"""저장된 평가 결과를 다시 채점한다(모델을 다시 부르지 않음, 비용 없음).

채점 규칙(private-data/gold/gold.py)이나 프로그램 규칙(app/coding.py의 표 적용)이 바뀌었을 때, 지난 결과를
지금 규칙으로 다시 재서 같은 잣대로 비교하려고 쓴다. 저장된 모델 답(형태질은 표를 적용하기 전 값)에
지금 서비스 코드의 프로그램 규칙을 그대로 다시 적용한다.

    ../.venv/Scripts/python rescore.py results/파일.json [...]

결과는 results/rescored/에 같은 이름으로 저장한다. 원본은 건드리지 않는다.
"""
import json
import statistics as st
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

from app import coding  # noqa: E402
from app.config import load_settings  # noqa: E402
from app.prompts import load_prompt  # noqa: E402
from run_gold import FIELDS, load_gold, to_pred, to_request  # noqa: E402

S = load_settings(provider="fake")
GOLD, ITEMS = load_gold(S)
BY_ID = {it["id"]: it for it in ITEMS}


def fixes(correct_list):
    return round(st.mean(sum(not c[f] for f in FIELDS) for c in correct_list), 3)


def reapply(r: dict, it: dict, prompt) -> dict:
    """저장된 답에 지금 프로그램 규칙을 다시 적용한 모델 출력."""
    out = {**r["pred"], "z": r["pred"]["z"] or "none", "fq_item": r.get("fq_item"),
           "confidence": r.get("confidence")}
    if r.get("fq_source") == "table" and r.get("fq_ai"):
        out["fq"] = r["fq_ai"]  # 표를 적용하기 전 모델의 형태질
    if r.get("p_source") == "list" or prompt.popular_list:
        pass  # v5: 모델이 목록 번호로 정한 P는 그대로
    elif r.get("p_ai") is not None:
        out["p"] = r["p_ai"]
    req = to_request(it)
    if prompt.fq_table:
        out = coding.apply_fq_table(out, req, prompt.fq_rotation, prompt.fq_lowest)
    if not prompt.popular_list:
        out = coding.apply_popular_table(out, req)
    return out


def rescore(path: Path) -> dict:
    data = json.loads(path.read_text(encoding="utf-8"))
    prompt = load_prompt(S.prompts_dir, S.private_data_dir, data["meta"]["prompt_version"])
    old, score_only, full, rows = [], [], [], []
    for r in data["rows"]:
        if r["pred"] is None:
            rows.append(r)
            continue
        it = BY_ID[r["id"]]
        old.append(r["correct"])
        score_only.append(GOLD.score(r["pred"], it))
        out = reapply(r, it, prompt)
        pred = to_pred(out)
        c = GOLD.score(pred, it)
        full.append(c)
        rows.append({**r, "pred": pred, "gold": GOLD.gold_json(it), "correct": c,
                     "fq_source": out.get("fq_source", r.get("fq_source")), "p_source": out.get("p_source"),
                     "p_ai": out.get("p_ai", r.get("p_ai"))})
    summary = {"before": fixes(old), "scoring_fixed": fixes(score_only), "with_program_rules": fixes(full),
               "field_accuracy": {f: round(st.mean(c[f] for c in full), 3) for f in FIELDS}}
    out_dir = path.parent / "rescored"
    out_dir.mkdir(exist_ok=True)
    data["meta"]["rescored"] = {"note": "12-12 채점(Z 숫자) 고침 + 프로그램 규칙(P 표 판정, 형태질 방향) 다시 적용",
                                **summary}
    data["rows"] = rows
    (out_dir / path.name).write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
    return summary


if __name__ == "__main__":
    for a in sys.argv[1:]:
        p = Path(a)
        m = json.loads(p.read_text(encoding="utf-8"))["meta"]
        s = rescore(p)
        print(f"{p.name}: v{m['prompt_version']} {m['model']} {len(m.get('gold_ids', []))}문항 | 고칠 칸 "
              f"{s['before']} → 채점 고침 {s['scoring_fixed']} → +프로그램 규칙 {s['with_program_rules']}")
