"""정답 세트 평가(회귀 평가). 프롬프트·모델·설정을 바꿀 때마다 돌린다.

    # 가짜 LLM으로 흐름만 확인 (비용 없음)
    python eval/run_gold.py --provider fake
    # 실제 모델 (회사별 키 AI_API_KEY_OPENAI·AI_API_KEY_ANTHROPIC 필요, 비용 발생)
    python eval/run_gold.py --provider anthropic --model claude-sonnet-5-5 --prompt 1
    # 지난 결과와 비교: 점수가 떨어지면 종료 코드 1 (배포하지 않는다)
    # 사용 한도를 넘으면 그때까지의 결과를 저장하고 종료 코드 2
    python eval/run_gold.py --provider anthropic --prompt 2 --baseline eval/results/<지난 결과>.json

서비스와 같은 코드(app.coding.suggest_raw)와 같은 프롬프트 파일을 쓴다.
결과 파일(eval/results/)에는 문항 ID·예측·맞음 여부만 담고 원문은 담지 않는다.
"""
import argparse
import math
import asyncio
import json
import statistics
import sys
import time
from collections import Counter
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))

from app import coding, rules  # noqa: E402
from app.config import load_settings  # noqa: E402
from app.llm import make_client  # noqa: E402
from app.prompts import load_prompt  # noqa: E402
from app.schemas import FqEntry, Location, PopularEntry, SuggestRequest  # noqa: E402
import fq_table  # noqa: E402
from app.symbols import ROMAN  # noqa: E402

FIELDS = ("dq", "det", "fq", "pair", "cont", "p", "z", "sp", "s")
DEV_LAST = 230  # 1~6부(wb001~wb230)는 개발용, 7~8부(wb231~wb300)는 시험용
SET_FIELDS = ("det", "cont", "sp")
LABEL_FIELDS = ("dq", "fq", "z")
# 100만 토큰당 달러(입력, 출력, 캐시 읽기, 캐시 쓰기). 모르는 모델은 --price로 넣는다
# OpenAI는 공식 가격표(developers.openai.com/api/docs/pricing, 2026-12-12 확인) 기준. 캐시 쓰기 요금 없음
PRICES = {
    "claude-sonnet-5-5": (2.0, 10.0, 0.10, 2.5),
    # Haiku 5.5: 입력 10만 토큰 이하 기준(넘으면 $0.50/$2.50). 캐시 쓰기는 5분 캐시 1.25배
    "claude-haiku-5-5": (0.10, 0.50, 0.01, 0.125),
    "gpt-6.3-astra": (8.0, 40.0, 0.40, 0.0),
    "gpt-6.2-sol": (2.0, 10.0, 0.10, 0.0),
    "gpt-6.1-terra": (1.0, 5.0, 0.05, 0.0),
    "gpt-6-luna": (0.10, 0.50, 0.01, 0.0),
    "gpt-5.6-luna": (0.20, 1.20, 0.02, 0.0),
}


def load_gold(settings):
    sys.path.insert(0, str(settings.private_data_dir / "gold"))
    import gold  # private-data/gold/gold.py
    return gold, gold.load()


def to_request(it) -> SuggestRequest:
    area = it["gold"]["area"]
    if area == "W":
        loc = Location(code="W", area_codes=[], space_candidate=it["s_cand"], uncertain=False)
    else:
        code = "Dd" if area.startswith("Dd") else "D"
        loc = Location(code=code, area_codes=[area], space_candidate=it["s_cand"], uncertain=False)
    # 서비스에서는 Spring이 표시한 영역의 형태질 표 항목을 보낸다. 평가에서는 정답 영역으로 같은 목록을 만든다
    table = [FqEntry(**e) for e in fq_table.entries(it["card"], fq_table.area_codes(area, it["gold"]["s"]))]
    # 평범반응 목록도 정답 영역으로 만든다(v5 popular_list). 영역 판정 메모는 정답 세트에 위치 표시가 없어 보내지 않는다
    pops = [PopularEntry(**p) for p in fq_table.populars(it["card"], loc.code, loc.area_codes)]
    return SuggestRequest(exam_id=0, response_no=int(it["id"][2:]), card_no=ROMAN.index(it["card"]) + 1,
                          response=it["resp"], reason=it["inq"], location=loc, rotation=it.get("rot") or None,
                          fq_table=table, populars=pops)


