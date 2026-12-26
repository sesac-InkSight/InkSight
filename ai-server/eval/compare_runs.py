"""같은 문항을 여러 번 돌린 결과끼리 평균 내 비교한다(모델 호출 없음).

60문항 한 번은 같은 설정에서도 칸 30개가 뒤집혀(12-12 측정) 작은 차이를 가를 수 없다. 그래서 버전마다 2~3번 돌리고,
문항마다 "고칠 칸 수"의 평균을 낸 뒤 같은 문항끼리 짝지어 비교한다(부호 검정).

    ../.venv/Scripts/python compare_runs.py --a 기준1.json 기준2.json --b 새1.json 새2.json

채점 규칙이 바뀌었으면 기준 결과는 rescore.py로 다시 채점한 파일(results/rescored/)을 쓴다.
"""
import argparse
import json
import statistics as st
from collections import Counter
from pathlib import Path

from run_gold import FIELDS, sign_test_p


CRIT = ("DV", "DR", "INCOM", "FABCOM", "ALOG", "CONTAM")
# score-spec.md 3.6의 WSum6 가중치
W6 = {"DV1": 1, "DV2": 2, "INCOM1": 2, "INCOM2": 4, "DR1": 3, "DR2": 6, "FABCOM1": 4, "FABCOM2": 7, "ALOG": 5,
      "CONTAM": 7}


def review_stats(runs, ids):
    """검토 도움 지표(12-12). 정답이 하나로 갈리지 않는 칸이 있으므로 "맞혔나"와 함께
    "틀린 칸을 확인 필요로 표시했나"를 본다.
    - 놓친 오류: 틀렸는데 확인 필요 표시도 없는 칸 비율(임상가가 그냥 넘길 위험)
    - 표시 비율: 확인 필요로 표시한 칸 비율(너무 많으면 쓸모없음)
    - 대안 적중: 틀린 칸 중 AI가 낸 대안이 정답인 비율"""
    cells = missed = flagged = wrong = alt_hit = 0
    for run in runs:
        for i in ids:
            r = run[i]
            if r.get("failed"):  # 답이 아예 없으면 임상가가 모르고 넘길 수 없다
                continue
            if "uncertain" not in r:
                return None
            for f in FIELDS:
                cells += 1
                fl = f in r["uncertain"]
                flagged += fl
                if not r["correct"][f]:
                    wrong += 1
                    missed += not fl
                    alt_hit += bool(r.get("alt_correct", {}).get(f))
    if not cells:
        return None
    return {"missed": missed / cells, "flag": flagged / cells, "alt": alt_hit / wrong if wrong else 0.0}


def special_stats(runs, ids):
    """특수점수 세부: 인지 특수점수(Sum6) 있음/없음을 잡는지, 코드별 빠뜨림, 반응당 WSum6 차이"""
    tp = fn = fp = tn = 0
    miss, extra, w6 = Counter(), Counter(), []
    for run in runs:
        for i in ids:
            r = run[i]
            g, p = set(r["gold"]["sp"]), set(r["pred"]["sp"])
            gc, pc = any(x.startswith(CRIT) for x in g), any(x.startswith(CRIT) for x in p)
            tp += gc and pc
            fn += gc and not pc
            fp += pc and not gc
            tn += not gc and not pc
            miss.update(g - p)
            extra.update(p - g)
            w6.append(abs(sum(W6.get(x, 0) for x in g) - sum(W6.get(x, 0) for x in p)))
    n = len(runs)
    return {"recall": tp / (tp + fn) if tp + fn else 0.0, "precision": tp / (tp + fp) if tp + fp else 0.0,
            "with": (tp + fn) / n, "w6": st.mean(w6), "miss": {k: v / n for k, v in miss.most_common(8)},
            "extra": {k: v / n for k, v in extra.most_common(5)}}


def load(paths):
    runs = []
    for p in paths:
        rows = json.loads(Path(p).read_text(encoding="utf-8"))["rows"]
        # 답을 못 낸 문항도 남긴다. 빼면 자주 실패하는 버전이 좋아 보인다. run_gold.py처럼 9칸 모두 틀린 것으로 센다
        runs.append({r["id"]: r if r["pred"] is not None else
                     {**r, "failed": True, "pred": {"sp": [], "cont": []}, "correct": dict.fromkeys(FIELDS, False)}
                     for r in rows})
    ids = set.intersection(*(set(r) for r in runs))
    return runs, ids


