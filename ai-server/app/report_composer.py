"""서버 문장 조립(control_material="composed"). LLM이 임상 문장을 쓰지 않는다.

1. build_units: refined4의 소견과 제한을 하나도 빼지 않고 단위(Unit)로 옮긴다. 등록되지 않은 문장이 있으면 멈춘다.
2. default_plan: 단위의 분류만 보고 문단, 순서, 연결어를 정한다. 특정 검사에만 쓰는 분기는 없다.
3. compose: 계획대로 보호 문장을 이어 본문을 만든다. 근거 값은 서버가 붙인다.
4. verify: 완성된 본문만 읽고 단위가 모두 그대로 들어 있는지 다시 확인한다. 계획이나 ID 목록은 믿지 않는다.

해석 조건은 여기서 정하지 않는다. 문장, 분류, 연결어는 report_knowledge/control_sentences.json에 있다.
"""
import json
import re
from dataclasses import dataclass, field
from functools import lru_cache
from itertools import product

from app.report_control_material_v4 import MATERIAL_PATH as V4_PATH, load_control_material_v4
from app.report_interpretation_v2 import load_control_knowledge_v2

SENTENCES_PATH = V4_PATH.with_name("control_sentences.json")
COMPOSER_MODEL = "서버 문장 조립(LLM 미사용)"
COMPOSER_VERSION = "compose-1"
LABELS = {"core.L": "Lambda", "specialIndices.CDI.score": "CDI"}
PAIRS = {f"core.{pair}.{side}": pair for pair in ("EB", "eb") for side in ("left", "right")}


class ComposeError(ValueError):
    """조립할 수 없거나 조립 결과가 단위와 맞지 않는다."""


@dataclass(frozen=True)
class Sentence:
    text: str                       # 마침표를 뺀 보호 문장
    paths: tuple = ()               # 이 문장 끝에 붙일 근거


@dataclass
class Unit:
    id: str
    kind: str                       # finding | limit
    topic: str
    scope: str                      # 평소 | 최근 | 현재 | 구분하지 않음 | 검사 자료 | 해석의 범위
    valence: str
    sentences: list
    evidence: dict
    certainty: list                 # 문장에 담긴 확신 표현의 단계(순서대로)
    applies_when: str
    printed_pages: list
    source: str                     # refined4가 준 원래 문장
    required: bool = True
    subject: bool = False           # "내담자는"으로 시작할 수 있는지
    opener: str | None = None
    placement: str = "after"        # 묶인 제한이 소견의 앞에 오는지 뒤에 오는지
    limits: list = field(default_factory=list)      # 이 소견에 묶인 제한(Unit)
    applies_to: str | None = None   # 제한이 걸리는 소견의 ID. None이면 해석 전체

    @property
    def text(self):
        return " ".join(s.text + "." for s in self.sentences)


# ── 등록표 ──────────────────────────────────────────

def certainty_of(text, markers):
    """확신 표현의 단계를 나온 순서대로 돌려준다."""
    pattern = "|".join(f"(?P<g{i}>{body})" for i, (_, body) in enumerate(markers))
    return [markers[int(m.lastgroup[1:])][0] for m in re.finditer(pattern, text)]


def _split(text):
    return [part.rstrip(".") for part in re.split(r"(?<=\.)\s+", text.strip())]