def location_of(it) -> str:
    area = it["gold"]["area"]
    return "W" if area == "W" else ("Dd" if area.startswith("Dd") else "D")


def to_pred(out: dict) -> dict:
    """LLM 출력 → 정답 세트 비교 형식."""
    return {**{k: out[k] for k in FIELDS}, "z": None if out["z"] == "none" else out["z"]}


def alt_pred(pred: dict, field: str, value: str) -> dict:
    """대안 값(문자열)을 그 칸에 넣은 예측. 대안이 정답과 맞는지 보려고."""
    v = value.strip()
    if field in SET_FIELDS:
        val = [] if v in ("", "없음", "none", "[]") else [x.strip() for x in v.replace("/", ",").split(",") if x.strip()]
    elif field in ("pair", "p", "s"):
        val = v.lower() in ("true", "예", "1")
    elif field == "z":
        val = None if v.lower() in ("none", "없음", "") else v
    else:
        val = v
    return {**pred, field: val}


def kappa(pairs):
    """Cohen's kappa. pairs = [(정답, 예측)]"""
    n = len(pairs)
    if not n:
        return None
    po = sum(a == b for a, b in pairs) / n
    ca, cb = Counter(a for a, _ in pairs), Counter(b for _, b in pairs)
    pe = sum(ca[k] * cb.get(k, 0) for k in ca) / (n * n)
    return 1.0 if pe == 1 else (po - pe) / (1 - pe)


def prf(items):
    """목록 항목의 기호 단위 정밀도·재현율·F1(마이크로). items = [(정답 목록, 예측 목록)]"""
    if not items:  # 답이 하나도 없으면 잴 것이 없다
        return {"precision": None, "recall": None, "f1": None}
    tp = fp = fn = 0
    for g, p in items:
        g, p = set(g), set(p)
        tp += len(g & p)
        fp += len(p - g)
        fn += len(g - p)
    prec = tp / (tp + fp) if tp + fp else 1.0
    rec = tp / (tp + fn) if tp + fn else 1.0
    f1 = 2 * prec * rec / (prec + rec) if prec + rec else 0.0
    return {"precision": round(prec, 3), "recall": round(rec, 3), "f1": round(f1, 3)}


def calibration(rows, target):
    """확신도 구간별 실제 완전 일치율과, 목표 정답률을 넘는 가장 낮은 기준값(확신 낮음 기준값 후보)."""
    ok = [r for r in rows if r["pred"]]
    buckets = [(0, .5), (.5, .7), (.7, .85), (.85, 1.01)]
    table = []
    for lo, hi in buckets:
        b = [r for r in ok if lo <= r["confidence"] < hi]
        table.append({"range": f"{lo:.2f}~{min(hi, 1):.2f}", "n": len(b),
                      "exact": round(sum(r["correct"]["all"] for r in b) / len(b), 3) if b else None})
    threshold = None
    for t in sorted({r["confidence"] for r in ok}):
        above = [r for r in ok if r["confidence"] >= t]
        if above and sum(r["correct"]["all"] for r in above) / len(above) >= target:
            threshold = t
            break
    return table, threshold