def per_item(runs, ids):
    """문항마다 고칠 칸 수 평균, 칸별 정답률 평균"""
    fix = {i: st.mean(sum(not run[i]["correct"][f] for f in FIELDS) for run in runs) for i in ids}
    field = {f: st.mean(run[i]["correct"][f] for run in runs for i in ids) for f in FIELDS}
    return fix, field


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--a", nargs="+", required=True, help="기준 결과 파일들")
    ap.add_argument("--b", nargs="+", required=True, help="새 결과 파일들")
    args = ap.parse_args()
    ra, ia = load(args.a)
    rb, ib = load(args.b)
    ids = ia & ib
    fa, ca = per_item(ra, ids)
    fb, cb = per_item(rb, ids)
    up = sum(fb[i] < fa[i] for i in ids)
    down = sum(fb[i] > fa[i] for i in ids)
    print(f"같은 문항 {len(ids)}개, 기준 {len(ra)}번 / 새 {len(rb)}번 평균")
    print(f"반응당 고칠 칸: {st.mean(fa.values()):.3f} → {st.mean(fb.values()):.3f} "
          f"(좋아진 문항 {up} / 나빠진 문항 {down}, 부호 검정 p={sign_test_p(up, down):.3f})")
    print(f"1칸 이하만 고칠 반응: {st.mean(v <= 1 for v in fa.values()):.1%} → {st.mean(v <= 1 for v in fb.values()):.1%}")
    print("칸별 정답률(여러 번 평균):")
    for f in FIELDS:
        # 칸마다 문항 단위 짝 비교: 문항의 평균 정답률이 오르면 +, 내리면 -
        pa = {i: st.mean(run[i]["correct"][f] for run in ra) for i in ids}
        pb = {i: st.mean(run[i]["correct"][f] for run in rb) for i in ids}
        u, d = sum(pb[i] > pa[i] for i in ids), sum(pb[i] < pa[i] for i in ids)
        flag = " ▲" if u > d and sign_test_p(u, d) < 0.05 else (" ▼" if d > u and sign_test_p(u, d) < 0.05 else "")
        print(f"  {f:5} {ca[f]:.1%} → {cb[f]:.1%}  (+{u}/-{d}, p={sign_test_p(u, d):.3f}){flag}")
    ida = Counter(c for run in ra for i in ids for c in run[i]["pred"]["cont"] if c == "Id")["Id"] / len(ra)
    idb = Counter(c for run in rb for i in ids for c in run[i]["pred"]["cont"] if c == "Id")["Id"] / len(rb)
    sa, sb = special_stats(ra, ids), special_stats(rb, ids)
    print(f"특수점수 세부 (인지 특수점수가 정답에 있는 문항 {sa['with']:.0f}개):")
    print(f"  인지 특수점수 잡음(재현율): {sa['recall']:.1%} → {sb['recall']:.1%}, "
          f"붙인 것 중 맞음(정밀도): {sa['precision']:.1%} → {sb['precision']:.1%}")
    print(f"  반응당 WSum6 차이 평균: {sa['w6']:.2f} → {sb['w6']:.2f}")
    print(f"  빠뜨린 코드(한 번 평균): {sa['miss']} → {sb['miss']}")
    print(f"  잘못 붙인 코드(한 번 평균): {sa['extra']} → {sb['extra']}")
    va, vb = review_stats(ra, ids), review_stats(rb, ids)
    if va and vb:
        print("검토 도움 지표 (칸 단위):")
        print(f"  놓친 오류(틀렸는데 표시 없음): {va['missed']:.1%} → {vb['missed']:.1%}")
        print(f"  확인 필요 표시 비율: {va['flag']:.1%} → {vb['flag']:.1%}")
        print(f"  틀린 칸 중 대안이 정답: {va['alt']:.1%} → {vb['alt']:.1%}")
    print(f"내용에 Id를 쓴 횟수(한 번 평균): {ida:.1f} → {idb:.1f}")
    usage = lambda runs: st.mean(sum(r["usage"].get("output", 0) for r in run.values()) / len(run) for run in runs)
    secs = lambda runs: st.median(r["seconds"] for run in runs for r in run.values())
    print(f"출력 토큰(반응당): {usage(ra):.0f} → {usage(rb):.0f}, 시간 p50: {secs(ra):.1f}초 → {secs(rb):.1f}초")


if __name__ == "__main__":
    main()