@lru_cache(maxsize=1)
def load_sentences():
    data = json.loads(SENTENCES_PATH.read_text(encoding="utf-8"))
    if data.get("schema_version") != "1.0" or data.get("cluster") != "control":
        raise ValueError("Invalid control sentences")

    limits = [e for e in data["limits"] if not e.get("age_template")]
    age_entry = next(e for e in data["limits"] if e.get("age_template"))
    v4 = load_control_material_v4()
    ea = [None, v4["resource_level"]["low_question"], v4["resource_level"]["high_question"]]
    es = [None, v4["adj_es"]["low_question"], v4["adj_es"]["high_question"]]
    for pair in product(ea, es):
        questions = [q for q in pair if q]
        if questions:
            source = v4["age_limit"]["template"].format(questions=v4["age_limit"]["joiner"].join(questions))
            limits.append({**age_entry, "source": source})
    data["limits"] = limits

    for entry in (*data["findings"], *data["limits"]):
        sentences = [s if isinstance(s, dict) else {"text": s} for s in entry.get("sentences") or _split(entry["source"])]
        entry["sentences"] = sentences
        kept = " ".join(s["text"] + "." for s in sentences)
        entry["certainty"] = certainty_of(kept, data["certainty_markers"])
        # 문구를 다듬어도 확신의 단계와 순서는 원래 문장과 같아야 한다
        if not entry["certainty"] or entry["certainty"] != certainty_of(entry["source"], data["certainty_markers"]):
            raise ValueError(f"Certainty changed: {entry['source']}")
    return data


def _conditions(node):
    if "items" in node:
        joined = (" 그리고 " if node["operator"] == "and" else " 또는 ").join(map(_conditions, node["items"]))
        return f"({joined})" if node["operator"] == "or" else joined
    sign = {"eq": "=", "lt": "<", "gt": ">", "ge": ">=", "le": "<="}[node["operator"]]
    other = _label(node["value_path"]) if "value_path" in node else node["value"]
    return f"{_label(node['path'])}{sign}{other}"


def _label(path):
    if path in PAIRS:
        return PAIRS[path] + (" 왼쪽" if path.endswith("left") else " 오른쪽")
    return LABELS.get(path, path.rsplit(".", 1)[-1])


# ── 1. 단위 만들기 ──────────────────────────────────────

def _tile(text, entries, owner):
    """등록된 문장으로 원래 문장을 빈틈없이 덮는다. 남는 말이 있으면 멈춘다."""
    chosen, rest = [], text.strip()
    while rest:
        entry = next((e for e in sorted(entries, key=lambda e: -len(e["source"])) if rest.startswith(e["source"])), None)
        if entry is None:
            raise ComposeError(f"등록되지 않은 문장({owner}): {rest}")
        chosen.append(entry)
        rest = rest[len(entry["source"]):].strip()
    return chosen


def _sentences(entries, evidence):
    items = [(s["text"], s.get("evidence")) for e in entries for s in e["sentences"]]
    named = {p for _, paths in items for p in paths or ()}
    rest = tuple(p for p in evidence if p not in named)
    target = 0 if entries[0].get("evidence_first") else len(items) - 1
    return [Sentence(text, tuple(p for p in paths or () if p in evidence) + (rest if i == target else ()))
            for i, (text, paths) in enumerate(items)]


def build_units(refined):
    """refined4의 결과를 (소견 목록, 해석 전체에 걸리는 제한 목록)으로 옮긴다."""
    data = load_sentences()
    rules = {r["rule_id"]: r for r in load_control_knowledge_v2()["rules"]}
    sources = [refined[k] for k in ("active_hypothesis", "qualified_hypothesis") if refined[k]]
    if refined["recent_control"]:
        sources.append({**refined["recent_control"], "rule_id": "RECENT_CONTROL"})
    sources += [*refined["findings"], *refined["independent_findings"]]

    findings = []
    for source in sources:
        rule_id = source["rule_id"]
        info = data["rules"].get(rule_id)
        if info is None:
            raise ComposeError(f"등록되지 않은 소견: {rule_id}")
        entries = _tile(source["interpretation"], [e for e in data["findings"] if e["rule_id"] == rule_id], rule_id)
        rule = rules.get(rule_id, {})
        unit = Unit(
            id=rule_id, kind="finding", topic=info["topic"], scope=info["scope"], valence=info["valence"],
            sentences=_sentences(entries, source["evidence"]), evidence=dict(source["evidence"]),
            certainty=[c for e in entries for c in e["certainty"]],
            applies_when=info.get("applies_when") or _conditions(rule["conditions"]),
            printed_pages=info.get("printed_pages") or rule["source"].get("printed_pages") or [rule["source"]["printed_page"]],
            source=source["interpretation"], subject=info["subject"], opener=info.get("opener"))
        for text in source["limitations"]:
            unit.limits.append(_limit(data, text, {}, unit))
        findings.append(unit)

    overall = []
    for item in refined["limitations"]:
        limit = _limit(data, item["text"], item["evidence"], None)
        # 특정 소견에 관한 제한은 그 소견에 묶는다. 소견이 없으면 해석 전체의 제한으로 남긴다.
        entry = _limit_entry(data, item["text"])
        owner = next((u for u in findings if u.topic == entry.get("applies_to")), None)
        if owner:
            limit.applies_to = owner.id
            limit.applies_when = f"{owner.id}과 함께"
            owner.limits.append(limit)
        else:
            overall.append(limit)

    order = [e["limit_id"] for e in data["limits"]]
    for unit in findings:
        unit.limits.sort(key=lambda x: order.index(x.id))
    ids = [u.id for f in findings for u in (f, *f.limits)] + [u.id for u in overall]
    if len(ids) != len(set(ids)):
        raise ComposeError(f"소견 ID가 겹친다: {ids}")
    return findings, overall


