"""G 뜻 검사: 비교 방향과 규준은 표시만 하고 막지 않는다. 합성 요약표만 쓴다(네트워크, 비용, 실제 사례 없음). 글은 AI가 썼고 전문가 검토는 받지 않았다."""
import json

import pytest
from fastapi.testclient import TestClient

from app import report_g, report_meaning
from app.llm import FakeClient
from app.main import create_app
from app.report import report_settings
from tests.test_report_g_quality import CASES, GOOD, draft, fake

BASE = {**GOOD, "loss": json.loads(fake(CASES["loss"])[0])["content"].rstrip(".") + "."}


def run(case, sentence):
    plan = report_g.prepare(CASES[case])[1]
    content = BASE[case] + " " + sentence
    result = report_meaning.check(content, plan)
    return result, report_meaning._check(content, plan, True), [x["code"] for x in result["notes"] if x["sentence"] == sentence]


@pytest.mark.parametrize("case,sentence,code", [
    ("similar", "내담자의 통제능력은 또래와 비슷한 수준이다.", "NORM"),
    ("demand", "내담자의 통제능력은 규준 집단의 하위 10%에 해당한다.", "NORM"),
    ("similar", "내담자의 통제능력은 정상 범위에 속한다.", "NORM"),
    ("similar", "내담자의 통제능력은 평균보다 낮다.", "OPPOSITE"),
])
def test_new_reading_is_shown_not_blocked(case, sentence, code):
    result, words, notes = run(case, sentence)
    assert code in notes
    assert result["blocks"] == words["blocks"] == []


@pytest.mark.parametrize("case,sentence", [
    ("similar", "내담자는 통제능력이 부족하다."),
    ("tolerant", "요구가 늘면 문제가 커질 텐데, 지금도 이미 평균보다 스트레스를 견디지 못하고 있다."),
    ("similar", "스트레스가 지금보다 심해진다면 통제력이 대다수 사람보다 약해질 가능성이 있다."),
])
def test_existing_block_is_never_lifted(case, sentence):
    result, words, _ = run(case, sentence)
    assert result["blocks"] == words["blocks"] != []


def test_plain_report_gets_no_new_note():
    for case, content in GOOD.items():
        plan = report_g.prepare(CASES[case])[1]
        assert report_meaning.check(content, plan) == report_meaning._check(content, plan, True)


def fail_comparison(monkeypatch):
    original = report_meaning._check

    def read(content, plan, words_only):
        if not words_only:
            raise RuntimeError(content)
        return original(content, plan, words_only)

    monkeypatch.setattr(report_meaning, "_check", read)


def test_failed_comparison_preserves_first_read(monkeypatch, caplog):
    content = BASE["similar"] + " 내담자는 통제능력이 부족하다."
    plan = report_g.prepare(CASES["similar"])[1]
    first = report_meaning._check(content, plan, True)
    fail_comparison(monkeypatch)
    result = report_meaning.check(content, plan)
    assert result["blocks"] == first["blocks"] != []
    assert result["found"] == first["found"]
    assert result["notes"] == first["notes"] + [{
        "code": "COMPARE_UNREAD",
        "message": "비교·규준 자동 점검을 마치지 못했다. 본문의 비교 표현을 직접 확인해야 한다.",
        "sentence": "",
    }]
    assert caplog.messages == ["RuntimeError"]


def test_note_only_feedback_is_empty():
    result, _, codes = run("similar", "내담자의 통제능력은 또래와 비슷한 수준이다.")
    assert "NORM" in codes
    assert report_meaning.feedback(result) == []


@pytest.mark.parametrize("failed", [False, True])
def test_g_returns_note_with_one_call(monkeypatch, failed):
    sentence = "내담자의 통제능력은 또래와 비슷한 수준이다."
    content = BASE["similar"] + " " + sentence
    summary = CASES["similar"]
    plan = report_g.prepare(summary)[1]
    if failed:
        fail_comparison(monkeypatch)
    monkeypatch.setenv("AI_REPORT_CONTROL_MATERIAL", "g")
    settings = report_settings(provider="fake", backoff=0.0)
    client = FakeClient(settings, script=[draft(content, plan)])
    app = create_app(token="", report_config=settings, report_client=client)
    response = TestClient(app).post("/internal/reports/draft", json={"examId": 1, "summary": summary})
    assert response.status_code == 200
    assert client.calls == 1
    body = response.json()
    assert body["content"] == content
    section = next(item for item in body["evidenceScores"] if item["section"] == "전문가 확인 사항")
    expected = "비교·규준 자동 점검을 마치지 못했다." if failed else sentence
    assert any(expected in score["value"] for score in section["scores"])
