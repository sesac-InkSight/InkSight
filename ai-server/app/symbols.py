"""허용 기호 목록과 LLM 출력 형식(JSON Schema).

LLM 출력 칸 이름은 정답 세트(private-data/gold/gold.py의 gold_json)와 같게 짧게 둔다(토큰 절약, 평가 그대로 비교).
Spring으로 돌려줄 때는 API 명세서의 긴 이름으로 바꾼다(app/coding.py).
"""
import re

DQ = ["+", "o", "v/+", "v"]
FQ = ["+", "o", "u", "-", "none"]
Z = ["ZW", "ZA", "ZD", "ZS", "none"]

# 운동 결정인은 a/p 첨자를 붙여 쓴다: Ma, FMp, ma-p
MOVEMENT = [f"{d}{s}" for d in ("M", "FM", "m") for s in ("a", "p", "a-p")]
OTHER_DETS = ["FC", "CF", "C", "Cn", "FC'", "C'F", "C'", "FT", "TF", "T", "FV", "VF", "V",
              "FY", "YF", "Y", "Fr", "rF", "FD", "F"]
DETERMINANTS = MOVEMENT + OTHER_DETS

CONTENTS = ["H", "(H)", "Hd", "(Hd)", "Hx", "A", "(A)", "Ad", "(Ad)", "An", "Art", "Ay", "Bl", "Bt", "Cg",
            "Cl", "Ex", "Fd", "Fi", "Ge", "Hh", "Ls", "Na", "Sc", "Sx", "Xy", "Id"]

# GHR·PHR은 프로그램이 정하므로 AI 허용 목록에 넣지 않는다
SPECIALS = ["DV1", "DV2", "DR1", "DR2", "INCOM1", "INCOM2", "FABCOM1", "FABCOM2", "CONTAM", "ALOG", "PSV",
            "AB", "AG", "COP", "MOR", "PER", "CP"]
PROGRAM_SPECIALS = {"GHR", "PHR"}

ROMAN = ["I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"]

OUTPUT_SCHEMA = {
    "type": "object",
    "properties": {
        "dq": {"type": "string", "enum": DQ},
        "det": {"type": "array", "items": {"type": "string", "enum": DETERMINANTS}},
        "fq": {"type": "string", "enum": FQ},
        "pair": {"type": "boolean"},
        "cont": {"type": "array", "items": {"type": "string", "enum": CONTENTS}},
        "p": {"type": "boolean"},
        "z": {"type": "string", "enum": Z},
        "sp": {"type": "array", "items": {"type": "string", "enum": SPECIALS}},
        "s": {"type": "boolean"},
        "evidence": {"type": "string"},
        "confidence": {"type": "number"},
    },
    "required": ["dq", "det", "fq", "pair", "cont", "p", "z", "sp", "s", "evidence", "confidence"],
    "additionalProperties": False,
}

# v2부터: 근거(evidence)를 맨 앞에 둔다. 모델은 칸 순서대로 글을 쓰므로, 판단 근거를 먼저 쓴 뒤
# 그 판단대로 기호를 고르게 된다(부호를 먼저 정하고 근거를 끼워 맞추는 일을 줄인다).
OUTPUT_SCHEMA_EVIDENCE_FIRST = {
    **OUTPUT_SCHEMA,
    "properties": {"evidence": OUTPUT_SCHEMA["properties"]["evidence"],
                   **{k: v for k, v in OUTPUT_SCHEMA["properties"].items() if k != "evidence"}},
    "required": ["evidence"] + [k for k in OUTPUT_SCHEMA["required"] if k != "evidence"],
}


# 검토 도움 칸에서 가리킬 수 있는 칸 이름(정답 세트·평가와 같은 이름)
REVIEW_FIELDS = ["dq", "det", "fq", "pair", "cont", "p", "z", "sp", "s"]
MAX_UNCERTAIN = 3


def output_schema(evidence_first: bool, fq_table: bool = False, review_hints: bool = False,
                  popular_list: bool = False, multiple_z: bool = False) -> dict:
    """출력 JSON 형식. 칸 순서가 곧 모델이 쓰는 순서다.
    - fq_table(v4~): fq 바로 앞에 fq_item. 표 항목을 먼저 고르고, 표에 없을 때만 fq를 직접 판단하게
    - popular_list(v5~): p 바로 앞에 p_item. 평범반응 목록에서 번호를 먼저 고르고 p는 그와 같게
    - review_hints(v4~): 확신도 앞에 uncertain, alternatives. 칸을 모두 채운 뒤 어느 칸이 애매했는지 돌아보게
    """
    base = OUTPUT_SCHEMA_EVIDENCE_FIRST if evidence_first else OUTPUT_SCHEMA
    if not (fq_table or review_hints or popular_list or multiple_z):
        return base
    props: dict = {}
    for k, v in base["properties"].items():
        if k == "fq" and fq_table:
            props["fq_item"] = {"type": "string"}
        if k == "p" and popular_list:
            props["p_item"] = {"type": "string"}
        if k == "confidence" and review_hints:
            props["uncertain"] = {"type": "array", "items": {"type": "string", "enum": REVIEW_FIELDS}}
            props["alternatives"] = {"type": "array", "items": {
                "type": "object",
                "properties": {"field": {"type": "string", "enum": REVIEW_FIELDS}, "value": {"type": "string"}},
                "required": ["field", "value"], "additionalProperties": False}}
        props[k] = {"type": "array", "items": {"type": "string", "enum": Z[:-1]}} if k == "z" and multiple_z else v
    # strict 구조화 출력은 모든 칸이 필수여야 하므로 칸 순서 그대로 required를 만든다
    return {**base, "properties": props, "required": list(props)}