def _limit_entry(data, text):
    entry = next((e for e in data["limits"] if e["source"] == text), None)
    if entry is None:
        raise ComposeError(f"등록되지 않은 제한: {text}")
    return entry


def _limit(data, text, evidence, owner):
    entry = _limit_entry(data, text)
    if owner and entry.get("applies_to") != owner.topic:
        raise ComposeError(f"제한이 다른 소견에 붙었다: {entry['limit_id']} → {owner.id}")
    return Unit(
        id=entry["limit_id"], kind="limit", topic="limit", scope="해석의 범위", valence=entry["valence"],
        sentences=_sentences([entry], evidence), evidence=dict(evidence), certainty=entry["certainty"],
        applies_when=f"{owner.id}과 함께" if owner else "해석 전체", printed_pages=[], source=text,
        placement=entry.get("placement", "after"), applies_to=owner.id if owner else None)


# ── 2. 배치 ────────────────────────────────────────

def allowed_connectives(previous, unit, connectives=None):
    """앞 단위(문단의 첫머리면 None) 뒤에서 unit 앞에 쓸 수 있는 연결어의 ID. 인과를 뜻하는 말은 목록에 없다."""
    connectives = connectives or load_sentences()["connectives"]
    allowed = {"none"}
    for key, item in connectives.items():
        kind = item.get("kind")
        if kind == "opener":
            ok = unit.opener == key
        elif kind == "shift":
            ok = unit.kind == "finding" and (previous is None or previous.kind == "limit" or previous.topic != unit.topic)
        elif previous is None:
            ok = False
        elif kind == "additive":
            limits = unit.kind == "limit"
            ok = previous.valence == unit.valence and previous.kind == unit.kind and (not limits or key == "also")
        elif kind == "contrast":
            ok = (unit.kind == "limit" and unit.valence == "reserve" and
                  (previous.kind == "finding" or previous.valence != "reserve")) or (
                  unit.scope == "최근" and previous.scope == "평소" and previous.valence != "difficulty")
        elif kind == "usual_to_recent":
            ok = (previous.topic == "control" and previous.valence == "difficulty" and unit.scope == "최근")
        else:
            ok = False
        if ok:
            allowed.add(key)
    return allowed


