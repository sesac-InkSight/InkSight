"""Spring은 "영역 / 지표"가 두 번 오면 502로 거절한다. AI 서버가 하나만 남겨 보내야 한다."""
from fastapi.testclient import TestClient

import app.report_api as report_api
from app.llm import FakeClient
from app.report import report_settings
from app.report_main import create_app


def test_repeated_evidence_is_sent_once(monkeypatch):
    # v11부터는 통제 영역 근거가 있어야 해서, 중복 처리만 보는 이 시험은 예전 버전으로 돈다
    load = report_api.load_report_prompt
    monkeypatch.setattr(report_api, "load_report_prompt", lambda folder: load(folder, 10))
    r20 = {"name": "core.R", "value": 20}
    d0 = {"name": "core.D", "value": "0"}
    output = {"content": "초안입니다.", "evidenceScores": [
        {"section": "a", "scores": [r20, r20]},
        {"section": "a", "scores": [r20, d0]},  # 같은 영역 이름이 나뉘어 와도 Spring에서는 겹친다
        {"section": "a", "scores": [d0]},  # 남는 지표가 없는 영역은 빼야 한다(Spring은 빈 영역도 거절)
        {"section": "b", "scores": [r20]},  # 다른 영역의 같은 지표는 겹치지 않는다
    ]}
    s = report_settings(provider="fake", backoff=0.0)
    r = TestClient(create_app(s, FakeClient(s, script=[output]))).post(
        "/internal/reports/draft", json={"examId": 1, "summary": {"core": {"R": 20, "D": "0"}}})

    assert r.status_code == 200, r.text
    assert r.json()["evidenceScores"] == [
        {"section": "a", "scores": [r20]},
        {"section": "a", "scores": [d0]},
        {"section": "b", "scores": [r20]},
    ]
