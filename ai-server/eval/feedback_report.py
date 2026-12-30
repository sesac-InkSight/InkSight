"""사용 기록(ai_feedback) 오류 분석 — 데이터 플라이휠의 1단계(오류 분석)와 3단계(few-shot 후보).

    # 관리자 > AI 정확도 화면의 [기록 내려받기]로 받은 파일을 넣는다
    python eval/feedback_report.py --file ai-feedback.jsonl [--since 2027-01-01] [--prompt 1]

만드는 것 (eval/out/, GitHub에 올리지 않음):
- feedback-report.md: 수락률, 항목별·카드별 수정률, 자주 고친 방향(AI 값 → 확정 값), 확신도별 수락률, 사람별 비중
- fewshot-candidates.jsonl: 고쳐서 확정한 사례. 같은 방향으로 고친 사람이 많은 것부터.
  "why"는 비어 있다. 전문가가 확인하고 이유를 쓴 것만 프롬프트 few-shot이나 정답 세트에 넣는다.
  가린 원문도 자동 가리기가 완벽하지 않으므로 넣기 전에 사람이 다시 확인한다.

지킬 것(부호 추천 Agent 6-2): 한 번에 하나만 바꾸고, 바꾼 프롬프트는 run_gold.py --baseline으로 점수가 떨어지지 않는지 본다.
"""
import argparse
import json
import sys
from collections import Counter, defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import codes  # noqa: E402

CONF_BUCKETS = [(0, .5), (.5, .7), (.7, .85), (.85, 1.01)]


def load(path, since=None, prompt=None, model=None):
    rows = []
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        r = json.loads(line)
        if since and (r.get("created_at") or "") < since:
            continue
        if prompt is not None and str(r.get("prompt_version")) != prompt:  # 12-29 전에 내려받은 파일은 숫자다
            continue
        if model and r.get("ai_model") != model:
            continue
        rows.append(r)
    # [다시 고치기] 뒤 다시 확정하면 같은 반응이 여러 줄이다. 반응마다 마지막 줄만 센다
    last = {}
    for r in sorted(rows, key=lambda r: (r.get("created_at") or "", r.get("feedback_id") or 0)):
        key = r.get("coding_id") or (r.get("exam_id"), r.get("response_no"))
        last[key] = r
    return [r for r in last.values() if r.get("ai_code")]


def pct(a, b):
    return f"{a / b:.0%} ({a}/{b})" if b else "-"


def value(f, v):
    if isinstance(v, list):
        return ".".join(v) if f == "det" else ",".join(v) or "없음"
    if v is None:
        return "없음"
    return str(v)


def analyze(rows):
    n = len(rows)
    rep = {"n": n}
    for r in rows:
        r["_ai"], r["_final"] = codes.parse(r["ai_code"]), codes.parse(r["code"])
        r["_diff"] = [] if not r.get("is_modified") else codes.diff(r["_ai"], r["_final"])
    rep["accepted"] = sum(not r.get("is_modified") for r in rows)
    rep["field"] = Counter(f for r in rows for f in r["_diff"])
    by_card = defaultdict(lambda: [0, 0])
    for r in rows:
        by_card[r.get("card_no")][0] += bool(r.get("is_modified"))
        by_card[r.get("card_no")][1] += 1
    rep["card"] = dict(sorted(by_card.items(), key=lambda kv: kv[0] or 0))
    by_ver = defaultdict(lambda: [0, 0])
    for r in rows:
        k = f"{r.get('ai_model')} v{r.get('prompt_version')}"
        by_ver[k][0] += not r.get("is_modified")
        by_ver[k][1] += 1
    rep["version"] = dict(by_ver)
    conf = []
    for lo, hi in CONF_BUCKETS:
        b = [r for r in rows if r.get("confidence") is not None and lo <= r["confidence"] < hi]
        conf.append((f"{lo:.2f}~{min(hi, 1):.2f}", sum(not r.get("is_modified") for r in b), len(b)))
    rep["confidence"] = conf
    rep["rule_issue_rate"] = (sum((r.get("rule_issues") or 0) > 0 for r in rows), n)
    # 자주 고친 방향: (항목, AI 값, 확정 값) → 사람 수, 건수
    directions = defaultdict(lambda: {"count": 0, "users": set(), "cards": Counter()})
    for r in rows:
        for f in r["_diff"]:
            if f == "읽기 실패":
                continue
            key = (f, value(f, r["_ai"][f]), value(f, r["_final"][f]))
            d = directions[key]
            d["count"] += 1
            d["users"].add(r.get("user_id"))
            d["cards"][r.get("card_no")] += 1
            r.setdefault("_dir_keys", []).append(key)
    rep["directions"] = directions
    users = Counter(r.get("user_id") for r in rows)
    rep["users"] = users
    return rep


