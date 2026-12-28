"""LLM에게 배치만 맡길 때 쓸 접속면. 아직 어디에서도 부르지 않는다(2단계 승인 대기).

LLM이 고르는 것: 소견의 순서, 문단 묶음, 목록에 있는 연결어. LLM이 돌려주는 것은 ID뿐이고 본문은 서버가 만든다.
점수와 지표는 주지 않는다. 소견에 묶인 제한은 서버가 함께 옮기므로 따로 고를 수 없다.
"""
import json

from app.report_composer import allowed_connectives, load_sentences

ARRANGEMENT_SYSTEM = """검사 보고서의 문장은 이미 정해져 있다. 너는 문장을 쓰지 않고 배치만 고른다.
- units의 id를 모두 한 번씩만 쓴다. 문장을 고치거나, 빼거나, 새로 만들지 않는다.
- 관련 있는 소견을 같은 문단에 둔다. kind가 limit인 것은 모든 소견 뒤에 둔다.
- 최근의 상황(scope가 최근)은 평소의 통제능력(topic이 control) 뒤에 둔다.
- connective는 그 단위의 connectives에 있는 것만 고른다. 문단의 첫 단위는 at_start에서 고른다.
- 서로 다른 소견을 원인과 결과로 읽히게 놓지 않는다."""


def arrangement_schema(findings, overall):
    """OpenAI strict 형식. 단위 ID와 연결어를 목록으로 묶는다."""
    item = {
        "type": "object", "additionalProperties": False, "required": ["id", "connective"],
        "properties": {
            "id": {"type": "string", "enum": [u.id for u in (*findings, *overall)]},
            "connective": {"type": "string", "enum": list(load_sentences()["connectives"])},
        },
    }
    return {
        "type": "object", "additionalProperties": False, "required": ["paragraphs"],
        "properties": {"paragraphs": {"type": "array", "items": {"type": "array", "items": item}}},
    }


def arrangement_input(findings, overall):
    """LLM에 줄 자료. 연결어는 앞에 올 수 있는 단위마다 쓸 수 있는 것을 미리 계산해 준다."""
    units = [*findings, *overall]
    words = load_sentences()["connectives"]
    return json.dumps({
        "connectives": {k: v["text"] for k, v in words.items()},
        "units": [{
            "id": u.id, "kind": u.kind, "topic": u.topic, "scope": u.scope, "text": u.text,
            "attached_limits": [x.text for x in u.limits],
            "at_start": sorted(allowed_connectives(None, u)),
            "connectives": {p.id: sorted(allowed_connectives(p, u)) for p in units if p.id != u.id},
        } for u in units],
    }, ensure_ascii=False, indent=2)


def parse_arrangement(text):
    """LLM 응답을 계획으로 읽는다. 읽을 수 없으면 빈 계획을 돌려주고, 서버의 기본 배치가 쓰인다."""
    try:
        plan = json.loads(text)
    except (TypeError, ValueError):
        return {}
    return plan if isinstance(plan, dict) else {}
