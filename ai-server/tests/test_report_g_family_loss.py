"""G 뜻 검사: 계획이 확인하라고 한 상실을 묻는 말에 든 '가족'(S2). 합성 요약표만 쓴다(네트워크, 비용, 실제 사례 없음). 글은 AI가 썼고 전문가 검토는 받지 않았다."""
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
    ("loss", "면담에서 가족이나 가까운 사람과의 이별이 있었는지 살펴볼 필요가 있다."),
    ("loss", "가족을 잃은 경험이 있는지 생활사를 확인하는 것이 좋다."),
    ("loss", "가까운 가족과의 이별 여부를 면담에서 확인해야 한다."),
    ("loss", "최근 가족을 떠나보낸 경험이 있는지는 이 결과만으로 알 수 없으므로 생활사를 함께 살펴보아야 한다."),
    ("loss", "가족 상실 여부를 확인하기 전에는 박탈감의 원인을 정하지 않는 편이 안전하다."),
    ("loss", "구조화된 상황에서는 문제가 거의 드러나지 않을 수 있으며, 가족과의 사별 여부는 별도의 확인이 요구된다."),
    ("loss", "가족과의 사별이 있었다고 단정할 근거는 없으며, 있었는지부터 면담에서 알아보아야 한다."),
])
def test_asking_about_a_family_loss_passes(case, sentence):
    """이별이나 사별이 있었는지 확인하자는 말은 막지 않는다"""
    assert codes(case, sentence)[0] == []


@pytest.mark.parametrize("case,sentence", [
    ("loss", "내담자는 가족과 이별하였다."),
    ("loss", "내담자는 가족과의 갈등이 있었는지 확인할 필요가 있다."),
    ("loss", "가족과의 이별로 힘들어하고 있으므로 면담에서 그 영향을 확인할 필요가 있다."),
    ("loss", "가족과의 이별이 언제 있었는지 면담에서 확인할 필요가 있다."),
    ("loss", "가족과의 이별이 있었는지와 가족의 성격을 함께 확인할 필요가 있다."),
    ("loss", "가족과 이별한 내담자가 우울한지 확인할 필요가 있다."),
    ("loss", "배우자와 이혼했는지 확인할 필요가 있다."),
    ("loss", "가족 중 누구를 잃었는지에 대해서는 면담에서 추가로 확인해야 한다."),
    ("loss", "가족과의 사별이 있었는지 확인해야 하며, 이미 드러난 애도 반응의 지연에 대해서도 개입이 요구된다."),
    ("loss", "가족의 죽음을 충분히 애도했는지 확인할 필요가 있다."),
    ("loss", "가족과의 사별을 극복했는지 확인해야 한다."),
    ("loss", "가족을 잃은 충격이 있었는지 확인할 필요가 있다."),
    ("loss", "냉담한 가족과의 이별이 있었는지 확인할 필요가 있다."),
    ("loss", "가족과의 이별이 있었는지 확인해야 하지만 관계가 냉담했던 것은 사실이다."),
    ("loss", "최근 가족과의 사별이 있었는지 확인해야 하며, 그 경험이 박탈감의 배경이다."),
    ("rich", "면담에서 가족과의 이별이 있었는지 살펴볼 필요가 있다."),
])
def test_other_family_talk_is_still_blocked(case, sentence):
    """사실로 말하거나, 이미 있었다고 전제하거나, 다른 내용을 끼우거나, 계획이 묻지 않은 사례이면 그대로 막는다"""
    assert "OUTSIDE" in codes(case, sentence)[0]
