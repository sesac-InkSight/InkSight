"""저장된 보고서 근거를 평가 입력으로 되돌린다.

백엔드는 근거 값을 String.valueOf로 바꿔 문자열로 저장한다(ServerReportAi). 이 모듈은 저장된 문자열이
요약표 원본 값을 같은 방식으로 바꾼 문자열과 정확히 같을 때만 원본 자료형으로 되돌린다.
null은 "null"로 저장되므로 요약표의 값도 null일 때만 null로 되돌린다.
값이 다르거나 요약표에 없는 경로는 고치지 않고 unresolved로 알린다. 필수 근거 검증기는 완화하지 않는다.
"""
import math
from decimal import Decimal
from typing import Any

BASIS_SEPARATOR = " / "


def java_string(value: Any) -> str | None:
    """Java String.valueOf(Integer·Long·Double·Boolean)와 같은 표기. 되돌릴 수 없는 값은 None."""
    if isinstance(value, bool):
        return "true" if value else "false"

    if isinstance(value, int):
        return str(value)

    if isinstance(value, float) and math.isfinite(value):
        if value == 0 or 1e-3 <= abs(value) < 1e7:
            return repr(value)

        # Double.toString은 이 범위 밖에서 1.0E-4처럼 적는다.
        sign, digits, exponent = Decimal(repr(value)).normalize().as_tuple()
        text = "".join(map(str, digits))

        return (
            f"{'-' if sign else ''}{text[0]}.{text[1:] or '0'}"
            f"E{exponent + len(digits) - 1}"
        )

    return None


def basis_to_evidence_scores(basis: dict[str, str]) -> list[dict[str, Any]]:
    """'영역 / 지표 경로' 형식의 저장 근거를 evidence_scores 형식으로 바꾼다."""
    sections: dict[str, list[dict[str, Any]]] = {}

    for key, value in basis.items():
        section, separator, name = key.rpartition(BASIS_SEPARATOR)

        if not separator or not section.strip() or not name.strip():
            raise ValueError(f"저장 근거의 이름 형식이 올바르지 않습니다: {key}")

        sections.setdefault(section, []).append({"name": name, "value": value})

    return [
        {"section": section, "scores": scores}
        for section, scores in sections.items()
    ]


def restore_evidence_types(
    summary: dict[str, Any],
    evidence_scores: list[dict[str, Any]],
) -> dict[str, Any]:
    """자료형만 달라진 값을 원본으로 되돌린다. 입력은 바꾸지 않는다."""
    from app.report import flatten_summary

    originals = flatten_summary(summary, include_null=True)
    sections, restored, unresolved = [], [], []

    for section in evidence_scores:
        scores = []

        for score in section["scores"]:
            name, value = score["name"], score["value"]
            original = originals.get(name)

            if name in originals and type(value) is type(original) and value == original:
                pass

            elif name in originals and original is None and value == "null":
                value = None
                restored.append(name)

            elif (
                name in originals
                and isinstance(value, str)
                and not isinstance(original, str)
                and java_string(original) == value
            ):
                value = original
                restored.append(name)

            else:
                unresolved.append(name)

            scores.append({"name": name, "value": value})

        sections.append({"section": section["section"], "scores": scores})

    return {
        "evidence_scores": sections,
        "restored_paths": sorted(restored),
        "unresolved_paths": sorted(unresolved),
    }