async def run(args):
    s = load_settings(provider=args.provider, **({"model": args.model} if args.model else {}),
                      prompt_version=args.prompt, **({"effort": args.effort} if args.effort is not None else {}),
                      **({"max_tokens": args.max_tokens} if args.max_tokens else {}))
    gold, items = load_gold(s)
    if args.ids:
        want = set(args.ids.split(","))
        items = [it for it in items if it["id"] in want]
    if args.dev_sample:
        # 개발용(1~6부, wb001~wb230)에서 고르게 N개. 모델·설정 비교용. 시험용(7~8부)은 건드리지 않는다
        dev = [it for it in items if int(it["id"][2:]) <= DEV_LAST]
        step = len(dev) / args.dev_sample
        items = [dev[int(i * step)] for i in range(args.dev_sample)]
    if args.limit:
        items = items[:args.limit]
    prompt = load_prompt(s.prompts_dir, s.private_data_dir, s.prompt_version)
    client = make_client(s)
    sem = asyncio.Semaphore(args.concurrency)
    done = {"n": 0, "exact": 0, "fail": 0, "rechecked": 0}
    t_start = time.perf_counter()
    stopped = []  # 사용 한도를 넘은 사유. 넘은 뒤에는 남은 문항을 부르지 않는다

    def progress(row):
        """진행 상황: 10문항마다(또는 마지막) 한 줄. 결과를 기다리는 동안 눈으로 보려고 출력한다."""
        done["n"] += 1
        done["exact"] += bool(row["correct"] and row["correct"]["all"])
        done["fail"] += row["pred"] is None
        done["rechecked"] += bool(row.get("rechecked"))
        if done["n"] % 10 == 0 or done["n"] == len(items):
            print(f"[{done['n']}/{len(items)}] 완전 일치 {done['exact']}개 ({done['exact'] / done['n']:.1%}), "
                  f"실패 {done['fail']}, 다시 물음 {done['rechecked']}, 경과 {time.perf_counter() - t_start:.0f}초",
                  flush=True)
        return row

    async def one(it):
        row = await _one(it)
        return progress(row) if row else None

    async def _one(it):
        async with sem:
            if stopped:
                return None
            tr = coding.Trace()
            try:
                out, _, _ = await coding.suggest_raw(to_request(it), client, prompt, s, tr)
                pred = to_pred(out)
                row = {"id": it["id"], "card": it["card"], "pred": pred, "confidence": out["confidence"],
                       "gold": gold.gold_json(it), "correct": gold.score(pred, it), "seconds": tr.seconds,
                       "attempts": tr.attempts, "usage": tr.usage, "error": None,
                       # 버전과 상관없이 최종 답을 같은 규칙으로 검사한다(오류 종류 나누기)
                       "rule_issues": rules.check(out, it["card"], location_of(it)),
                       "rechecked": tr.rechecked,
                       # 오답 분석용 모델 근거(결과 파일은 깃에 올리지 않는다)
                       "evidence": out["evidence"]}
                if prompt.fq_table:
                    row["fq_item"], row["fq_source"] = out.get("fq_item"), out.get("fq_source")
                    row["fq_ai"] = out.get("fq_ai")
                if out.get("p_source") in ("list", "table"):  # P를 목록(v5)이나 표(12-12~)로 정했으면 모델 답도 남긴다
                    row["p_item"], row["p_ai"], row["p_source"] = out.get("p_item"), out.get("p_ai"), out.get("p_source")
                    row["p_ai_correct"] = out.get("p_ai") == it["gold"]["p"]  # 목록 없이 모델 답을 썼다면
                if prompt.cues:
                    row["cue_kinds"] = [label for label, _ in coding.cues.find(it["card"], it["resp"], it["inq"])]
                if prompt.review_hints:
                    row["uncertain"] = out.get("uncertain", [])
                    row["alternatives"] = out.get("alternatives", [])
                    row["alt_correct"] = {a["field"]: bool(gold.score(alt_pred(pred, a["field"], a["value"]), it)[a["field"]])
                                          for a in out.get("alternatives", [])}
                if tr.first is not None:  # 다시 묻기 전 첫 답의 점수(근거 먼저 효과와 다시 묻기 효과를 나눠 보려고)
                    row["correct_first"] = gold.score(to_pred(tr.first), it)
                return row
            except coding.QuotaExceeded as e:
                stopped.append(str(e))
                return None
            except coding.SuggestFailed as e:
                return {"id": it["id"], "card": it["card"], "pred": None, "confidence": None,
                        "gold": gold.gold_json(it), "correct": None, "seconds": tr.seconds,
                        "attempts": tr.attempts, "usage": tr.usage, "error": str(e),
                        "rule_issues": [], "rechecked": tr.rechecked}

    t0 = time.perf_counter()
    rows = await asyncio.gather(*(one(it) for it in items))
    wall = time.perf_counter() - t0
    return s, prompt, client, [r for r in rows if r], wall, (stopped[0] if stopped else None)


