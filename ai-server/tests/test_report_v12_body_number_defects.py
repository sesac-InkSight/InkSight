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