def default_groups(findings, overall):
    """단위의 분류만 보고 문단을 나눈다. [[Unit, ...], ...]"""
    by_topic = {}
    for unit in findings:
        by_topic.setdefault(unit.topic, []).append(unit)
    take = lambda topic: by_topic.pop(topic, [])

    control, resource, recent, demand = map(take, ("control", "resource", "recent", "demand"))
    strong = bool(control) and control[0].valence == "strength"
    limited = any(u.valence == "difficulty" for u in resource)
    if strong:                                   # 강점끼리 먼저 묶고 최근 상황은 따로 말한다
        if not limited:
            control, resource = control + resource, []
        control_groups = [control, recent]
    else:
        control_groups = [control + recent]
    if resource:
        resource, demand = resource + demand, []

    groups = [take("stopped"), take("replacement")]
    if groups[1] and not control:                # EB 한쪽이 0이면 평소의 통제능력 가설이 없다
        groups[1], control_groups = groups[1] + recent, []
    avoidant = take("avoidant")
    groups += [resource, *control_groups, avoidant] if limited else [*control_groups, resource, avoidant]
    emotion, needs = demand + take("emotion"), take("needs")
    groups += [emotion + needs] if len(emotion) == len(needs) == 1 else [emotion, needs]
    if by_topic:
        raise ComposeError(f"배치하지 못한 분류: {sorted(by_topic)}")
    groups = [g for g in groups if g]

    if len(overall) == 1 and len(groups) == 1:
        groups[0] = groups[0] + overall
    elif overall:
        groups.append(list(overall))
    return groups


def default_plan(findings, overall):
    """LLM이 만들 계획과 같은 형식: {"paragraphs": [[{"id", "connective"}, ...], ...]}"""
    connectives = load_sentences()["connectives"]
    additive = [k for k, v in connectives.items() if v.get("kind") == "additive"]
    used, paragraphs = 0, []
    for group in default_groups(findings, overall):
        items = []
        for i, unit in enumerate(group):
            previous = group[i - 1] if i else None
            allowed = allowed_connectives(previous, unit, connectives)
            choice = "none"
            if i == 0:
                if unit.opener:
                    choice = unit.opener
                elif unit.scope == "최근" and paragraphs:
                    choice = "meanwhile"
            elif unit.kind == "limit":
                choice = next((k for k in ("however", "also") if k in allowed), "none")
            else:
                fixed = next((k for k in ("usual_to_recent", "however", unit.opener) if k in allowed), None)
                rest = sum(u.kind == "finding" for u in group[i + 1:])
                if fixed:
                    choice = fixed
                elif rest % 2 == 0:              # 뒤에서부터 한 문장 걸러 연결어를 둔다
                    choice = next((k for k in (additive[(used + j) % len(additive)] for j in range(len(additive)))
                                   if k in allowed), "meanwhile" if "meanwhile" in allowed else "none")
                    used += choice in additive
            items.append({"id": unit.id, "connective": choice})
        paragraphs.append(items)
    return {"paragraphs": paragraphs}


def check_plan(plan, findings, overall):
    """계획의 형식과 규칙을 본다. 본문에 소견이 있는지는 verify가 따로 확인한다."""
    units = {u.id: u for u in (*findings, *overall)}
    try:
        flat = [item["id"] for group in plan["paragraphs"] for item in group]
        shaped = all(set(item) == {"id", "connective"} for group in plan["paragraphs"] for item in group)
    except (KeyError, TypeError):
        return ["계획의 형식이 다르다"]
    if not shaped or not plan["paragraphs"] or not all(plan["paragraphs"]) or set(plan) != {"paragraphs"}:
        return ["계획의 형식이 다르다"]
    if sorted(map(str, flat)) != sorted(units):
        return [f"단위가 빠지거나 겹치거나 목록에 없다: {sorted(set(units) ^ set(map(str, flat))) or '중복'}"]
    issues = []
    kinds = [units[i].kind for i in flat]
    if kinds != sorted(kinds):                   # finding < limit
        issues.append("해석 전체의 제한이 소견보다 앞에 있다")
    recent = [flat.index(i) for i in flat if units[i].topic == "recent"]
    usual = [flat.index(i) for i in flat if units[i].topic == "control"]
    if recent and usual and min(recent) < max(usual):
        issues.append("최근 상황이 평소의 특성보다 앞에 있다")
    for group in plan["paragraphs"]:
        for i, item in enumerate(group):
            previous = units[group[i - 1]["id"]] if i else None
            if item["connective"] not in allowed_connectives(previous, units[item["id"]]):
                issues.append(f"쓸 수 없는 연결어: {item['id']} 앞의 {item['connective']}")
    return issues


