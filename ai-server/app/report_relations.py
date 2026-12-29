import json
import re
from functools import lru_cache

from app.interpretation_rules_v2 import get_indicator_value, to_number
from app.report_control_material_v4 import MATERIAL_PATH as V4_PATH
from app.report_narrative import (
    EGO_CUTOFF, PAIRS, PATHS, _holds,
    load_narrative, review_items,
)

RELATIONS_PATH = V4_PATH.with_name("control_relations.json")


BODY_SECTION = "통제와 스트레스 내성"


CLUE = 2                             # 81쪽: 어느 한 값이 2점 이상으로 상승하면 단서가 될 수 있다


TIMES = 3                            # 81쪽: 3배 이상


class SummaryInputError(ValueError):
    """요약표 값 때문에 G 해석을 진행할 수 없다."""


class PlanError(ValueError):
    """요약표에서 판정한 소견이나 제한을 계획에 모두 담지 못했다."""


@lru_cache(maxsize=1)
def load_relations():
    data = json.loads(RELATIONS_PATH.read_text(encoding="utf-8"))
    if data.get("schema_version") != "1.0" or data.get("cluster") != "control":
        raise ValueError("Invalid control relations")
    return data


def _met(when, facts):
    return all(any(_holds([part], facts) for part in name.split("|")) for name in when)


def _more_facts(facts, summary, raw, number):
    """compose-2가 보지 않는 조건을 더한다. compose-2의 판정과 문안은 바꾸지 않는다."""
    facts = set(facts)
    d, adj_d, adj_es = number("D"), number("Adj D"), number("Adj es")
    es = to_number(get_indicator_value(summary, "core.es"))
    if adj_d is not None and adj_d < 0:
        facts.add("Adj D<0")
    # 87쪽(EA와 관련 없이)과 54쪽(EA<4이면 Adj D를 믿기 어려움)이 만나는 자리다. 전문가 확인 대상이라 낮춘 확신으로만 쓴다
    if "011" in facts and None not in (d, adj_d, es, adj_es) and d < adj_d and d < -1 and es - adj_es >= 2:
        facts.add("low_ea_recent")
    if facts & {"030", "low_ea_recent"}:
        facts.add("any_recent")
        m, y = number("m"), number("SumY")
        if m is not None and y is not None and m + y:
            facts.add("m_dominant" if m >= TIMES * y else "y_dominant" if y >= TIMES * m else "diffuse")
            if m >= CLUE and m >= y:
                facts.add("m_clue")
            if y >= CLUE and y >= m:
                facts.add("y_clue")
    ego = number("Egocentricity")
    facts.add("ego_missing" if ego is None else "ego_zero" if ego == 0 else "ego_low" if ego < EGO_CUTOFF else "ego_ok")
    return facts


def _paths(names):
    return [p for n in names for p in (PAIRS.get(n) or (PATHS[n],))]


def _fill(item, outcome):
    """OUTCOME 자리에 다시 계산한 결과의 뜻을 넣는다."""
    if outcome is None:
        return item
    result = load_relations()["outcomes"][outcome]
    item = dict(item, meaning=item["meaning"].replace("{OUTCOME}", result["text"]))
    item["say"] = [result["say"] if group == ["{OUTCOME}"] else group for group in item["say"]]
    item["allow"] = [a.replace("{STATE}", result["state"]) for a in item.get("allow", [])]
    return item


def _reviews(facts, items):
    """전문가 확인 사항. compose-2의 목록에서 이번에 본문으로 옮긴 두 가지를 빼고, 확인 전 규칙을 더한다."""
    moved = {"D_WITH_LOW_EA", "MATURITY"}
    reviews = [{"title": r["title"], "text": r["text"]} for r in review_items(facts) if r["id"] not in moved]
    reviews += [{"title": r["title"], "text": r["text"]} for r in load_relations()["extra_reviews"] if _met(r["when"], facts)]
    for item in items:
        if item.get("expert") and item["expert"] not in [r["text"] for r in reviews]:
            reviews.append({"title": "확인 전 규칙: " + item["meaning"].split(".")[0], "text": item["expert"]})
    return reviews


LABELS = {"core.L": "Lambda", "specialIndices.CDI.score": "CDI", "core.EB.left": "EB 왼쪽", "core.EB.right": "EB 오른쪽",
          "core.eb.left": "eb 왼쪽", "core.eb.right": "eb 오른쪽"}


def label(path):
    return LABELS.get(path, path.split(".", 1)[-1])


def cited_paths(content, allowed):
    """본문에 '이름=값'이나 '이름은 값'으로 적은 근거. 값이 맞는지는 기존 수치 검사(validate_v12_report_output)가 본다."""
    text = content.replace("\u2032", "'").replace("\u2019", "'").replace("\u2212", "-")
    found = set()
    gap = r"\s*(?:값|점수)?\s*(?:은|는|이|가|=|:)?\s*"
    for pair in ("EB", "eb"):
        if f"core.{pair}.left" in allowed and re.search(rf"(?<![A-Za-z]){pair}{gap}[\d.]+\s*:\s*[\d.]+", text):
            found |= {f"core.{pair}.left", f"core.{pair}.right"}
    for path in allowed:
        name = re.escape(label(path))
        before = r"(?<![A-Za-z0-9])" + (r"(?<!Adj )" if path in ("core.D", "core.es") else "")
        if re.search(rf"{before}{name}{gap}[+-]?\d", text):
            found.add(path)
    return found


def review_section():
    return load_narrative()["review_section"]
