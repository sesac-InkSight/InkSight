"""기호 조합 규칙 검사(app/rules.py)와 v2 동작(근거 먼저, 규칙 위반 시 한 번 다시 묻기) 시험. 실제 LLM은 부르지 않는다."""
import asyncio
import sys

import pytest

from app import coding, rules
from app.config import load_settings
from app.llm import FakeClient, RetryableLLMError
from app.prompts import load_prompt
from app.schemas import SuggestRequest
from app.symbols import OUTPUT_SCHEMA, OUTPUT_SCHEMA_EVIDENCE_FIRST

OK = {"dq": "o", "det": ["Ma"], "fq": "o", "pair": False, "cont": ["H"], "p": False, "z": "ZW",
      "sp": [], "s": False, "evidence": "사람이 서 있는 모습", "confidence": 0.8}
# W가 아닌 Do에 Z를 줬다 → 규칙 위반
BAD = dict(OK, z="ZA")
REQ_D = {"exam_id": 1, "response_no": 1, "card_no": 3, "response": "사람", "reason": "서 있어요",
         "location": {"code": "D", "area_codes": ["D9"], "space_candidate": False, "uncertain": False}}


def setup(version):
    s = load_settings(provider="fake", backoff=0.0)
    return s, load_prompt(s.prompts_dir, s.private_data_dir, version)


class Spy(FakeClient):
    def __init__(self, script):
        super().__init__(script=script)
        self.users, self.schemas = [], []

    async def complete(self, system, user, schema=OUTPUT_SCHEMA):
        self.users.append(user)
        self.schemas.append(schema)
        return await super().complete(system, user, schema)


def run(version, script, body=REQ_D):
    s, prompt = setup(version)
    spy = Spy(script)
    tr = coding.Trace()
    out, _, _ = asyncio.run(coding.suggest_raw(SuggestRequest(**body), spy, prompt, s, tr))
    return out, tr, spy


@pytest.mark.parametrize("out,loc,card,needle", [
    (dict(OK, det=["F", "FC"]), "D", "II", "순수 형태"),
    (dict(OK, det=["Ma", "Mp"]), "W", "II", "Ma-p"),
    (dict(OK, det=["C"], fq="o", z="none"), "D", "II", "형태질은 none"),
    (dict(OK, det=["FC"], fq="none", z="none"), "D", "II", "형태질(+, o, u, -)"),
    (dict(OK, det=["Cn", "FC"]), "W", "II", "Cn"),
    (dict(OK, det=["FC"]), "W", "I", "무채색"),
    (dict(OK, z="none"), "W", "II", "ZW"),
    (dict(OK, z="ZW"), "D", "II", "ZW는 반응영역이 W"),
    (dict(OK, dq="+", z="ZS"), "D", "II", "ZS는 흰 공간"),
    (dict(OK, sp=["COP"], det=["F"]), "W", "II", "AG, COP"),
    (dict(OK, sp=["CONTAM", "DV1"]), "W", "II", "CONTAM"),
    (dict(OK, sp=["CP"], det=["FC"]), "W", "II", "색채 투사"),
    (dict(OK, sp=["DV1", "DV2"]), "W", "II", "DV1과 DV2"),
])
def test_rule_violations(out, loc, card, needle):
    assert any(needle in i for i in rules.check(out, card, loc))


def test_valid_code_passes():
    assert rules.check(OK, "II", "W") == []
    assert rules.check(dict(OK, dq="+", z="ZA"), 3, "D") == []
    assert rules.check(dict(OK, z="none"), "III", None) == []  # 영역 모르면 영역 규칙은 건너뜀


def test_v8_rechecks_content_and_keeps_all_eligible_z_activities():
    body = dict(REQ_D, card_no=1, location=dict(REQ_D["location"], code="W", area_codes=[]))
    bad = dict(OK, dq="+", cont=["Na", "Bt", "Ls"], s=True, z=["ZA", "ZS"])
    fixed = dict(bad, cont=["Na"], z=["ZA", "ZS"])
    out, trace, spy = run(8, [bad, fixed], body)
    assert spy.schemas[0]["properties"]["z"]["type"] == "array"
    assert trace.rechecked and any("Bt·Ls" in issue for issue in trace.issues_first)
    assert trace.issues == []
    assert out["z_activities"] == ["ZA", "ZS", "ZW"]
    assert out["z"] == "ZA"  # 카드 I에서 ZA 4.0 > ZS 3.5 > ZW 1.0
    assert out["s"] and "s" in out["uncertain"]