# ── 3. 조립 ────────────────────────────────────────

def format_evidence(paths, evidence):
    parts, done = [], set()
    for path in paths:
        pair = PAIRS.get(path)
        if pair in done:
            continue
        left, right = f"core.{pair}.left", f"core.{pair}.right"
        if pair and left in paths and right in paths:
            done.add(pair)
            parts.append(f"{pair}={evidence[left]}:{evidence[right]}")
        else:
            parts.append(f"{_label(path)}={evidence[path]}")
    return f"({', '.join(parts)})" if parts else ""


def compose(plan, findings, overall):
    data = load_sentences()
    units = {u.id: u for u in (*findings, *overall)}
    printed, paragraphs = set(), []

    def write(unit, lead):
        out = []
        for sentence in unit.sentences:
            paths = [p for p in sentence.paths if p not in printed]
            printed.update(paths)
            out.append(f"{lead}{sentence.text}{format_evidence(paths, unit.evidence)}.")
            lead = ""
        return out

    for group in plan["paragraphs"]:
        lines = []
        for i, item in enumerate(group):
            unit = units[item["id"]]
            word = data["connectives"][item["connective"]]["text"]
            if word:
                lead = word + " "
            else:
                lead = data["subject"] + " " if unit.subject and i != 1 else ""
            before = [x for x in unit.limits if x.placement == "before"]
            for limit in before:
                lines += write(limit, lead)
                lead = ""
            lines += write(unit, lead)
            after = [x for x in unit.limits if x.placement == "after"]
            for n, limit in enumerate(after):
                contrast = data["connectives"]["however"]["text"] + " "
                if n:
                    lead = data["connectives"]["also"]["text"] + " "
                else:                            # 바로 앞 문장이 "다만"으로 시작했으면 되풀이하지 않는다
                    lead = "" if lines[-1].startswith(contrast) else contrast
                lines += write(limit, lead)
        paragraphs.append(" ".join(lines))
    return "\n\n".join(paragraphs)


# ── 4. 완성된 본문 확인 ───────────────────────────────────