def summarize(s, prompt, client, rows, wall, args):
    ok = [r for r in rows if r["pred"]]
    n = len(rows)
    fail = n - len(ok)

    def rate(key):  # 실패한 문항은 틀린 것으로 센다
        return round(sum(r["correct"][key] for r in ok) / n, 3) if n else 0

    m = {
        "n": n, "failed": fail,
        "exact_match": rate("all"),
        "field_accuracy": {k: rate(k) for k in FIELDS + ("cont1",)},
        "prf": {k: prf([(r["gold"][k], r["pred"][k]) for r in ok]) for k in SET_FIELDS},
        "kappa": {k: (round(v, 3) if (v := kappa([(r["gold"][k] if k != "z" or r["gold"][k] is None
                                                    or r["pred"]["z"] not in (r["gold"][k] or "").split("|")
                                                    else r["pred"]["z"], r["pred"][k]) for r in ok])) is not None
                      else None) for k in LABEL_FIELDS},
    }
    m["kappa"]["s"] = round(kappa([(r["gold"]["s"], r["pred"]["s"]) for r in ok]) or 0, 3) if ok else None
    m["calibration"], m["low_confidence_threshold"] = calibration(rows, args.target)
    secs = sorted(r["seconds"] for r in rows)
    if secs:
        q = lambda p: round(secs[min(len(secs) - 1, int(p * len(secs)))], 2)  # noqa: E731
        m["seconds"] = {"p50": q(.5), "p95": q(.95), "p99": q(.99), "max": round(secs[-1], 2),
                        "wall": round(wall, 1)}
    usage = Counter()
    for r in rows:
        usage.update(r["usage"])
    m["usage"] = dict(usage)
    m["attempts"] = dict(Counter(r["attempts"] for r in rows))
    price = args.price or PRICES.get(client.model)
    if price and usage:
        cost = (usage["input"] * price[0] + usage["output"] * price[1] + usage["cache_read"] * price[2]
                + usage["cache_write"] * price[3]) / 1e6
        m["cost_usd"] = {"total": round(cost, 4), "per_response": round(cost / n, 5)}
    errors = Counter()
    for r in ok:
        for k in FIELDS:
            if not r["correct"][k]:
                errors[f"{k}@{r['card']}"] += 1
    m["top_errors"] = errors.most_common(10)

    # 검토 부담(v3~ 주 지표): 반응 하나에 임상심리사가 고쳐야 하는 칸 수. 실패한 문항은 9칸 모두 고치는 것으로 센다
    wrong_cnt = [sum(not r["correct"][k] for k in FIELDS) if r["pred"] else len(FIELDS) for r in rows]
    m["review"] = {
        "fix_per_response": round(sum(wrong_cnt) / n, 3) if n else 0,
        "at_most_one_fix": round(sum(1 for w in wrong_cnt if w <= 1) / n, 3) if n else 0,
        "item_accuracy": round(1 - sum(wrong_cnt) / (n * len(FIELDS)), 3) if n else 0,
    }
    hinted = [r for r in ok if "uncertain" in r]
    if hinted:
        wrong_f = [(r, k) for r in hinted for k in FIELDS if not r["correct"][k]]
        flagged = [(r, k) for r in hinted for k in r["uncertain"]]
        caught = [(r, k) for r, k in wrong_f if k in r["uncertain"]]
        with_alt = [(r, k) for r, k in wrong_f if k in r.get("alt_correct", {})]
        m["review"].update({
            # 표시한 칸 수, 표시하지 않았는데 틀린 칸 수(검토에서 놓칠 위험), 표시의 재현율·정밀도
            "flagged_per_response": round(len(flagged) / len(hinted), 3),
            "missed_wrong_per_response": round((len(wrong_f) - len(caught)) / len(hinted), 3),
            "flag_recall": round(len(caught) / len(wrong_f), 3) if wrong_f else None,
            "flag_precision": round(sum(1 for r, k in flagged if not r["correct"][k]) / len(flagged), 3)
            if flagged else None,
            # 틀린 칸 중 대안이 정답인 비율(클릭 한 번으로 고칠 수 있는 오답)
            "alt_fixes_wrong": round(sum(1 for r, k in with_alt if r["alt_correct"][k]) / len(wrong_f), 3)
            if wrong_f else None,
            "fix_after_alt_per_response": round(
                (len(wrong_f) - sum(1 for r, k in with_alt if r["alt_correct"][k])) / len(hinted), 3),
        })
    tabled = [r for r in ok if "fq_source" in r]
    if tabled:
        t = [r for r in tabled if r["fq_source"] == "table"]
        m["fq_table"] = {"used": len(t), "of": len(tabled),
                         "accuracy_when_used": round(sum(r["correct"]["fq"] for r in t) / len(t), 3) if t else None,
                         "accuracy_ai_only": round(sum(r["correct"]["fq"] for r in tabled if r["fq_source"] != "table")
                                                   / max(1, len(tabled) - len(t)), 3)}

    listed = [r for r in ok if "p_ai" in r]
    if listed:
        m["popular_list"] = {"of": len(listed),
                             "p_accuracy_list": round(sum(r["correct"]["p"] for r in listed) / len(listed), 3),
                             "p_accuracy_model_only": round(sum(r["p_ai_correct"] for r in listed) / len(listed), 3)}

    # 오답 나누기: 규칙 위반(프로그램이 잡을 수 있음) / 뜻 판단 오류(규칙은 맞지만 정답과 다름, 프로그램이 못 잡음)
    wrong = [r for r in ok if not r["correct"]["all"]]
    rule_wrong = [r for r in wrong if r["rule_issues"]]
    rule_kinds = Counter(i.split("(")[0].strip() for r in ok for i in r["rule_issues"])
    m["errors_by_kind"] = {
        "wrong": len(wrong),
        "rule_violation": len(rule_wrong),
        "semantic": len(wrong) - len(rule_wrong),
        "rule_violation_rate": round(sum(1 for r in ok if r["rule_issues"]) / n, 3) if n else 0,
        "top_rule_issues": rule_kinds.most_common(5),
    }
    # 규칙 위반으로 다시 물은 결과
    re_rows = [r for r in ok if r.get("rechecked")]
    if re_rows:
        first_all = {r["id"]: (r.get("correct_first") or r["correct"])["all"] for r in ok}
        m["recheck"] = {
            "rechecked": len(re_rows),
            "fixed": sum(1 for r in re_rows if not r["rule_issues"]),
            "became_correct": sum(1 for r in re_rows if r["correct"]["all"] and not first_all[r["id"]]),
            "became_wrong": sum(1 for r in re_rows if not r["correct"]["all"] and first_all[r["id"]]),
            "exact_match_before": round(sum(first_all.values()) / n, 3) if n else 0,
        }
    meta = {"at": datetime.now().isoformat(timespec="seconds"), "provider": s.provider, "model": client.model,
            "effort": s.effort, "prompt_version": prompt.version, "prompt_fingerprint": prompt.fingerprint,
            "gold_ids": [r["id"] for r in rows], "note": args.note}
    return {"meta": meta, "metrics": m, "rows": rows}