def write_report(rep, rows, out: Path, args):
    n = rep["n"]
    L = [f"# AI 부호 제안 사용 기록 분석", "",
         f"- 기준: 반응마다 마지막 확정 {n}건" + (f", {args.since} 이후" if args.since else "")
         + (f", 프롬프트 v{args.prompt}" if args.prompt is not None else ""),
         f"- 수락률(고치지 않고 확정): {pct(rep['accepted'], n)} — 수락률은 진짜 정확도가 아니다(틀린 답도 수락될 수 있음). 정답 세트 점수와 함께 본다.",
         f"- 규칙 불일치가 있었던 비율: {pct(*rep['rule_issue_rate'])}", "",
         "## 모델·프롬프트 버전별 수락률", "", "| 버전 | 수락률 |", "|---|---|"]
    L += [f"| {k} | {pct(a, b)} |" for k, (a, b) in rep["version"].items()]
    L += ["", "## 항목별 수정률", "", "| 항목 | 고친 비율 |", "|---|---|"]
    L += [f"| {codes.FIELD_NAMES.get(f, f)} | {pct(c, n)} |" for f, c in rep["field"].most_common()]
    L += ["", "## 카드별 수정률", "", "| 카드 | 고친 비율 |", "|---|---|"]
    L += [f"| {k} | {pct(a, b)} |" for k, (a, b) in rep["card"].items()]
    L += ["", "## 확신도별 수락률 (\"높음\"이 실제로 더 많이 수락되는지)", "", "| 확신도 | 수락률 |", "|---|---|"]
    L += [f"| {rng} | {pct(a, b)} |" for rng, a, b in rep["confidence"]]
    L += ["", "## 자주 고친 방향 (규칙 설명 보강·few-shot의 근거)", "",
          "| 항목 | AI 값 | 확정 값 | 건수 | 고친 사람 수 | 많이 나온 카드 |", "|---|---|---|---|---|---|"]
    top = sorted(rep["directions"].items(), key=lambda kv: (-len(kv[1]["users"]), -kv[1]["count"]))[:20]
    for (f, a, b), d in top:
        cards = ", ".join(f"{c}({k})" for c, k in d["cards"].most_common(3))
        L.append(f"| {codes.FIELD_NAMES.get(f, f)} | {a} | {b} | {d['count']} | {len(d['users'])} | {cards} |")
    L += ["", "## 사람별 비중 (한두 사람의 습관이 옮겨 가지 않게)", ""]
    for u, c in rep["users"].most_common():
        warn = " ← 절반 넘음, 이 사람의 수정은 따로 확인" if n and c / n > .5 and len(rep["users"]) > 1 else ""
        L.append(f"- 사용자 {u}: {pct(c, n)}{warn}")
    L += ["", "## 다음 할 일 (한 번에 하나만)", "",
          "1. 위 \"자주 고친 방향\" 맨 위 한 가지를 고른다.",
          "2. 프로그램 규칙으로 정할 수 있으면 Spring RuleChecker로 옮긴다. 아니면 프롬프트 규칙 설명을 보강하거나, fewshot-candidates.jsonl에서 전문가가 확인한 사례를 few-shot으로 넣어 새 버전(coding-v{N+1}.md)을 만든다.",
          "3. `python eval/run_gold.py --prompt N+1 --baseline <지난 결과>`로 점수가 떨어지지 않는지 본다. 떨어지면 배포하지 않는다.",
          "4. prompts/CHANGELOG.md 변경 기록 표에 한 줄 남기고, AI_PROMPT_VERSION을 올려 배포한다."]
    (out / "feedback-report.md").write_text("\n".join(L) + "\n", encoding="utf-8")


def write_candidates(rep, rows, out: Path):
    dirs = rep["directions"]
    cands = []
    for r in rows:
        if not r.get("is_modified") or r["_final"] is None:
            continue
        keys = r.get("_dir_keys", [])
        support = max((len(dirs[k]["users"]) for k in keys), default=0)
        cands.append({
            "support_users": support,
            "card": r.get("card_no"),
            "response_masked": r.get("response_masked"),
            "reason_masked": r.get("reason_masked"),
            "wrong": r["ai_code"],
            "right": r["code"],
            "changed": [codes.FIELD_NAMES.get(f, f) for f in r["_diff"]],
            "why": "",
            "expert_checked": False,
            "ai_model": r.get("ai_model"), "prompt_version": r.get("prompt_version"),
            "feedback_id": r.get("feedback_id"),
        })
    cands.sort(key=lambda c: (-c["support_users"], c["card"] or 0))
    with (out / "fewshot-candidates.jsonl").open("w", encoding="utf-8") as f:
        for c in cands:
            f.write(json.dumps(c, ensure_ascii=False) + "\n")
    return len(cands)


def main():
    ap = argparse.ArgumentParser(description="ai_feedback 오류 분석")
    ap.add_argument("--file", required=True, help="관리자 화면에서 내려받은 ai-feedback.jsonl")
    ap.add_argument("--since", help="이 날짜(YYYY-MM-DD) 이후만. 팀 시험 데이터를 뺄 때 쓴다")
    ap.add_argument("--prompt", help="이 프롬프트 버전만")
    ap.add_argument("--model", help="이 모델만")
    args = ap.parse_args()
    sys.stdout.reconfigure(encoding="utf-8")
    rows = load(args.file, args.since, args.prompt, args.model)
    out = HERE / "out"
    out.mkdir(exist_ok=True)
    if not rows:
        print("분석할 기록이 없습니다.")
        return
    rep = analyze(rows)
    write_report(rep, rows, out, args)
    k = write_candidates(rep, rows, out)
    print(f"{rep['n']}건 분석, 수락률 {pct(rep['accepted'], rep['n'])}")
    print(f"보고서: eval/out/feedback-report.md, few-shot 후보 {k}건: eval/out/fewshot-candidates.jsonl")


if __name__ == "__main__":
    main()