def verify(content, findings, overall):
    """본문만 읽어 단위를 되찾는다. 문제의 목록을 돌려주고, 비어 있으면 통과다.

    본문에서 보호 문장, 허용된 연결어, 근거 괄호를 순서대로 떼어 내고 남는 말이 하나라도 있으면 통과시키지 않는다.
    """
    data = load_sentences()
    owners = {}
    for unit in findings:
        owners.update({x.id: unit for x in unit.limits})
    every = [*findings, *(x for u in findings for x in u.limits), *overall]
    words = sorted(((v["text"], k) for k, v in data["connectives"].items() if v["text"]), key=lambda x: -len(x[0]))
    issues, found, printed = [], [], {}

    for number, paragraph in enumerate(content.split("\n\n"), 1):
        rest, previous = paragraph, None
        if not rest.strip():
            issues.append(f"{number}문단이 비어 있다")
        while rest:
            word, subject, body = "none", False, rest
            unit = _starts(body, every)
            if unit is None:
                for text, key in words:
                    if body.startswith(text + " "):
                        word, body = key, body[len(text) + 1:]
                        break
                unit = _starts(body, every)
            if unit is None and word == "none" and body.startswith(data["subject"] + " "):
                subject, body = True, body[len(data["subject"]) + 1:]
                unit = _starts(body, every)
            if unit is None:
                issues.append(f"{number}문단에 등록되지 않은 글이 있다: {rest[:60]}")
                break
            if subject and not unit.subject:
                issues.append(f"주어를 붙일 수 없는 문장이다: {unit.id}")

            taken = _take(unit, body, printed, issues)
            if taken is None:
                break
            owner = owners.get(unit.id)
            if owner is None:
                before = [x for x in unit.limits if x.placement == "before"]
                if word not in allowed_connectives(previous, unit) and not before:
                    issues.append(f"쓸 수 없는 연결어: {unit.id} 앞의 {word}")
                previous = unit
            elif word not in ("none", "however", "also"):
                issues.append(f"쓸 수 없는 연결어: {unit.id} 앞의 {word}")
            found.append((number, unit.id))
            rest = taken

    ids = [i for _, i in found]
    for unit in every:
        if ids.count(unit.id) != 1:
            issues.append(f"{'필수 소견' if unit.kind == 'finding' else '필수 제한'}이 본문에 {ids.count(unit.id)}번 있다: {unit.id}")
    for unit in findings:                        # 묶인 제한은 같은 문단에서 소견과 붙어 있어야 한다
        block = [x.id for x in unit.limits if x.placement == "before"] + [unit.id] + [
            x.id for x in unit.limits if x.placement == "after"]
        if all(ids.count(i) == 1 for i in block):
            at = ids.index(block[0])
            if ids[at:at + len(block)] != block or len({n for n, _ in found[at:at + len(block)]}) != 1:
                issues.append(f"제한이 해당 소견에서 떨어져 있다: {unit.id}")
    missing = {p for u in every for p in u.evidence} - set(printed)
    if missing:
        issues.append(f"본문에 없는 근거: {sorted(missing)}")
    order = [u for i in ids for u in every if u.id == i and u.id not in owners]
    if [u.kind for u in order] != sorted(u.kind for u in order):
        issues.append("해석 전체의 제한이 소견보다 앞에 있다")
    topics = [u.topic for u in order]
    if "recent" in topics and "control" in topics and topics.index("recent") < topics.index("control"):
        issues.append("최근 상황이 평소의 특성보다 앞에 있다")
    return issues


def _starts(text, units):
    hits = [u for u in units if text.startswith(u.sentences[0].text)]
    return max(hits, key=lambda u: len(u.sentences[0].text)) if hits else None


def _take(unit, text, printed, issues):
    """unit의 문장을 모두 떼어 낸 나머지를 돌려준다. 문장이나 근거가 다르면 None."""
    for sentence in unit.sentences:
        if not text.startswith(sentence.text):
            issues.append(f"문장이 빠지거나 바뀌었다: {unit.id}: {sentence.text[:40]}")
            return None
        text = text[len(sentence.text):]
        expected = [p for p in sentence.paths if p not in printed]
        shown = format_evidence(expected, unit.evidence)
        if not text.startswith(shown + "."):
            issues.append(f"근거가 빠지거나 다르다: {unit.id}: {shown or '근거 없음'}")
            return None
        printed.update({p: unit.evidence[p] for p in expected})
        text = text[len(shown) + 1:]
        if text and not text.startswith(" "):
            issues.append(f"문장 뒤에 다른 글이 있다: {unit.id}")
            return None
        text = text[1:]
    return text


def compose_control_report(refined, plan=None):
    """(본문, 본문 근거, 내부 근거, 배치를 정한 쪽)을 돌려준다.

    plan은 LLM이 고른 배치다. 규칙에 어긋나거나 본문 확인을 통과하지 못하면 버리고 서버의 기본 배치를 쓴다.
    """
    findings, overall = build_units(refined)
    content, arranged_by = None, "server"
    if plan is not None and not check_plan(plan, findings, overall):
        draft = compose(plan, findings, overall)
        if not verify(draft, findings, overall):
            content, arranged_by = draft, "llm"
    if content is None:
        content = compose(default_plan(findings, overall), findings, overall)
        issues = verify(content, findings, overall)
        if issues:
            raise ComposeError("; ".join(issues))

    body = {}
    for unit in (*findings, *(x for u in findings for x in u.limits), *overall):
        body.update(unit.evidence)
    decided = {**refined["required_evidence"], **refined["internal_evidence"]}
    return content, body, {p: v for p, v in decided.items() if p not in body}, arranged_by