def sign_test_p(up: int, down: int) -> float:
    """같은 문항 짝 비교(맥니마 정확 검정 = 부호 검정)의 양측 p값."""
    n = up + down
    if n == 0:
        return 1.0
    k = min(up, down)
    return min(1.0, 2 * sum(math.comb(n, i) for i in range(k + 1)) / 2 ** n)


def compare(cur, base_path, alpha=0.05):
    """지난 결과와 같은 문항끼리 비교. 완전 일치율이나 항목 정확도가 **통계적으로 의미 있게**(p < alpha) 떨어지면
    True(=배포 금지). 300문항에서 1~3%p 오르내림은 우연 범위라, 숫자만 떨어졌다고 막지 않는다."""
    base = json.loads(Path(base_path).read_text(encoding="utf-8"))
    if base["meta"]["gold_ids"] != cur["meta"]["gold_ids"]:
        print("참고: 두 결과의 문항 목록이 다릅니다. 겹치는 문항끼리만 비교합니다.")
    bm, cm = base["metrics"], cur["metrics"]
    print(f"\n[지난 결과와 비교] 기준: {base['meta']['model']} v{base['meta']['prompt_version']} ({base['meta']['at']})")
    base_rows = {r["id"]: r for r in base["rows"]}
    pairs = [(base_rows[r["id"]], r) for r in cur["rows"] if r["id"] in base_rows]

    def hit(row, k):
        return bool(row.get("correct") and row["correct"][k])

    worse = False
    print(f"  항목: 지난 → 이번 (같은 문항 중 좋아짐/나빠짐, p값)  ▼▲는 p < {alpha}")
    n_pairs = len(pairs) or 1
    for k, name in [("all", "완전 일치")] + [(f, f) for f in FIELDS]:
        # 문항 수가 달라도(예: 300 vs 개발용 60) 같은 문항끼리의 정답률을 보여 준다
        a = sum(hit(x, k) for x, _ in pairs) / n_pairs
        b = sum(hit(y, k) for _, y in pairs) / n_pairs
        up = sum(1 for x, y in pairs if not hit(x, k) and hit(y, k))
        down = sum(1 for x, y in pairs if hit(x, k) and not hit(y, k))
        pv = sign_test_p(up, down)
        mark = ""
        if pv < alpha:
            mark = "  ▲" if up > down else "  ▼"
            worse = worse or down > up
        print(f"  {name:8s} {a:.1%} → {b:.1%}  (+{up}/-{down}, p={pv:.3f}){mark}")
    wc = lambda row: sum(not hit(row, f) for f in FIELDS)  # noqa: E731
    fa = sum(wc(x) for x, _ in pairs) / n_pairs
    fb = sum(wc(y) for _, y in pairs) / n_pairs
    print(f"  반응당 고칠 칸 {fa:.2f} → {fb:.2f}개 (같은 문항 기준, 낮을수록 좋음)")
    be, ce = bm.get("errors_by_kind"), cm.get("errors_by_kind")
    if be and ce:
        print(f"  규칙 위반 오답 {be['rule_violation']} → {ce['rule_violation']}, "
              f"뜻 판단 오류 {be['semantic']} → {ce['semantic']}")
    if "cost_usd" in bm and "cost_usd" in cm:
        print(f"  반응당 비용 ${bm['cost_usd']['per_response']} → ${cm['cost_usd']['per_response']}")
    if "seconds" in bm and "seconds" in cm:
        print(f"  반응당 시간 p50 {bm['seconds']['p50']}s → {cm['seconds']['p50']}s, "
              f"p95 {bm['seconds']['p95']}s → {cm['seconds']['p95']}s")
    broke = [r["id"] for r in cur["rows"] if base_rows.get(r["id"], {}).get("correct", {}) and
             base_rows[r["id"]]["correct"].get("all") and not (r["correct"] or {}).get("all")]
    if broke:
        print(f"  새로 틀린 문항: {', '.join(broke)}")
    return worse


