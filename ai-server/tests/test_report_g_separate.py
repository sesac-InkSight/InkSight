"""G 뜻 검사: 'A와 B는 별개의 문제이다'에 계획과 반대인 상태를 넣은 문장(S1). 합성 요약표만 쓴다(네트워크, 비용, 실제 사례 없음).

- A에 넣은 상태와, B의 바로 앞에서 꾸민 상태는 사실로 전제한 말이라 계획과 반대이면 막는다.
- B가 '~한 것'이면 추론을 부정한 말일 수 있어 막지 않고 확인 표시를 붙인다.
- 계획에 맞거나 상태를 말하지 않은 문장은 막지 않는다.
글은 AI가 쓴 것이고 전문가 검토는 받지 않았다.
"""
import pytest

from app import report_g, report_meaning
from tests.test_report_g_quality import CASES, GOOD


def codes(case, sentence):
    plan = report_g.prepare(CASES[case])[1]
    result = report_meaning.check(GOOD[case] + " " + sentence, plan)
    return tuple([x["code"] for x in result[k] if x["sentence"] == sentence] for k in ("blocks", "notes"))


@pytest.mark.parametrize("case,sentence", [
    ("rich", "내담자의 약한 통제능력과 좋은 적응은 별개의 문제이다."),
    ("rich", "좋은 적응과 내담자의 약한 통제능력은 별개의 문제이다."),
    ("rich", "내담자의 통제능력이 낮다는 사실과 대인관계는 서로 다른 문제이다."),
    ("rich", "내담자의 스트레스 내성이 낮다는 것은 적응을 못한다는 것과 다르다."),
    ("rich", "내담자의 빈약한 자원과 감정 표현은 별개의 문제이다."),
    ("rich", "내담자의 높지 않은 통제능력과 적응은 서로 다른 문제이다."),
    ("demand", "내담자의 우수한 통제력과 산만한 사고는 별개의 문제이다."),
    ("demand", "내적 요구가 적은 것과 산만한 사고는 서로 별개이다."),
    ("similar", "내담자의 부족한 통제력과 대인관계는 별개이다."),
    ("tolerant", "내담자의 많은 내적 요구와 적응은 별개의 문제이다."),
    ("no_effect", "불안과 내담자의 뛰어난 통제능력은 별개의 문제이다."),
    ("flooded", "평소의 강한 통제능력과 지금의 압도된 감정은 별개의 문제이다."),
])
def test_opposite_state_in_a_separate_sentence_is_blocked(case, sentence):
    assert "OPPOSITE" in codes(case, sentence)[0]


@pytest.mark.parametrize("case,sentence", [
    ("rich", "내담자의 강한 통제능력과 좋은 적응은 별개의 문제이다."),
    ("rich", "자원이 많은 것과 그 자원을 잘 쓰는 것은 서로 다른 문제이다."),
    ("rich", "자원의 양과 그 자원을 효율적으로 쓰는지는 별개의 문제이다."),
    ("rich", "통제능력이 강한지와 적응을 잘하는지는 별개의 문제이다."),
    ("rich", "통제능력의 크기와 적응은 별개의 문제이다."),
    ("rich", "통제능력이 낮다는 것은 사실과 다르다."),
    ("demand", "내담자의 약한 통제능력과 감정을 담아 두는 것은 별개의 문제이다."),
    ("similar", "통제능력과 적응은 별개의 문제이다."),
    ("tolerant", "뛰어난 내성과 적응은 별개의 문제이다."),
    ("no_effect", "많은 내적 요구와 통제능력은 별개의 문제이다."),
])
def test_separate_sentence_that_fits_the_plan_is_not_blocked(case, sentence):
    assert codes(case, sentence)[0] == []


@pytest.mark.parametrize("case,sentence", [
    ("demand", "통제능력이 기대에 못 미치는 것과 자원이 부족한 것은 별개의 문제이다."),
    ("similar", "걱정이 있다는 것과 통제능력이 약하다는 것은 다른 이야기이다."),
])
def test_denied_inference_is_shown_but_not_blocked(case, sentence):
    blocks, notes = codes(case, sentence)
    assert blocks == [] and "UNPLANNED_STATE" in notes


def test_premise_does_not_fill_a_required_finding():
    """전제만 한 말은 필수 소견을 직접 말한 것으로 세지 않는다."""
    plan = report_g.prepare(CASES["similar"])[1]
    result = report_meaning.check("비슷한 수준의 통제능력과 적응은 별개의 문제이다.", plan)
    assert "FINDING_MISSING" in [x["code"] for x in result["blocks"]]
