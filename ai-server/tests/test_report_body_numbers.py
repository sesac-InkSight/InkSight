"""보고서 본문에 적힌 점수가 요약표와 다르면 실패해야 한다(근거 점수 목록만 맞아서는 안 된다)."""
import pytest

from app.report import ReportError, validate_body_numbers

SUMMARY = {
    "core": {"R": 20, "L": "0.50", "D": "0", "Adj D": "+1", "es": 7, "Adj es": 6, "EB": {"left": "2", "right": "3.0"}},
    "location": {"D": 9},
    "mediation": {"XA%": 0.85},
    "specialIndices": {"CDI": {"score": 1}},
    "fq": {"FQx": {"o": 11, "-": 3}},
}


@pytest.mark.parametrize("content", [
    "R은 99입니다.",
    "내담자의 R은 99이며 추가 검토가 필요합니다.",
    "R: 99",
    "반응 수(R=99)를 확인했습니다.",
    "core.R은 99입니다.",
    "Adj D는 -2로 나타났습니다.",
    "Adj es의 값은 9점입니다.",
    "CDI는 4입니다.",
    "XA%는 0.58입니다.",
    "FQx의 o는 1입니다.",
])
def test_wrong_number_rejected(content):
    with pytest.raises(ReportError) as e:
        validate_body_numbers(content, SUMMARY)
    assert e.value.code == "OUTPUT_CHECK_FAILED"


@pytest.mark.parametrize("content", [
    "R은 20입니다. L은 0.5이며 Adj D는 1입니다.",
    "D는 0입니다. D는 9입니다.",  # 같은 이름이 두 곳에 있으면 어느 값이든 맞다
    "Adj es는 6입니다.",
    "CDI는 1점입니다.",
    "R이 14 미만이면 해석에 주의합니다.",
    "R은 14 이상입니다.",
    "R이 14인 경우를 말합니다.",
    "XA%는 85%입니다.",
    "EB는 2:3.0입니다.",
    "WSum6은 99입니다.",  # 요약표에 없는 이름은 보지 않는다
    "표 2는 참고 자료입니다.",
])
def test_correct_or_non_assertive_text_accepted(content):
    validate_body_numbers(content, SUMMARY)


def test_wrong_body_number_fails_the_draft():
    from fastapi.testclient import TestClient

    from app.llm import FakeClient
    from app.report import report_settings
    from app.report_main import create_app

    s = report_settings(provider="fake", backoff=0.0)
    fake = FakeClient(s, script=[{"content": "R은 99입니다.",
                                  "evidenceScores": [{"section": "a", "scores": [{"name": "core.R", "value": 20}]}]}])
    r = TestClient(create_app(s, fake)).post("/internal/reports/draft", json={"examId": 1, "summary": SUMMARY})
    assert r.status_code == 502
    assert r.json()["error"]["code"] == "OUTPUT_CHECK_FAILED"