_MOVE_RE = re.compile(r"^(FM|M|m)(a-p|a|p)$")


class OutputFormatError(ValueError):
    """LLM 출력이 허용 형식이 아님. 다시 요청할 사유다."""


def validate_output(data: dict, fq_table: bool = False, review_hints: bool = False,
                    popular_list: bool = False, multiple_z: bool = False) -> dict:
    """LLM 출력을 검사하고 정리한다. 틀리면 OutputFormatError.

    v4 칸(fq_item, uncertain, alternatives)은 형식이 틀려도 다시 요청하지 않고 버린다. 검토 도움일 뿐이라서."""
    if not isinstance(data, dict):
        raise OutputFormatError("JSON 객체가 아님")
    missing = [k for k in OUTPUT_SCHEMA["required"] if k not in data]
    if missing:
        raise OutputFormatError(f"빠진 칸: {missing}")
    if data["dq"] not in DQ:
        raise OutputFormatError(f"발달질 기호 오류: {data['dq']}")
    if data["fq"] not in FQ:
        raise OutputFormatError(f"형태질 기호 오류: {data['fq']}")
    if multiple_z:
        if not isinstance(data["z"], list) or any(z not in Z[:-1] for z in data["z"]):
            raise OutputFormatError("조직화 활동 후보를 ZW, ZA, ZD, ZS 목록으로 적어 주세요.")
    elif data["z"] not in Z:
        raise OutputFormatError(f"조직화 활동 기호 오류: {data['z']}")
    dets = list(dict.fromkeys(data["det"]))
    if not dets:
        raise OutputFormatError("결정인이 비어 있음")
    bad = [d for d in dets if d not in DETERMINANTS]
    if bad:
        raise OutputFormatError(f"허용 목록에 없는 결정인: {bad}")
    conts = list(dict.fromkeys(data["cont"]))
    if not conts:
        raise OutputFormatError("반응내용이 비어 있음")
    bad = [c for c in conts if c not in CONTENTS]
    if bad:
        raise OutputFormatError(f"허용 목록에 없는 반응내용: {bad}")
    sps = [s for s in dict.fromkeys(data["sp"]) if s not in PROGRAM_SPECIALS]
    bad = [s for s in sps if s not in SPECIALS]
    if bad:
        raise OutputFormatError(f"허용 목록에 없는 특수점수: {bad}")
    for k in ("pair", "p", "s"):
        if not isinstance(data[k], bool):
            raise OutputFormatError(f"{k}는 true/false여야 함")
    try:
        conf = float(data["confidence"])
    except (TypeError, ValueError):
        raise OutputFormatError("확신도가 숫자가 아님") from None
    out = {
        "dq": data["dq"], "det": dets, "fq": data["fq"], "pair": data["pair"], "cont": conts,
        "p": data["p"], "z": "none" if multiple_z else data["z"], "sp": sps, "s": data["s"],
        "evidence": str(data["evidence"]).strip(),
        "confidence": min(1.0, max(0.0, conf)),
    }
    if multiple_z:
        out["z_activities"] = list(dict.fromkeys(data["z"]))
    if fq_table:
        item = data.get("fq_item")
        out["fq_item"] = item.strip() if isinstance(item, str) and item.strip() else None
    if popular_list:
        item = data.get("p_item")
        out["p_item"] = item.strip() if isinstance(item, str) and item.strip() else None
    if review_hints:
        unc = data.get("uncertain") if isinstance(data.get("uncertain"), list) else []
        out["uncertain"] = [f for f in dict.fromkeys(unc) if f in REVIEW_FIELDS][:MAX_UNCERTAIN]
        alts = data.get("alternatives") if isinstance(data.get("alternatives"), list) else []
        seen, clean = set(), []
        for a in alts:
            if isinstance(a, dict) and a.get("field") in REVIEW_FIELDS and isinstance(a.get("value"), str) \
                    and a["value"].strip() and a["field"] not in seen:
                seen.add(a["field"])
                clean.append({"field": a["field"], "value": a["value"].strip()})
        out["alternatives"] = clean
    return out


def is_movement(det: str) -> bool:
    return bool(_MOVE_RE.match(det))