def test_v8_popular_does_not_override_model_from_content_or_keywords():
    body = dict(REQ_D, card_no=2, response="토끼", reason="개가 아니에요",
                populars=[{"description": "D1의 곰·개·코끼리·양", "contents": ["A"]}])
    answer = dict(OK, det=["F"], cont=["A"], z=[], p=False, p_item="")
    out, _, _ = run(8, [answer], body)
    assert not out["p"]
    out, _, _ = run(8, [dict(answer, p=True)], body)
    assert not out["p"] and "p" in out["uncertain"]


def test_v8_popular_vii_uses_dd23_condition():
    location = dict(REQ_D["location"], code="Dd", area_codes=["Dd23"])
    answer = dict(OK, z=[], p=False)
    _, _, spy = run(8, [answer], dict(REQ_D, card_no=7, location=location))
    assert "P1: D9" in spy.users[0] and "Dd23" in spy.users[0]


def test_gold_answers_pass_rules():
    """정답 세트 300개(책 정답)는 규칙에 걸리면 안 된다. 책에 형태질이 빠진 2개만 예외(private-data/gold/README.md)."""
    s = load_settings(provider="fake")
    sys.path.insert(0, str(s.private_data_dir / "gold"))
    try:
        import gold
    except ImportError:
        pytest.skip("private-data 정답 세트 없음")
    flagged = []
    for it in gold.load():
        g = gold.gold_json(it)
        g = dict(g, z=(g["z"] or "none").split("|")[0], s=it["gold"]["s"])
        area = it["gold"]["area"]
        loc = "W" if area == "W" else ("Dd" if area.startswith("Dd") else "D")
        if rules.check(g, it["card"], loc):
            flagged.append(it["id"])
    assert sorted(flagged) == ["wb195", "wb235"]
    assert all(not rules.content_issues(it["gold"]["cont"]) for it in gold.load())


def test_v1_does_not_recheck_and_keeps_schema_order():
    out, tr, spy = run(1, [BAD])
    assert spy.calls == 1 and not tr.rechecked and tr.issues  # 위반은 기록만
    assert spy.schemas == [OUTPUT_SCHEMA]


def test_v2_uses_evidence_first_schema():
    _, _, spy = run(2, [OK | {"z": "none"}])
    assert list(spy.schemas[0]["properties"])[0] == "evidence"
    assert spy.schemas[0] is OUTPUT_SCHEMA_EVIDENCE_FIRST


def test_v2_rechecks_once_with_issues_and_uses_fixed_answer():
    fixed = dict(OK, z="none")
    out, tr, spy = run(2, [BAD, fixed])
    assert spy.calls == 2 and tr.rechecked
    assert "이전 답:" in spy.users[1] and "조직화 활동" in spy.users[1]
    assert out["z"] == "none" and tr.issues == [] and tr.first["z"] == "ZA"


def test_v2_keeps_first_answer_when_recheck_is_worse_or_fails():
    worse = dict(BAD, det=["F", "FC"])
    out, tr, spy = run(2, [BAD, worse])
    assert out["det"] == ["Ma"] and len(tr.issues) == len(tr.issues_first)
    # 다시 묻기가 3번 모두 실패해도 첫 답을 돌려준다(전체 실패로 만들지 않음)
    out, tr, spy = run(2, [BAD] + [RetryableLLMError("x")] * 3)
    assert out["z"] == "ZA" and any("다시 묻기 실패" in e for e in tr.errors)


def test_v2_no_recheck_when_valid():
    _, tr, spy = run(2, [dict(OK, z="none")])
    assert spy.calls == 1 and not tr.rechecked


def test_v3_format_feedback_tells_what_was_wrong():
    empty = dict(OK, cont=[], z="none")
    out, tr, spy = run(3, [empty, dict(OK, z="none")])
    assert spy.calls == 2 and "반응내용이 비어 있음" in spy.users[1] and out["cont"] == ["H"]
    # v2는 같은 입력으로 다시 묻는다(동작 고정)
    _, _, spy2 = run(2, [empty, dict(OK, z="none")])
    assert spy2.users[0] == spy2.users[1]
