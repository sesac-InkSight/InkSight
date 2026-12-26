"""저장된 검사(JSON)나 기존 평가 입력에서 자료형을 복원한 Judge 입력을 만든다. LLM을 부르지 않는다.

사용: python -m eval.build_judge_input <입력.json> <출력.json>
입력: {summary, report: {aiDraft|text, basis, promptVersion}} 또는 {summary, report_content, evidence_scores, report_version}
복원할 수 없는 값이 있으면 출력 파일을 만들지 않고 종료 코드 1로 끝난다.
"""
import json
import sys
from pathlib import Path

from app.report_evidence_restore import basis_to_evidence_scores, restore_evidence_types


def build_judge_input(source: dict) -> dict:
    report = source.get("report") or {}
    scores = source.get("evidence_scores")

    if scores is None:
        scores = basis_to_evidence_scores(report["basis"])

    result = restore_evidence_types(source["summary"], scores)

    if result["unresolved_paths"]:
        raise ValueError(
            "요약표 원본과 값이 다른 근거가 있습니다: "
            + ", ".join(result["unresolved_paths"])
        )

    return {
        "summary": source["summary"],
        "report_content": source.get("report_content") or report.get("aiDraft") or report["text"],
        "report_version": source.get("report_version") or report.get("promptVersion"),
        "evidence_scores": result["evidence_scores"],
        "restored_paths": result["restored_paths"],
    }


def main(argv: list[str]) -> int:
    source = json.loads(Path(argv[0]).read_text(encoding="utf-8"))

    try:
        output = build_judge_input(source)
    except ValueError as error:
        print(error, file=sys.stderr)
        return 1

    Path(argv[1]).write_text(
        json.dumps(output, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print("복원:", ", ".join(output["restored_paths"]) or "없음")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
