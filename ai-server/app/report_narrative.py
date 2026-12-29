import json
import math
from decimal import Decimal
from functools import lru_cache

from app.interpretation_rules_v2 import (
    get_indicator_value, is_valid_control_value, to_number,
)
from app.report_control_material_v4 import MATERIAL_PATH as V4_PATH
from app.report_interpretation_v2 import prepare_control_summary

NARRATIVE_PATH = V4_PATH.with_name("control_narrative.json")


PATHS = {**{k: f"core.{k}" for k in ("EA", "Adj D", "Adj es", "D", "L", "R", "FM", "m", "SumY", "SumC'", "SumV", "SumT")},
         "CDI": "specialIndices.CDI.score", "Pure C": "affect.Pure C", "M-": "ideation.M-", "Mnone": "ideation.Mnone",
         "Egocentricity": "selfPerception.3r+(2)/R"}


PAIRS = {k: (f"core.{k}.left", f"core.{k}.right") for k in ("EB", "eb")}


EGO_CUTOFF = Decimal("0.33")           # 82쪽. 15세 이상의 절단점이고 더 어리면 더 높다


@lru_cache(maxsize=1)
def load_narrative():
    data = json.loads(NARRATIVE_PATH.read_text(encoding="utf-8"))
    if data.get("schema_version") != "1.0" or data.get("cluster") != "control":
        raise ValueError("Invalid control narrative")
    return data


def d_score(difference):
    """EA와 es의 차이를 D 점수로 바꾼다. ±2.5까지 0이고 2.5점마다 1씩 달라진다."""
    size = max(0, math.ceil(abs(float(difference)) / 2.5) - 1)
    return size if difference > 0 else -size


def _observed(summary):
    """검증된 숫자만 돌려주는 함수. 통제 규칙이 모르는 지표(m, SumY 등)는 0 이상의 정수만 받는다."""
    prepared, _ = prepare_control_summary(summary)

    def raw(name):
        path = PATHS[name]
        value = get_indicator_value(prepared, path)
        if name == "Egocentricity":
            size = to_number(value)
            return value if size is not None and size >= 0 else None
        if name in ("m", "SumY", "Pure C", "M-", "Mnone"):
            number = to_number(value)
            return value if number is not None and number >= 0 and number == int(number) else None
        return value if is_valid_control_value(path, value) else None

    return raw, lambda name: to_number(raw(name))


def _holds(when, facts):
    return all((name[1:] not in facts) if name.startswith("!") else (name in facts) for name in when)


def review_items(facts):
    data = load_narrative()
    return [{"id": r["id"], "title": r["title"], "text": r["text"], "pages": r["pages"]}
            for r in data["reviews"] if _holds(r["when"], facts)]
