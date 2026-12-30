"""v12 본문 수치 검사(app/report.py validate_v12_body_numbers)의 결함 재현.

2026-12-23 기준 운영 코드에서 실패한다. 운영 코드를 고치면 통과해야 하며, 기대값을 바꾸거나 건너뛰지 않는다.
- 틀린 수치가 통과: 조사 '도'·'에서', 유니코드 하이픈, 'EB의 M' 표기를 지표+수치로 읽지 못한다.
- 정상 문장이 차단: '넘지 않는다'·'미치지 못한다' 같은 기준값 비교와 개수 표현을 측정값으로 읽는다(보고서 전체가 502).
"""
import pytest

from app.report import ReportError, validate_v12_body_numbers
from tests.report_profiles import DEFAULT_EVIDENCE


@pytest.mark.parametrize("text", ["EA도 99이다.", "EA에서 99점을 얻었다.", "Adj D는 \u20132이다.", "EB의 M은 99이다."])
def test_wrong_number_in_body_is_rejected(text):
    with pytest.raises(ReportError) as e:
        validate_v12_body_numbers(text, DEFAULT_EVIDENCE)
    assert (e.value.status_code, e.value.code) == (502, "OUTPUT_CHECK_FAILED")


@pytest.mark.parametrize("text", ["Lambda가 1.0을 넘지 않는다.", "Lambda가 1.0에 미치지 못한다.", "EA 2개 구성값을 함께 본다."])
def test_correct_sentence_with_threshold_or_count_is_accepted(text):
    validate_v12_body_numbers(text, DEFAULT_EVIDENCE)


R18 = {"core.R": 18}


@pytest.mark.parametrize("require_all", [False, True])
@pytest.mark.parametrize("threshold", [
    "R은 14개 이상이면 타당하다.", "R이 14개 미만이면 해석을 보류한다.", "R은 14개를 넘지 않는다.", "R은 14개보다 많다.",
    "R이 14개라면 달랐다.", "R이 14회 이하인 것과 다르다.", "R은 14개에서 17개 사이가 아니다.",
])
def test_threshold_with_unit_is_not_read_as_observed_value(threshold, require_all):
    validate_v12_body_numbers(threshold + " R은 18개이다.", R18, require_all=require_all)


@pytest.mark.parametrize("text,message", [("R은 14개이다.", "일치하지"), ("R은 14개 이상이면 타당하다.", "누락")])
def test_unit_does_not_hide_wrong_or_missing_value(text, message):
    with pytest.raises(ReportError, match=message):
        validate_v12_body_numbers(text, R18, require_all=True)


EA_EB = {"core.EA": 7.5, "core.EB.left": 4, "core.EB.right": 3}


@pytest.mark.parametrize("require_all", [False, True])
@pytest.mark.parametrize("text", [
    "EA 지표는 9.0이다.", "EA 지수는 9.0이다.", "EA 지표의 값은 9.0이다.", "EA 지표 값은 9.0이다.", "EA(경험 접근)는 9.0이다.",
    "EA 수준은 9.0이다.", "EA 원점수는 9.0이다.", "EA 점수의 값은 9.0이다.", "EA는 총 9.0이다.", "EA라는 지표는 9.0이다.",
    "EB 지표는 9:3이다.",
])
def test_wrong_number_after_descriptive_word_is_rejected(text, require_all):
    with pytest.raises(ReportError, match="일치하지"):
        validate_v12_body_numbers("EA는 7.5이다. EB는 4:3이다. " + text, EA_EB, require_all=require_all)


@pytest.mark.parametrize("require_all", [False, True])
@pytest.mark.parametrize("text", [
    "EA 지표는 7.5이다.", "EA(경험 접근)는 7.5이다.", "EA 지표 2개를 함께 본다.", "EA 지수 3가지를 본다.",
    "EA 지표는 2개 구성값으로 계산한다.",
])
def test_descriptive_word_does_not_reject_correct_sentence(text, require_all):
    validate_v12_body_numbers("EA는 7.5이다. EB는 4:3이다. " + text, EA_EB, require_all=require_all)


BIG = {"core.EB.left": 3, "core.EB.right": 4.5}
SMALL = {"core.eb.left": 5, "core.eb.right": 3}


@pytest.mark.parametrize("evidence,text", [
    (BIG, "EB의 M은 3, WSumC는 4.5이다."), (BIG, "EB의 M은 3이고 WSumC는 4.5이다."), (BIG, "EB는 M이 3, WSumC가 4.5이다."),
    (BIG, "EB(M)는 3, WSumC는 4.5이다."), (BIG, "EB 왼쪽은 3, 오른쪽은 4.5이다."),
    (SMALL, "eb의 FM+m은 5, SumShading은 3이다."), (SMALL, "eb 왼쪽은 5, 오른쪽은 3이다."),
    (SMALL, "eb는 FM+m이 5, SumShading이 3이다."),
])
def test_pair_written_as_two_parts_is_accepted(evidence, text):
    validate_v12_body_numbers(text, evidence, require_all=True)


@pytest.mark.parametrize("require_all", [False, True])
@pytest.mark.parametrize("evidence,text", [
    (BIG, "EB는 3:4.5이다. WSumC는 9이다."), (BIG, "EB 왼쪽은 3, 오른쪽은 9이다."),
    (SMALL, "eb는 5:3이다. FM+m은 9이다."), (SMALL, "eb는 5:3이다. SumShading은 9이다."), (SMALL, "eb 왼쪽은 5, 오른쪽은 9이다."),
])
def test_wrong_value_in_pair_part_is_rejected(evidence, text, require_all):
    with pytest.raises(ReportError, match="일치하지"):
        validate_v12_body_numbers(text, evidence, require_all=require_all)


def test_pair_part_without_pair_evidence_is_left_alone():
    """EB·eb가 근거에 없으면 전처럼 구성값 이름만으로는 거절하지 않는다."""
    validate_v12_body_numbers("WSumC는 4.5이다. SumShading은 3이다.", {}, require_all=True)
