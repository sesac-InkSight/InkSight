"""저장된 평가 결과 여러 개를 Promptfoo에서 나란히 보는 설정을 만든다(모델을 다시 부르지 않음, 비용 없음).

    cd ai-server/eval
    ../.venv/Scripts/python make_replay.py 이름=results/파일1.json 이름=results/파일2.json ...
    npx promptfoo eval -c promptfoo-replay.yaml
    npx promptfoo view

문항은 첫 결과 파일의 문항들(예: 개발용 60문항)이다. 다른 파일에 없는 문항은 오류로 보인다.
"""
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent


def main(args: list[str]):
    pairs = [a.split("=", 1) for a in args]
    if not pairs or any(len(p) != 2 for p in pairs):
        sys.exit("사용법: make_replay.py 이름=results/파일.json ...")
    first = json.loads((HERE / pairs[0][1]).read_text(encoding="utf-8"))
    ids = [r["id"] for r in first["rows"]]
    (HERE / "out").mkdir(exist_ok=True)
    with (HERE / "out" / "replay-tests.jsonl").open("w", encoding="utf-8") as f:
        for i in ids:
            f.write(json.dumps({"description": i, "vars": {"id": i}}, ensure_ascii=False) + "\n")
    lines = ["# make_replay.py가 만든 파일. 저장된 결과를 재생하므로 모델을 부르지 않는다(비용 없음)",
             "description: 저장된 평가 결과 나란히 보기 (" + ", ".join(n for n, _ in pairs) + ")",
             "", "prompts:", '  - "{{id}}"', "", "providers:"]
    for name, path in pairs:
        lines += ["  - id: file://promptfoo_replay.py", f"    label: {name}", "    config:",
                  f"      result_file: {path}", "      pythonExecutable: ../.venv/Scripts/python.exe"]
    lines += ["", "defaultTest:", "  assert:", "    - type: python",
              "      value: file://../../private-data/gold/promptfoo_assert.py", "",
              "tests: file://out/replay-tests.jsonl", "", "evaluateOptions:", "  maxConcurrency: 5",
              "  cache: false", "", "sharing: false", ""]
    (HERE / "promptfoo-replay.yaml").write_text("\n".join(lines), encoding="utf-8")
    print(f"{len(ids)}문항 × {len(pairs)}개 결과 → eval/promptfoo-replay.yaml")


if __name__ == "__main__":
    main(sys.argv[1:])
