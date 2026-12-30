"""G 뜻 검사: 띄어 쓴 '자기 의존적'(S4). 합성 요약표만 쓴다(네트워크, 비용, 실제 사례 없음). 글은 AI가 썼고 전문가 검토는 받지 않았다."""
import json

import pytest

from app import report_g, report_meaning
from tests.test_report_g_quality import CASES, GOOD, fake

BASE = {**GOOD, "loss": json.loads(fake(CASES["loss"])[0])["content"].rstrip(".") + "."}


def codes(case, sentence):
    plan = report_g.prepare(CASES[case])[1]
    result = report_meaning.check(BASE[case] + " " + sentence, plan)
    return tuple([x["code"] for x in result[k] if x["sentence"] == sentence] for k in ("blocks", "notes"))


@pytest.mark.parametrize("case,sentence", [
    ("demand", "내담자는 자기 의존적인 문제 해결이 어려울 수 있다."),
    ("rich", "어려운 일이 생기면 자기 의존적인 방식으로 해결하려는 편일 수 있다."),
    ("rich", "풍부한 자원을 바탕으로 자기 자신에게 의존하는 대처가 가능할 수 있다."),
    ("similar", "스트레스에 대처할 때 자기 의존적인 모습을 보일 수도 있다."),
    ("rich", "남에게 기대기보다 자기 자신에게 의존하는 편일 수 있다."),
    ("demand", "부담이 큰 때에도 스스로에게 의존하려는 경향이 있을 수 있으므로 실제 대처 방식을 확인해 보는 것이 좋겠다."),
])
def test_self_reliance_passes(case, sentence):
    """스스로에게 기댈 가능성을 조심스럽게 말하면 막지 않는다"""
    assert codes(case, sentence)[0] == []


@pytest.mark.parametrize("case,sentence", [
    ("demand", "내담자는 의존적이다."),
    ("demand", "내담자는 타인에게 의존적인 편이다."),
    ("demand", "내담자는 자기 중심적이고 의존적이다."),
    ("demand", "내담자는 자기 자신보다 타인에게 의존적이다."),
    ("demand", "내담자는 자기 의존적이지 못하고 타인에게 의존적이다."),
    ("similar", "자기 자신에게 의존하기보다는 타인의 판단에 기대는 편으로 보인다."),
    ("no_effect", "스스로에게 의존하는 모습은 찾기 어렵고, 오히려 남에게 기대어 문제를 풀어 가려 한다."),
    ("tolerant", "겉으로는 자기 의존적으로 보이지만 실제로는 주변의 인정과 지지에 크게 기대고 있다."),
    ("demand", "내담자는 자기 의존적이지 않고 남의 결정을 따르는 편이다."),
    ("rich", "내담자는 지나치게 자기 의존적인 성격이다."),
    ("demand", "자기 의존적일 수 있으며 사람을 믿지 못한다."),
])
def test_dependence_on_others_is_still_blocked(case, sentence):
    """다른 사람에게 의존한다거나, 자기 의존을 부정하거나 겉모습으로 돌리거나 단정한 말은 그대로 막는다"""
    assert "OUTSIDE" in codes(case, sentence)[0]