def main():
    ap = argparse.ArgumentParser(description="정답 세트 평가")
    ap.add_argument("--provider", default=None, help="anthropic | openai | fake (기본: .env의 AI_PROVIDER)")
    ap.add_argument("--model")
    ap.add_argument("--prompt", type=int, default=1, help="프롬프트 버전")
    ap.add_argument("--effort")
    ap.add_argument("--ids", help="쉼표로 구분한 문항 ID만 (예: wb003,wb017)")
    ap.add_argument("--limit", type=int)
    ap.add_argument("--dev-sample", type=int, help="개발용(1~6부)에서 고르게 N문항 (모델·설정 비교용)")
    ap.add_argument("--max-tokens", type=int, help="출력 최대 토큰 (생각 토큰 포함). 기본: AI_MAX_TOKENS")
    ap.add_argument("--concurrency", type=int, default=5)
    ap.add_argument("--target", type=float, default=0.8, help="확신 낮음 기준값을 고를 때 목표 정답률")
    ap.add_argument("--price", type=float, nargs=4, metavar=("IN", "OUT", "CACHE_READ", "CACHE_WRITE"),
                    help="100만 토큰당 달러")
    ap.add_argument("--baseline", help="비교할 지난 결과 파일")
    ap.add_argument("--note", default="", help="이번에 바꾼 것 (변경 기록용)")
    args = ap.parse_args()
    sys.stdout.reconfigure(encoding="utf-8", line_buffering=True)
    print("평가 시작 (10문항마다 진행 상황을 출력합니다)", flush=True)

    s, prompt, client, rows, wall, stopped = asyncio.run(run(args))
    if stopped and not rows:
        print(f"사용 한도를 넘어 한 문항도 재지 못했습니다: {stopped}")
        sys.exit(2)
    res = summarize(s, prompt, client, rows, wall, args)
    m = res["metrics"]
    if stopped:
        res["meta"]["stopped"] = stopped
    out_dir = HERE / "results"
    out_dir.mkdir(exist_ok=True)
    name = f"{datetime.now():%Y%m%d-%H%M%S}_{s.provider}_{client.model}_v{prompt.version}{'_partial' if stopped else ''}.json"
    (out_dir / name).write_text(json.dumps(res, ensure_ascii=False, indent=1), encoding="utf-8")

    print(f"모델 {client.model} / 프롬프트 v{prompt.version} ({prompt.fingerprint}) / 문항 {m['n']}개, 실패 {m['failed']}개")
    rv = m["review"]
    print(f"[주 지표] 반응당 고칠 칸 {rv['fix_per_response']}개 / 1칸 이하만 고치면 되는 반응 {rv['at_most_one_fix']:.1%} "
          f"/ 칸 평균 정확도 {rv['item_accuracy']:.1%}")
    pct = lambda v: "-" if v is None else f"{v:.1%}"  # noqa: E731
    if "flagged_per_response" in rv:
        print(f"[검토 도움] 표시한 칸 {rv['flagged_per_response']}개/반응, 표시 안 했는데 틀린 칸 "
              f"{rv['missed_wrong_per_response']}개/반응, 틀린 칸 중 표시 {pct(rv['flag_recall'])}, "
              f"표시한 칸 중 실제 틀림 {pct(rv['flag_precision'])}, 대안으로 바로 고쳐지는 오답 {pct(rv['alt_fixes_wrong'])}, "
              f"대안 클릭 후 남는 고칠 칸 {rv['fix_after_alt_per_response']}개/반응")
    if "fq_table" in m:
        ft = m["fq_table"]
        print(f"[형태질 표] 표로 정함 {ft['used']}/{ft['of']}, 그때 형태질 정확도 {ft['accuracy_when_used']}, "
              f"모델이 직접 정한 경우 {ft['accuracy_ai_only']}")
    if "popular_list" in m:
        pl = m["popular_list"]
        print(f"[평범반응 목록] P 정확도: 목록으로 정함 {pl['p_accuracy_list']:.1%} / 모델 답 그대로였다면 "
              f"{pl['p_accuracy_model_only']:.1%} ({pl['of']}문항)")
    print(f"완전 일치율 {m['exact_match']:.1%}")
    print("항목별 정확도: " + ", ".join(f"{k} {v:.0%}" for k, v in m["field_accuracy"].items()))
    f1 = {k: "-" if v["f1"] is None else f"{v['f1']:.2f}" for k, v in m["prf"].items()}
    print("목록 항목 F1: " + ", ".join(f"{k} {v}" for k, v in f1.items()))
    print("kappa: " + ", ".join(f"{k} {v}" for k, v in m["kappa"].items()))
    print("확신도 구간별 완전 일치율: " + ", ".join(f"{c['range']} {c['exact']}({c['n']})" for c in m["calibration"]))
    print(f"확신 낮음 기준값 후보(목표 {args.target:.0%}): {m['low_confidence_threshold']}")
    if "seconds" in m:
        print(f"걸린 시간(반응 1개): p50 {m['seconds']['p50']}s, p95 {m['seconds']['p95']}s, p99 {m['seconds']['p99']}s")
    if "cost_usd" in m:
        print(f"비용: 총 ${m['cost_usd']['total']} (반응당 ${m['cost_usd']['per_response']})")
    print(f"많이 틀린 항목@카드: {m['top_errors']}")
    e = m["errors_by_kind"]
    print(f"오답 {e['wrong']}개 = 규칙 위반 {e['rule_violation']}개 + 뜻 판단 오류 {e['semantic']}개 "
          f"(최종 답 규칙 위반율 {e['rule_violation_rate']:.1%}) / 많은 위반: {e['top_rule_issues']}")
    if "recheck" in m:
        rc = m["recheck"]
        print(f"규칙 위반으로 다시 물음 {rc['rechecked']}건: 위반 해결 {rc['fixed']}건, "
              f"틀림→맞음 {rc['became_correct']}건, 맞음→틀림 {rc['became_wrong']}건 / "
              f"다시 묻기 전 완전 일치율 {rc['exact_match_before']:.1%}")
    print(f"결과 파일: eval/results/{name}")
    print("\n변경 기록 표에 붙일 줄:")
    print(f"| v{prompt.version} | {datetime.now():%Y-%m-%d} | {args.note} | | {m['exact_match']:.1%} | "
          f"{f1['det']} | {f1['sp']} | | | "
          f"{('$' + str(m['cost_usd']['per_response'])) if 'cost_usd' in m else ''} | |")

    if stopped:
        print(f"\n사용 한도를 넘어 {len(rows)}문항까지만 쟀습니다: {stopped}\n위 숫자는 일부 결과라 기준과 비교하지 않습니다.")
        sys.exit(2)

    if args.baseline and compare(res, args.baseline):
        print("\n점수가 통계적으로 의미 있게 떨어진 항목이 있습니다. 이 버전은 배포하지 않습니다.")
        sys.exit(1)


if __name__ == "__main__":
    main()
